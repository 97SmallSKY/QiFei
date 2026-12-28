package com.example.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class MemoMood(val label: String) {
    FOCUSED("专注"), CALM("平静"), TIRED("疲惫"), ANXIOUS("焦虑"), INSIGHT("顿悟"), IMPORTANT("重要事项")
}

data class QuickMemo(
    val id: String, val content: String, val mood: MemoMood, val pinned: Boolean = false,
    val tags: List<String> = emptyList(), val createdAtMs: Long, val updatedAtMs: Long,
    val title: String = ""
)

enum class SoftGoalStage(val label: String) {
    EXPLORING("探索中"), IN_PROGRESS("推进中"), STEADY("稳定保持"), ACHIEVED("已达成")
}

enum class ReflectionFeeling(val label: String) {
    GREAT("状态不错"), STEADY("平稳推进"), DRIFTING("有点偏离")
}

data class SoftGoalReflection(val id: String, val note: String, val feeling: ReflectionFeeling, val createdAtMs: Long)

data class LongTermGoal(
    val id: String, val title: String, val vision: String,
    val stage: SoftGoalStage = SoftGoalStage.IN_PROGRESS, val archived: Boolean = false,
    val reflections: List<SoftGoalReflection> = emptyList(), val createdAtMs: Long, val updatedAtMs: Long
) {
    val lastRecordMs get() = reflections.firstOrNull()?.createdAtMs ?: createdAtMs
    fun needsReflection(now: Long) =
        !archived && stage != SoftGoalStage.ACHIEVED && now - lastRecordMs > 7 * 86_400_000L
}

data class JournalSnapshot(
    val quickMemos: List<QuickMemo> = emptyList(),
    val longTermGoals: List<LongTermGoal> = emptyList()
) {
    internal fun sorted() = JournalSnapshot(
        quickMemos.sortedWith(compareByDescending<QuickMemo> { it.pinned }.thenByDescending { it.updatedAtMs }),
        longTermGoals.sortedByDescending { it.updatedAtMs }.map { goal ->
            goal.copy(reflections = goal.reflections.sortedByDescending { it.createdAtMs })
        }
    )

    internal fun writeTo(root: JSONObject): JSONObject = root
        .put("quickMemos", JSONArray(quickMemos.map {
            JSONObject().put("id", it.id).put("content", it.content).put("mood", it.mood.name)
                .put("pinned", it.pinned).put("tags", JSONArray(it.tags))
                .put("createdAtMs", it.createdAtMs).put("updatedAtMs", it.updatedAtMs)
                .apply { if (it.title.isNotEmpty()) put("title", it.title) }
        }))
        .put("longTermGoals", JSONArray(longTermGoals.map { goal ->
            JSONObject().put("id", goal.id).put("title", goal.title).put("vision", goal.vision)
                .put("stage", goal.stage.name).put("archived", goal.archived)
                .put("createdAtMs", goal.createdAtMs).put("updatedAtMs", goal.updatedAtMs)
                .put("reflections", JSONArray(goal.reflections.map {
                    JSONObject().put("id", it.id).put("note", it.note)
                        .put("feeling", it.feeling.name).put("createdAtMs", it.createdAtMs)
                }))
        }))

    companion object {
        private fun <T> JSONObject.records(key: String, decode: (JSONObject) -> T): List<T> {
            val array = getJSONArray(key)
            val ids = mutableSetOf<String>()
            return List(array.length()) {
                val record = array.getJSONObject(it)
                val id = record.getString("id")
                require(id.isNotBlank() && ids.add(id) && record.getLong("createdAtMs") >= 0)
                decode(record)
            }
        }

        internal fun read(root: JSONObject) = JournalSnapshot(
            root.records("quickMemos") {
                val tags = it.getJSONArray("tags")
                QuickMemo(it.getString("id"), it.getString("content"), MemoMood.valueOf(it.getString("mood")),
                    it.getBoolean("pinned"), List(tags.length(), tags::getString),
                    it.getLong("createdAtMs"), it.getLong("updatedAtMs"),
                    if (it.has("title")) requireNotNull(it.get("title") as? String) else ""
                ).also { memo ->
                    require((memo.title.isNotBlank() || memo.content.isNotBlank()) && memo.updatedAtMs >= 0)
                }
            },
            root.records("longTermGoals") { goal ->
                LongTermGoal(goal.getString("id"), goal.getString("title"), goal.getString("vision"),
                    SoftGoalStage.valueOf(goal.getString("stage")), goal.getBoolean("archived"),
                    goal.records("reflections") {
                        SoftGoalReflection(it.getString("id"), it.getString("note").also { note -> require(note.isNotBlank()) },
                            ReflectionFeeling.valueOf(it.getString("feeling")), it.getLong("createdAtMs"))
                    }, goal.getLong("createdAtMs"), goal.getLong("updatedAtMs")).also {
                    require(it.title.isNotBlank() && it.updatedAtMs >= 0)
                }
            }
        )
    }
}

class JournalAndGoalStore(private val file: File) {
    constructor(context: Context, ownerId: String? = null) : this(
        File(if (ownerId == null) context.filesDir else File(context.filesDir, "account_${Uri.encode(ownerId)}"),
            "qifei_journal_store.json")
    )

    private val mutex = Mutex()
    private val state = MutableStateFlow(JournalSnapshot())
    val records = state.asStateFlow()
    private var loaded = false

    private fun readLocked(): JournalSnapshot {
        if (!loaded) {
            if (file.exists()) {
                try {
                    state.value = JournalSnapshot.read(JSONObject(file.readText())).sorted()
                } catch (e: JSONException) {
                    throw IOException("便签文件损坏，已保留原文件。", e)
                } catch (e: IllegalArgumentException) {
                    throw IOException("便签内容无效，已保留原文件。", e)
                }
            }
            loaded = true
        }
        return state.value
    }

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { readLocked() } }

    internal suspend fun update(change: (JournalSnapshot) -> JournalSnapshot) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = change(readLocked()).sorted()
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(next.writeTo(JSONObject()).toString())
            if (!tmp.renameTo(file)) throw IOException("保存失败，原记录已保留。")
            state.value = next
        }
    }

    suspend fun saveMemo(memo: QuickMemo) = update { before ->
        before.copy(quickMemos = listOf(memo) + before.quickMemos.filterNot { it.id == memo.id })
    }

    suspend fun deleteMemo(id: String) = update { before ->
        before.copy(quickMemos = before.quickMemos.filterNot { it.id == id })
    }

    suspend fun saveGoal(goal: LongTermGoal) = update { before ->
        val current = before.longTermGoals.find { it.id == goal.id }
        val saved = goal.copy(reflections = current?.reflections ?: goal.reflections)
        before.copy(longTermGoals = listOf(saved) + before.longTermGoals.filterNot { it.id == goal.id })
    }

    suspend fun addReflection(id: String, note: String, feeling: ReflectionFeeling) = update { before ->
        val now = System.currentTimeMillis()
        val reflection = SoftGoalReflection(UUID.randomUUID().toString(), note, feeling, now)
        before.copy(longTermGoals = before.longTermGoals.map {
            if (it.id == id) it.copy(reflections = listOf(reflection) + it.reflections, updatedAtMs = now) else it
        })
    }

    suspend fun deleteGoal(id: String) = update { before ->
        before.copy(longTermGoals = before.longTermGoals.filterNot { it.id == id })
    }
}

internal object MemoChecklist {
    val task = Regex("""^\s*- \[([ xX])\] (.*)$""")
    private val heading = Regex("""^#{1,6} +""")

    fun toggleLine(content: String, lineIndex: Int): String {
        val lines = content.split('\n').toMutableList()
        val line = lines.getOrNull(lineIndex) ?: return content
        val mark = task.matchEntire(line.removeSuffix("\r"))?.groups?.get(1) ?: return content
        lines[lineIndex] = line.replaceRange(mark.range, if (mark.value == " ") "x" else " ")
        return lines.joinToString("\n")
    }

    fun insertPrefix(content: String, prefix: String) =
        content + (if (content.isEmpty() || content.endsWith('\n')) "" else "\n") + prefix

    fun displayTitle(memo: QuickMemo): String = memo.title.ifBlank {
        val first = memo.content.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trimStart()
        (task.matchEntire(first)?.groupValues?.get(2) ?: first.replaceFirst(heading, "")).trimEnd()
    }

    fun previewBody(memo: QuickMemo) = if (memo.title.isNotBlank()) memo.content else
        memo.content.lineSequence().dropWhile { it.isBlank() }.drop(1).joinToString("\n")
}
