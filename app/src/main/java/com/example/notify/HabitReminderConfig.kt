package com.example.notify

import com.example.domain.HabitCadence
import com.example.domain.HabitModuleType
import com.example.domain.HabitPeriodType
import com.example.domain.HabitRule
import com.google.firebase.Timestamp
import java.util.Calendar
import java.util.Date
import org.json.JSONArray
import org.json.JSONObject

enum class HabitReminderMode { BEFORE_SLEEP_CUTOFF, DAILY_TIMES, WEEKLY_BUFFER, PERIOD_END_BUFFER }

data class HabitReminderConfig(
    val enabled: Boolean = true,
    val forced: Boolean = false,
    val mode: HabitReminderMode = HabitReminderMode.DAILY_TIMES,
    val offsetMinutes: Int = 60,
    val times: List<Pair<Int, Int>> = listOf(8 to 0),
    val dayOfWeek: Int = Calendar.FRIDAY,
    val hour: Int = 19,
    val minute: Int = 0,
    val daysBeforeEnd: Int = 2
) {
    init {
        require(offsetMinutes in listOf(30, 45, 60, 90))
        require(times.size in 1..3 && times.distinct().size == times.size)
        require(times.all { (h, m) -> h in 0..23 && m in 0..59 })
        require(dayOfWeek in 1..7 && hour in 0..23 && minute in 0..59 && daysBeforeEnd in 0..364)
    }

    companion object {
        internal fun forHabit(habit: HabitRule, settings: ReminderSettings = ReminderSettings()): HabitReminderConfig {
            if (habit.resolvedModuleType() == HabitModuleType.EARLY_SLEEP) {
                return HabitReminderConfig(settings.bedtimeReminderEnabled, settings.bedtimeForced,
                    HabitReminderMode.BEFORE_SLEEP_CUTOFF)
            }
            val mode = when (HabitCadence.fromHabit(habit).periodType) {
                HabitPeriodType.DAILY -> HabitReminderMode.DAILY_TIMES
                HabitPeriodType.WEEKLY -> HabitReminderMode.WEEKLY_BUFFER
                HabitPeriodType.MONTHLY, HabitPeriodType.CUSTOM_DAYS -> HabitReminderMode.PERIOD_END_BUFFER
            }
            val enabled = mode == HabitReminderMode.WEEKLY_BUFFER ||
                (mode == HabitReminderMode.DAILY_TIMES && habit.title == "按时吃药") || settings.habitEveningReminderEnabled
            return HabitReminderConfig(enabled, settings.habitForced, mode)
        }

        internal fun read(json: JSONObject): HabitReminderConfig = with(json) {
            val slots = getJSONArray("times")
            HabitReminderConfig(getBoolean("enabled"), getBoolean("forced"), HabitReminderMode.valueOf(getString("mode")),
                getInt("offsetMinutes"), List(slots.length()) { i ->
                    val time = slots.getInt(i)
                    time / 60 to time % 60
                }, getInt("dayOfWeek"), getInt("hour"), getInt("minute"), getInt("daysBeforeEnd"))
        }
    }

    internal fun json(): JSONObject = JSONObject().put("enabled", enabled).put("forced", forced).put("mode", mode.name)
        .put("offsetMinutes", offsetMinutes).put("times", JSONArray(times.map { (h, m) -> h * 60 + m }))
        .put("dayOfWeek", dayOfWeek).put("hour", hour).put("minute", minute).put("daysBeforeEnd", daysBeforeEnd)

    fun triggers(habit: HabitRule, nowMs: Long = System.currentTimeMillis()): List<Long> {
        if (!enabled) return emptyList()
        return when (mode) {
            HabitReminderMode.BEFORE_SLEEP_CUTOFF -> {
                val at = Math.floorMod(habit.sleepCutoffHour * 60 + habit.sleepCutoffMinute - offsetMinutes, 1440)
                listOf(nextTriggerAtMs(at / 60, at % 60, nowMs))
            }
            HabitReminderMode.DAILY_TIMES -> times.map { (h, m) -> nextTriggerAtMs(h, m, nowMs) }
            HabitReminderMode.WEEKLY_BUFFER -> listOf(Calendar.getInstance().apply {
                timeInMillis = nextTriggerAtMs(hour, minute, nowMs)
                add(Calendar.DATE, Math.floorMod(dayOfWeek - get(Calendar.DAY_OF_WEEK), 7))
            }.timeInMillis)
            HabitReminderMode.PERIOD_END_BUFFER -> {
                val cadence = HabitCadence.fromHabit(habit)
                fun trigger(bounds: Pair<Long, Long>): Long = Calendar.getInstance().apply {
                    timeInMillis = bounds.second
                    add(Calendar.DATE, -1 - daysBeforeEnd)
                    if (timeInMillis < bounds.first) timeInMillis = bounds.first
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, minute)
                }.timeInMillis
                val current = cadence.currentWindowBounds(nowMs)
                val at = trigger(current)
                listOf(if (at > nowMs) at else trigger(cadence.currentWindowBounds(current.second)))
            }
        }
    }
}

// 只保留重启后重新计算提醒所需的字段，不保存题面、笔记和打卡明细。
internal fun encodeActiveHabits(active: List<HabitRule>) = JSONArray().apply {
    active.sortedBy { it.id }.forEach { habit ->
        put(JSONObject().put("id", habit.id).put("title", habit.title).put("type", habit.moduleType)
            .put("unit", habit.unit).put("count", habit.targetValue)
            .put("hour", habit.sleepCutoffHour).put("minute", habit.sleepCutoffMinute)
            .put("created", habit.createdAt?.toDate()?.time))
    }
}.toString()

internal fun decodeActiveHabits(raw: String?): List<HabitRule> {
    val items = JSONArray(raw ?: "[]")
    return List(items.length()) { index -> with(items.getJSONObject(index)) {
        HabitRule(id = getString("id"), title = getString("title"), moduleType = getString("type"),
            unit = getString("unit"), targetValue = getInt("count"), sleepCutoffHour = getInt("hour"),
            sleepCutoffMinute = getInt("minute"), createdAt = if (has("created")) Timestamp(Date(getLong("created"))) else null)
    } }
}
