package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.example.notify.ReminderScheduler
import com.example.notify.ReminderSettingsStore
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.encodeUtf8

internal val Context.backupPreferences by preferencesDataStore("qifei_backup")
internal val backupIntervals = listOf(15, 60, 360, 1440)
internal val backupSlotPattern = Regex("[A-Za-z0-9_-]{3,48}")

internal data class BackupSettings(
    val autoSyncEnabled: Boolean = BuildConfig.QIFEI_SYNC_BACKUP_URL.isNotBlank(),
    val syncIntervalMinutes: Int = 60,
    val syncSlot: String = "default",
    val endpointOverride: String = "",
    val tokenOverride: String = "",
    val lastSyncEpochMs: Long = 0,
    val lastSyncStatus: String = "尚未同步"
) {
    val endpoint get() = endpointOverride.ifBlank { BuildConfig.QIFEI_SYNC_BACKUP_URL.trim() }
}

internal class DataBackupSyncManager(
    context: Context,
    private val repository: QiFeiDataSource,
    val journal: JournalAndGoalStore,
    private val sandbox: LocalPrivacySandbox,
    client: OkHttpClient = qifeiHttpClient
) {
    private val app = context.applicationContext
    private val owner = (repository as? QiFeiRepository)?.owner ?: "guest_local"
    // 同一台设备切换账号时不能覆盖游客或另一个账号的备份，网址也不应暴露账号编号。
    private val defaultSlot = if (repository is QiFeiRepository)
        "account_${owner.encodeUtf8().sha256().hex().take(32)}" else "default"
    private val reminders = ReminderSettingsStore(app)
    private val store = app.backupPreferences
    private val enabled = booleanPreferencesKey("$owner:autoSyncEnabled")
    private val interval = intPreferencesKey("$owner:syncIntervalMinutes")
    private val slot = stringPreferencesKey("$owner:syncSlot")
    private val address = stringPreferencesKey("$owner:endpointOverride")
    private val token = stringPreferencesKey("$owner:tokenOverride")
    private val time = longPreferencesKey("$owner:lastSyncEpochMs")
    private val status = stringPreferencesKey("$owner:lastSyncStatus")
    private val lock = Mutex()
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()

    val settings = store.data.map { prefs ->
        BackupSettings(
            prefs[enabled] ?: BuildConfig.QIFEI_SYNC_BACKUP_URL.isNotBlank(),
            prefs[interval] ?: 60, prefs[slot] ?: defaultSlot, prefs[address].orEmpty(), prefs[token].orEmpty(),
            prefs[time] ?: 0, prefs[status] ?: "尚未同步"
        )
    }.distinctUntilChanged()

    suspend fun saveSettings(config: BackupSettings) {
        require(config.syncSlot.matches(backupSlotPattern) && config.syncIntervalMinutes in backupIntervals)
        require(config.endpointOverride.isBlank() || config.endpointOverride.toHttpUrlOrNull()?.isHttps == true)
        require(config.tokenOverride.all { it in '!'..'~' })
        store.edit {
            it[enabled] = config.autoSyncEnabled
            it[interval] = config.syncIntervalMinutes
            it[slot] = config.syncSlot
            it[address] = config.endpointOverride.trim()
            it[token] = config.tokenOverride
        }
    }

    suspend fun snapshot(): QiFeiFullBackup {
        val data = when (repository) {
            is LocalGuestQiFeiRepository -> repository.loadSnapshotForMigration().copy(migrationOwner = null)
            is QiFeiRepository -> repository.backupSnapshot()
            else -> error("数据源不支持备份")
        }
        val history = sandbox.observeHabitCheckInHistory(data.habits.map { it.id }).first()
        return QiFeiFullBackup(data, history, journal.load(), reminders.settings.first(),
            habitReminders = reminders.configs(owner).first().filterKeys { it in history },
            sleepNotes = sandbox.observeSleepNotes().first(), aiInsightPrompt = sandbox.aiInsightPrompt.first(),
            aiInsightHistory = sandbox.aiInsightHistory.first())
    }

    fun exportBackupJson(snapshot: QiFeiFullBackup): String = snapshot.json().toString(2)

    suspend fun importBackupJson(rawJson: String, mode: BackupRestoreMode) = withContext(Dispatchers.IO) {
        lock.withLock { restore(rawJson, mode) }
    }

    private suspend fun restore(rawJson: String, mode: BackupRestoreMode) {
        val incoming = parseBackup(rawJson, owner)
        val before = snapshot()
        val target = before.restoredWith(incoming, mode)
        when (repository) {
            is LocalGuestQiFeiRepository -> repository.restoreSnapshot(target.data)
            is QiFeiRepository -> repository.restoreSnapshot(before.data, target.data, target.profile)
        }
        journal.update { target.journal }
        sandbox.restoreCheckIns(target.habitCheckIns, mode, target.sleepNotes, target.aiInsightPrompt, target.aiInsightHistory)
        reminders.save(target.reminders)
        reminders.replaceConfigs(owner, target.habitReminders)
        ReminderScheduler(app).updateReminders(owner, target.data.habits, emptySet(), target.data.reviews,
            settingsRestored = true)
    }

    suspend fun syncNowToServer() = transfer(null)
    suspend fun restoreFromServer(mode: BackupRestoreMode) = transfer(mode)

    private suspend fun transfer(mode: BackupRestoreMode?): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val config = settings.first()
            val failure = try {
                val url = config.endpoint.toHttpUrlOrNull()
                require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
                val bearer = config.tokenOverride.ifBlank {
                    val logs = app.diagnosticPreferences.data.first()
                    val custom = logs[stringPreferencesKey("tokenOverride")].orEmpty()
                    val origin = if (custom.isNotBlank()) logs[stringPreferencesKey("endpointOverride")].orEmpty()
                        .ifBlank { BuildConfig.QIFEI_LOG_ENDPOINT }
                    else BuildConfig.QIFEI_LOG_ENDPOINT.trim().ifBlank { BuildConfig.QIFEI_SYNC_BACKUP_URL }
                    val trusted = origin.trim().toHttpUrlOrNull()
                    require(trusted?.isHttps == true && trusted.host == url.host && trusted.port == url.port)
                    custom.ifBlank { BuildConfig.QIFEI_LOG_TOKEN.trim() }
                }
                require(bearer.isNotEmpty() && bearer.all { it in '!'..'~' })
                val builder = Request.Builder().url(url.newBuilder().setQueryParameter("slot", config.syncSlot).build())
                    .header("Authorization", "Bearer $bearer")
                if (mode == null) {
                    val json = exportBackupJson(snapshot())
                    builder.put(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
                } else builder.get()
                http.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) "服务器返回 HTTP ${response.code}" to IOException("HTTP ${response.code}")
                    else {
                        if (mode != null) {
                            val stream = requireNotNull(response.body).byteStream()
                            val raw = java.io.InputStreamReader(stream, Charsets.UTF_8.newDecoder()).use { it.readText() }
                            restore(raw, mode)
                        }
                        null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                "读写失败，请检查网络和可用空间" to e
            } catch (e: IllegalArgumentException) {
                "请检查 HTTPS 同源凭据、备份格式和账号" to e
            } catch (e: FirebaseFirestoreException) {
                "云端读写失败，请检查网络和账号权限" to e
            } catch (e: IllegalStateException) {
                "请等待当前账号的数据加载或迁移完成" to e
            }
            val event = when {
                failure != null -> DiagnosticEvent.BACKUP_FAILED
                mode == null -> DiagnosticEvent.BACKUP_SENT
                else -> DiagnosticEvent.BACKUP_RESTORED
            }
            if (failure == null) AppDiagnosticLogger.info(event) else AppDiagnosticLogger.warn(event, failure.second)
            store.edit {
                it[time] = System.currentTimeMillis()
                it[status] = failure?.first ?: event.message
            }
            failure == null
        }
    }

    @OptIn(FlowPreview::class)
    suspend fun monitor(changes: Flow<*>) {
        settings.map { it.copy(lastSyncEpochMs = 0, lastSyncStatus = "") }.distinctUntilChanged()
            .collectLatest { config ->
                if (!config.autoSyncEnabled || config.endpoint.isBlank()) return@collectLatest
                coroutineScope {
                    launch {
                        merge(changes.drop(1), journal.records.drop(1), sandbox.observeSleepNotes().drop(1),
                            sandbox.aiInsightPrompt.drop(1), sandbox.aiInsightHistory.drop(1),
                            reminders.settings.drop(1), reminders.configs(owner).drop(1))
                            .debounce(15_000L).collect { syncNowToServer() }
                    }
                    while (true) {
                        delay(config.syncIntervalMinutes * 60_000L)
                        syncNowToServer()
                    }
                }
            }
    }
}
