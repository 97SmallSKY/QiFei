package com.example.data

import android.util.JsonReader
import android.util.JsonToken
import com.example.ai.AiInsightHistoryEntry
import com.example.ai.recentInsights
import com.example.domain.HabitStatus
import com.example.notify.HabitReminderConfig
import com.example.notify.ReminderSettings
import java.io.IOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class BackupRestoreMode { MERGE, REPLACE }

internal data class QiFeiFullBackup(
    val data: GuestDataSnapshot,
    val habitCheckIns: Map<String, List<Long>>,
    val journal: JournalSnapshot,
    val reminders: ReminderSettings,
    val schemaVersion: Int = 1,
    val habitReminders: Map<String, HabitReminderConfig> = emptyMap(),
    val sleepNotes: Map<String, String> = emptyMap(),
    val aiInsightPrompt: String? = null,
    val aiInsightHistory: List<AiInsightHistoryEntry> = emptyList()
) {
    val profile = requireNotNull(data.profile)

    fun json(): JSONObject {
        val core = SnapshotJson(profile.userId).encode(data)
        if (sleepNotes.isNotEmpty()) core.put("sleepNotes", JSONObject(sleepNotes))
        if (aiInsightPrompt != null) core.put("aiInsightPrompt", aiInsightPrompt)
        if (aiInsightHistory.isNotEmpty()) core.put("aiInsightHistory", JSONArray(aiInsightHistory.map { it.json() }))
        return journal.writeTo(core).put("schemaVersion", schemaVersion)
            .put("habitCheckIns", JSONObject().apply {
                habitCheckIns.forEach { (id, times) -> put(id, JSONArray(times)) }
            })
            .put("habitReminders", JSONObject().apply {
                habitReminders.forEach { (id, config) -> put(id, config.json()) }
            })
            .put("reminders", with(reminders) {
                JSONObject().put("remindersEnabled", remindersEnabled).put("forcedModeEnabled", forcedModeEnabled)
                    .put("autoSyncSystemAlarm", autoSyncSystemAlarm).put("bedtimeReminderEnabled", bedtimeReminderEnabled)
                    .put("bedtimeHour", bedtimeHour).put("bedtimeMinute", bedtimeMinute).put("bedtimeForced", bedtimeForced)
                    .put("habitEveningReminderEnabled", habitEveningReminderEnabled)
                    .put("habitHour", habitHour).put("habitMinute", habitMinute).put("habitForced", habitForced)
                    .put("reviewUnlockReminderEnabled", reviewUnlockReminderEnabled).put("reviewForced", reviewForced)
                    .put("forcedVibrateOnly", forcedVibrateOnly).put("snoozeMinutes", snoozeMinutes)
            })
    }

    // 业务记录以本机同编号为准，独立编辑的便签和目标取最新内容。反思和打卡按记录合并。
    fun restoredWith(incoming: QiFeiFullBackup, mode: BackupRestoreMode): QiFeiFullBackup {
        val other = incoming.data
        val selected = if (mode == BackupRestoreMode.MERGE) profile else incoming.profile
        val restoredProfile = selected.copy(
            totalThinkMinutes = maxOf(profile.totalThinkMinutes, incoming.profile.totalThinkMinutes),
            totalEpiphanies = maxOf(profile.totalEpiphanies, incoming.profile.totalEpiphanies)
        )
        if (mode == BackupRestoreMode.REPLACE) return incoming.copy(data = other.copy(profile = restoredProfile))

        val plan = other.planHabitImport(data.habits)
        val merged = data.copy(
            profile = restoredProfile,
            habits = data.habits + plan.newHabits,
            ledger = (data.ledger + other.ledger).distinctBy { it.id }.sortedByDescending { it.createdAt },
            sessions = (data.sessions + other.sessions).distinctBy { it.id },
            cards = (data.cards + other.cards).distinctBy { it.id },
            clues = (data.clues + other.clues).distinctBy { it.id },
            debts = (data.debts + other.debts).distinctBy { it.id },
            reviews = (data.reviews + other.reviews.map {
                it.copy(habitId = plan.references[it.habitId] ?: it.habitId)
            }).distinctBy { it.id }
        )
        val history = habitCheckIns.toMutableMap()
        incoming.habitCheckIns.forEach { (id, times) ->
            val target = plan.references.getValue(id)
            history[target] = (history[target].orEmpty() + times).distinct().sorted()
        }
        val memos = (journal.quickMemos + incoming.journal.quickMemos).sortedByDescending { it.updatedAtMs }.distinctBy { it.id }
        val goals = (journal.longTermGoals + incoming.journal.longTermGoals).groupBy { it.id }.values.map { versions ->
            versions.maxBy { it.updatedAtMs }.copy(reflections = versions.flatMap { it.reflections }.distinctBy { it.id })
        }
        val configs = incoming.habitReminders.mapKeys { plan.references.getValue(it.key) } + habitReminders
        // 备注没有修改时间，同日冲突时保留本机已写的内容。
        return copy(data = merged, habitCheckIns = history, journal = JournalSnapshot(memos, goals),
            habitReminders = configs, sleepNotes = incoming.sleepNotes + sleepNotes,
            aiInsightPrompt = aiInsightPrompt ?: incoming.aiInsightPrompt,
            aiInsightHistory = (aiInsightHistory + incoming.aiInsightHistory).recentInsights())
    }
}

// JSONObject 的默认读取允许注释、单引号和字段类型转换。备份只接受完整的单个 JSON 对象。
private fun JsonReader.readValue(depth: Int, maxDepth: Int = 5): Any {
    require(depth <= maxDepth)
    return when (peek()) {
        JsonToken.BEGIN_OBJECT -> {
            beginObject()
            val obj = JSONObject()
            while (hasNext()) {
                val key = nextName()
                require(!obj.has(key))
                // 只有复盘历史包含多轮回复、建议、操作参数和清单项，保留旧字段的深度限制。
                obj.put(key, readValue(depth + 1, if (depth == 0 && key == "aiInsightHistory") 10 else maxDepth))
            }
            endObject()
            obj
        }
        JsonToken.BEGIN_ARRAY -> {
            beginArray()
            val list = JSONArray()
            while (hasNext()) list.put(readValue(depth + 1, maxDepth))
            endArray()
            list
        }
        JsonToken.NUMBER -> nextString().toLong()
        JsonToken.BOOLEAN -> nextBoolean()
        JsonToken.STRING -> nextString()
        else -> throw IllegalArgumentException("备份字段无效")
    }
}

// 用白名单重新编码后逐字段核对，拒绝缺字段、错类型、未知字段及被游客兼容逻辑跳过或修正的记录。
private fun matches(value: Any, expected: Any): Boolean = when (expected) {
    is JSONObject -> value is JSONObject && value.length() == expected.length() &&
        expected.keys().asSequence().all { key -> matches(value.get(key), expected.get(key)) }
    is JSONArray -> value is JSONArray && value.length() == expected.length() &&
        (0 until expected.length()).all { matches(value.get(it), expected.get(it)) }
    is Number -> value == expected.toLong()
    else -> value == expected
}

internal fun parseBackup(rawJson: String, ownerId: String): QiFeiFullBackup {
    val root = try {
        JsonReader(rawJson.reader()).use { reader ->
            val obj = reader.readValue(0)
            require(obj is JSONObject && reader.peek() == JsonToken.END_DOCUMENT)
            obj
        }
    } catch (e: IOException) {
        throw IllegalArgumentException("备份格式错误", e)
    }
    try {
        require(root.get("schemaVersion") == 1L)
        if (root.has("serverSyncedAt")) require(root.remove("serverSyncedAt") is String)
        val data = SnapshotJson(ownerId).decode(root)
        require(data.habits.count { it.resolvedStatus() == HabitStatus.ACTIVE } <= 3)
        val checkIns = root.getJSONObject("habitCheckIns")
        val history = data.habits.associate { habit ->
            val times = checkIns.getJSONArray(habit.id)
            habit.id to List(times.length(), times::getLong).also { values ->
                require(values.all { it >= 0 } && values == values.sorted())
            }
        }
        val reminders = with(root.getJSONObject("reminders")) {
            ReminderSettings(
                getBoolean("remindersEnabled"), getBoolean("forcedModeEnabled"), getBoolean("autoSyncSystemAlarm"),
                getBoolean("bedtimeReminderEnabled"), getInt("bedtimeHour"), getInt("bedtimeMinute"),
                getBoolean("bedtimeForced"), getBoolean("habitEveningReminderEnabled"), getInt("habitHour"),
                getInt("habitMinute"), getBoolean("habitForced"), getBoolean("reviewUnlockReminderEnabled"),
                getBoolean("reviewForced"), getBoolean("forcedVibrateOnly"), getInt("snoozeMinutes")
            )
        }
        if (!root.has("habitReminders")) root.put("habitReminders", JSONObject())
        val configJson = root.getJSONObject("habitReminders")
        val configs = configJson.keys().asSequence().associateWith { id ->
            require(id in history)
            HabitReminderConfig.read(configJson.getJSONObject(id))
        }
        val notes = if (root.has("sleepNotes")) root.getJSONObject("sleepNotes") else JSONObject()
        if (notes.length() == 0) root.remove("sleepNotes")
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
        val sleepNotes = notes.keys().asSequence().associateWith { key ->
            require(date.parse(key, ParsePosition(0))?.let { date.format(it) } == key)
            val note = notes.get(key)
            require(note is String && note.isNotBlank() && note.length <= SLEEP_NOTE_LIMIT)
            note
        }
        val insightHistory = if (root.has("aiInsightHistory"))
            AiInsightHistoryEntry.readAll(root.getJSONArray("aiInsightHistory")) else emptyList()
        if (insightHistory.isEmpty()) root.remove("aiInsightHistory")
        val backup = QiFeiFullBackup(data, history, JournalSnapshot.read(root), reminders,
            habitReminders = configs, sleepNotes = sleepNotes,
            aiInsightPrompt = root.opt("aiInsightPrompt") as? String, aiInsightHistory = insightHistory)
        require(matches(root, backup.json()))
        return backup
    } catch (e: JSONException) {
        throw IllegalArgumentException("备份缺少必要字段", e)
    }
}
