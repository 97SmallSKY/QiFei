package com.example.notify

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject

internal data class ReminderSettings(
    val remindersEnabled: Boolean = true,
    val forcedModeEnabled: Boolean = false,
    val autoSyncSystemAlarm: Boolean = false,
    val bedtimeReminderEnabled: Boolean = true,
    val bedtimeHour: Int = 23,
    val bedtimeMinute: Int = 15,
    val bedtimeForced: Boolean = true,
    val habitEveningReminderEnabled: Boolean = true,
    val habitHour: Int = 21,
    val habitMinute: Int = 0,
    val habitForced: Boolean = false,
    val reviewUnlockReminderEnabled: Boolean = true,
    val reviewForced: Boolean = false,
    val forcedVibrateOnly: Boolean = false,
    val snoozeMinutes: Int = 10
) {
    init {
        require(bedtimeHour in 0..23 && habitHour in 0..23 && bedtimeMinute in 0..59 && habitMinute in 0..59)
        require(snoozeMinutes in listOf(5, 10, 15))
    }

    fun enabled(kind: ReminderKind) = when (kind) {
        ReminderKind.HABIT_ITEM -> remindersEnabled
        ReminderKind.BEDTIME -> remindersEnabled && bedtimeReminderEnabled
        ReminderKind.HABIT -> remindersEnabled && habitEveningReminderEnabled
        ReminderKind.REVIEW -> remindersEnabled && reviewUnlockReminderEnabled
        ReminderKind.TEST, ReminderKind.TEST_GENTLE -> true
    }

    fun urgent(kind: ReminderKind) = when (kind) {
        ReminderKind.HABIT_ITEM -> forcedModeEnabled
        ReminderKind.BEDTIME -> forcedModeEnabled && bedtimeForced
        ReminderKind.HABIT -> forcedModeEnabled && habitForced
        ReminderKind.REVIEW -> forcedModeEnabled && reviewForced
        ReminderKind.TEST -> true
        ReminderKind.TEST_GENTLE -> false
    }
}

internal val Context.reminderData by preferencesDataStore("qifei_reminders")
internal val activeHabitKey = stringPreferencesKey("activeHabits")
internal val reminderOwner = stringPreferencesKey("owner")
internal val sleepCutoff = intPreferencesKey("cutoff")
internal val habitResetTimes = stringPreferencesKey("habitResetTimes")

// 抽查解锁后保留编号，便于答完或退出账号时撤下通知。
internal fun reviewKey(id: String) = longPreferencesKey("review:$id")
internal fun snoozeKey(reminder: Reminder) = longPreferencesKey("snooze:${reminder.kind}:${reminder.id}")

internal fun Preferences.reviews() = asMap().entries.filter { it.key.name.startsWith("review:") }
    .associate { (key, time) -> key.name.removePrefix("review:") to (time as Long) }

internal fun Preferences.snoozes() = asMap().entries.filter { it.key.name.startsWith("snooze:") }
    .associate { (key, time) ->
        val (_, kind, id) = key.name.split(":", limit = 3)
        Reminder(ReminderKind.valueOf(kind), id) to (time as Long)
    }

internal class ReminderSettingsStore(context: Context) {
    private val store = context.applicationContext.reminderData
    private val defaults = ReminderSettings()
    private fun configKey(owner: String) = stringPreferencesKey("habitReminders:$owner")

    val active = store.data.map { it[reminderOwner] to it[activeHabitKey] }.distinctUntilChanged()
        .map { (owner, raw) -> owner to decodeActiveHabits(raw) }

    fun configs(owner: String) = store.data.map { it[configKey(owner)] }.distinctUntilChanged().map { raw ->
        val json = JSONObject(raw ?: "{}")
        json.keys().asSequence().associateWith { HabitReminderConfig.read(json.getJSONObject(it)) }
    }

    suspend fun putConfig(owner: String, id: String, config: HabitReminderConfig?) {
        store.edit { prefs ->
            val key = configKey(owner)
            prefs[key] = JSONObject(prefs[key] ?: "{}").put(id, config?.json()).toString()
        }
    }

    suspend fun replaceConfigs(owner: String, configs: Map<String, HabitReminderConfig>) {
        store.edit { prefs ->
            prefs[configKey(owner)] = JSONObject().apply {
                configs.forEach { (id, config) -> put(id, config.json()) }
            }.toString()
        }
    }
    private val remindersEnabled = booleanPreferencesKey("remindersEnabled")
    private val forcedModeEnabled = booleanPreferencesKey("forcedModeEnabled")
    private val autoSyncSystemAlarm = booleanPreferencesKey("autoSyncSystemAlarm")
    private val bedtimeReminderEnabled = booleanPreferencesKey("bedtimeReminderEnabled")
    private val bedtimeHour = intPreferencesKey("bedtimeHour")
    private val bedtimeMinute = intPreferencesKey("bedtimeMinute")
    private val bedtimeForced = booleanPreferencesKey("bedtimeForced")
    private val habitEveningReminderEnabled = booleanPreferencesKey("habitEveningReminderEnabled")
    private val habitHour = intPreferencesKey("habitHour")
    private val habitMinute = intPreferencesKey("habitMinute")
    private val habitForced = booleanPreferencesKey("habitForced")
    private val reviewUnlockReminderEnabled = booleanPreferencesKey("reviewUnlockReminderEnabled")
    private val reviewForced = booleanPreferencesKey("reviewForced")
    private val forcedVibrateOnly = booleanPreferencesKey("forcedVibrateOnly")
    private val snoozeMinutes = intPreferencesKey("snoozeMinutes")

    val settings = store.data.map { prefs ->
        ReminderSettings(
            remindersEnabled = prefs[remindersEnabled] ?: defaults.remindersEnabled,
            forcedModeEnabled = prefs[forcedModeEnabled] ?: defaults.forcedModeEnabled,
            autoSyncSystemAlarm = prefs[autoSyncSystemAlarm] ?: defaults.autoSyncSystemAlarm,
            bedtimeReminderEnabled = prefs[bedtimeReminderEnabled] ?: defaults.bedtimeReminderEnabled,
            bedtimeHour = prefs[bedtimeHour] ?: defaults.bedtimeHour,
            bedtimeMinute = prefs[bedtimeMinute] ?: defaults.bedtimeMinute,
            bedtimeForced = prefs[bedtimeForced] ?: defaults.bedtimeForced,
            habitEveningReminderEnabled = prefs[habitEveningReminderEnabled] ?: defaults.habitEveningReminderEnabled,
            habitHour = prefs[habitHour] ?: defaults.habitHour,
            habitMinute = prefs[habitMinute] ?: defaults.habitMinute,
            habitForced = prefs[habitForced] ?: defaults.habitForced,
            reviewUnlockReminderEnabled = prefs[reviewUnlockReminderEnabled] ?: defaults.reviewUnlockReminderEnabled,
            reviewForced = prefs[reviewForced] ?: defaults.reviewForced,
            forcedVibrateOnly = prefs[forcedVibrateOnly] ?: defaults.forcedVibrateOnly,
            snoozeMinutes = prefs[snoozeMinutes] ?: defaults.snoozeMinutes
        )
    }.distinctUntilChanged()

    val nextReview = store.data.map { prefs ->
        val now = System.currentTimeMillis()
        prefs.reviews().values.filter { it > now }.minOrNull()
    }.distinctUntilChanged()

    suspend fun save(settings: ReminderSettings) {
        store.edit { prefs ->
            prefs[remindersEnabled] = settings.remindersEnabled
            prefs[forcedModeEnabled] = settings.forcedModeEnabled
            prefs[autoSyncSystemAlarm] = settings.autoSyncSystemAlarm
            prefs[bedtimeReminderEnabled] = settings.bedtimeReminderEnabled
            prefs[bedtimeHour] = settings.bedtimeHour
            prefs[bedtimeMinute] = settings.bedtimeMinute
            prefs[bedtimeForced] = settings.bedtimeForced
            prefs[habitEveningReminderEnabled] = settings.habitEveningReminderEnabled
            prefs[habitHour] = settings.habitHour
            prefs[habitMinute] = settings.habitMinute
            prefs[habitForced] = settings.habitForced
            prefs[reviewUnlockReminderEnabled] = settings.reviewUnlockReminderEnabled
            prefs[reviewForced] = settings.reviewForced
            prefs[forcedVibrateOnly] = settings.forcedVibrateOnly
            prefs[snoozeMinutes] = settings.snoozeMinutes
        }
    }
}
