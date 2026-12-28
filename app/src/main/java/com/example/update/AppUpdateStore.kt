package com.example.update

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.map

internal val Context.updatePreferences by preferencesDataStore("qifei_updates")

internal data class AppUpdateSettings(
    val autoCheckOnStartup: Boolean = true,
    val sourceMode: UpdateSourceMode = UpdateSourceMode.AUTO,
    val customFeedUrl: String = "",
    val customToken: String = "",
    val skippedVersion: String = "",
    val lastCheckEpochMs: Long = 0L,
    val lastRemoteVersionName: String = "",
    val lastRemotePublishedAtEpochMs: Long = 0L
) {
    val effectiveFeedUrl get() = customFeedUrl.ifBlank { BuildConfig.QIFEI_UPDATE_FEED_URL.trim() }

    fun canCheckOnStartup(now: Long) = autoCheckOnStartup &&
        (lastCheckEpochMs == 0L || now - lastCheckEpochMs >= TimeUnit.HOURS.toMillis(6))
}

internal class AppUpdateStore(context: Context) {
    private val store = context.applicationContext.updatePreferences
    private val auto = booleanPreferencesKey("autoCheckOnStartup")
    private val source = stringPreferencesKey("sourceMode")
    private val url = stringPreferencesKey("customFeedUrl")
    private val token = stringPreferencesKey("customToken")
    private val skipped = stringPreferencesKey("skippedVersion")
    private val checkedAt = longPreferencesKey("lastCheckEpochMs")
    private val lastRemoteVersionName = stringPreferencesKey("lastRemoteVersionName")
    private val lastRemotePublishedAtEpochMs = longPreferencesKey("lastRemotePublishedAtEpochMs")

    val settings = store.data.map { prefs ->
        AppUpdateSettings(
            autoCheckOnStartup = prefs[auto] ?: true,
            sourceMode = prefs[source]?.let(UpdateSourceMode::valueOf) ?: UpdateSourceMode.AUTO,
            customFeedUrl = prefs[url].orEmpty(),
            customToken = prefs[token].orEmpty(),
            skippedVersion = prefs[skipped].orEmpty(),
            lastCheckEpochMs = prefs[checkedAt] ?: 0L,
            lastRemoteVersionName = prefs[lastRemoteVersionName].orEmpty(),
            lastRemotePublishedAtEpochMs = prefs[lastRemotePublishedAtEpochMs] ?: 0L
        )
    }

    suspend fun setAutoCheck(enabled: Boolean) {
        store.edit { it[auto] = enabled }
    }

    suspend fun setSourceMode(mode: UpdateSourceMode) {
        store.edit { it[source] = mode.name }
    }

    suspend fun setServer(address: String, bearer: String) {
        store.edit {
            it[url] = address
            it[token] = bearer
        }
    }

    suspend fun setSkippedVersion(version: String) {
        store.edit { it[skipped] = version }
    }

    suspend fun setLastCheck(epochMs: Long) {
        store.edit { it[checkedAt] = epochMs }
    }

    suspend fun setLastRemoteRelease(versionName: String, publishedAtEpochMs: Long?) {
        store.edit {
            it[lastRemoteVersionName] = versionName
            it[lastRemotePublishedAtEpochMs] = publishedAtEpochMs?.coerceAtLeast(0L) ?: 0L
        }
    }
}
