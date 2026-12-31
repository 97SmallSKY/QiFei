package com.example.data

import android.content.Context
import android.util.Log
import com.example.domain.BackgroundPolicy
import com.example.domain.CrystallizationCard
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.ExerciseType
import com.example.domain.HabitModuleType
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.LedgerSourceModule
import com.example.domain.MentorStyle
import com.example.domain.MultimodalClue
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.ScoreLedgerEntry
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.domain.UserProfile
import com.example.domain.reforgeId
import com.google.firebase.Timestamp
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val GUEST_UID = "guest_local"
private const val GUEST_STORE_FILE = "qifei_guest_data.json"
private const val TAG = "LocalGuestRepo"
private val GUEST_ID = Regex("[a-zA-Z0-9_-]{1,128}")

// 游客页面和登录后的迁移任务会各自创建仓库，两者读写同一个本地文件。
private val guestFileMutex = Mutex()
private var guestFileVersion = 0L

data class GuestDataSnapshot(
    val profile: UserProfile? = null,
    val habits: List<HabitRule> = emptyList(),
    val ledger: List<ScoreLedgerEntry> = emptyList(),
    val sessions: List<SocraticSession> = emptyList(),
    val cards: List<CrystallizationCard> = emptyList(),
    val clues: List<MultimodalClue> = emptyList(),
    val debts: List<PhysicalDebt> = emptyList(),
    val reviews: List<DelayedReviewItem> = emptyList(),
    val migrationOwner: String? = null
) {
    fun hasMeaningfulProgress(): Boolean =
        ledger.isNotEmpty() || sessions.isNotEmpty() || cards.isNotEmpty() ||
            clues.isNotEmpty() || debts.isNotEmpty() || reviews.isNotEmpty() ||
            habits.any { habit -> habit.copy(id = "", userId = "", createdAt = null, updatedAt = null) !in starterHabits } ||
            (profile != null && (habits.size != starterHabits.size || profile.ruleScore != 80 ||
                profile.totalEpiphanies > 0 || profile.totalThinkMinutes > 0 || profile.resolvedMentorStyle() != MentorStyle.STRICT_MASTER))
}

/**
 * Strictly device-local repository for Guest Mode (游客模式).
 * Never invokes Firebase Auth or Firestore; persists all state atomically as JSON in app filesDir.
 */
class LocalGuestQiFeiRepository(
    private val storageFile: File
) : QiFeiDataSource {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, GUEST_STORE_FILE))

    private val snapshot = MutableStateFlow(GuestDataSnapshot())
    private var loadedVersion = -1L

    // 在同一后台线程内完成文件读写并释放锁，再把结果交回界面。
    private suspend fun <T> withGuestFile(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        guestFileMutex.withLock { block() }
    }

    private fun readLocked(): GuestDataSnapshot {
        if (loadedVersion != guestFileVersion) {
            loadFromDiskLocked()
            loadedVersion = guestFileVersion
        }
        return snapshot.value
    }

    suspend fun loadSnapshotForMigration(): GuestDataSnapshot = withGuestFile { readLocked() }

    // 首次上传前在本机记住目标账号。断网、退出或进程重建后只允许原账号续传。
    internal suspend fun prepareGuestImport(owner: String): Result<GuestDataSnapshot?> = guestWrite {
        if (!hasMeaningfulProgress()) return@guestWrite null
        check(migrationOwner == null || migrationOwner == owner) { "游客记录正在同步到另一个账号，请用原账号登录后继续。" }
        if (migrationOwner == null) persistToDiskLocked(copy(migrationOwner = owner))
        snapshot.value
    }

    suspend fun clearLocalGuestFile() = withGuestFile {
        if (loadedVersion != guestFileVersion) return@withGuestFile false
        if (storageFile.exists() && !storageFile.delete()) return@withGuestFile false
        loadedVersion = ++guestFileVersion
        snapshot.value = GuestDataSnapshot()
        true
    }

    private suspend fun <T> guestWrite(block: suspend GuestDataSnapshot.() -> T): Result<T> = try {
        withGuestFile { Result.success(readLocked().block()) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Result.failure(e)
    } catch (e: IllegalArgumentException) {
        Result.failure(e)
    } catch (e: IllegalStateException) {
        Result.failure(e)
    }

    private fun nowTs(): Timestamp = Timestamp(Date())
    private fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    override suspend fun ensureUserProfileInitialized(displayName: String?): Result<Unit> =
        guestWrite {
            if (profile != null) return@guestWrite
            val now = nowTs()
            val initial = UserProfile(
                id = GUEST_UID, userId = GUEST_UID,
                displayName = displayName?.trim()?.ifBlank { "游客学子" }?.take(60) ?: "游客学子",
                createdAt = now, updatedAt = now
            )
            val contracts = habits.ifEmpty {
                starterHabits.map { it.copy(id = newId(), userId = GUEST_UID, createdAt = now, updatedAt = now) }
            }
            persistToDiskLocked(copy(profile = initial, habits = contracts))
        }

    private val records = flow {
        withGuestFile { readLocked() }
        emitAll(snapshot)
    }

    override fun observeProfile() = records.map { it.profile }.distinctUntilChanged()
    override fun observeHabits() = records.map { it.habits }.distinctUntilChanged()
    override fun observeLedger(limit: Int?) = records.map { if (limit == null) it.ledger else it.ledger.take(limit) }.distinctUntilChanged()
    override fun observeSessions() = records.map { it.sessions }.distinctUntilChanged()
    override fun observeCards() = records.map { it.cards }.distinctUntilChanged()
    override fun observeClues() = records.map { it.clues }.distinctUntilChanged()
    override fun observeDebts() = records.map { it.debts }.distinctUntilChanged()
    override fun observeReviews() = records.map { it.reviews }.distinctUntilChanged()

    override suspend fun readLedgerWindow(startMs: Long, endMs: Long) = guestWrite {
        ledger.filter { it.createdAt?.toDate()?.time in startMs until endMs }
    }

    override suspend fun updateMentorStyle(style: MentorStyle): Result<Unit> = guestWrite {
        persistToDiskLocked(copy(profile = checkNotNull(profile).copy(mentorStyle = style.name, updatedAt = nowTs())))
    }

    override suspend fun updateDampBackgroundMode(policy: BackgroundPolicy): Result<Unit> = guestWrite {
        persistToDiskLocked(copy(profile = checkNotNull(profile).copy(backgroundPolicy = policy.name, updatedAt = nowTs())))
    }

    private fun GuestDataSnapshot.lastStreakDay(): Int? {
        val reversed = ledger.mapTo(mutableSetOf()) { it.id }
        return ledger.firstNotNullOfOrNull { if ("undo_${it.id}" in reversed) null else it.id.streakDay() }
    }

    override suspend fun applyRuleScoreChange(
        currentProfile: UserProfile,
        delta: Int,
        reason: String,
        evidenceSummary: String,
        sourceModule: LedgerSourceModule,
        provisional: Boolean,
        addedThinkMinutes: Int,
        addedEpiphanies: Int,
        updateStreak: Boolean,
        succeededStreak: Boolean,
        spawnPhysicalDebtOnViolation: Boolean,
        action: ScoreAction?
    ): Result<Boolean> = guestWrite {
        val fixedId = action?.fixedLedgerId
        if (fixedId != null && ledger.any { it.id == fixedId }) {
            if (action is HabitCheckIn) action.alreadyRecorded = true
            return@guestWrite false
        }
        val base = checkNotNull(profile) { "请等待游客档案加载完成。" }
        val now = nowTs()
        val today = fixedId?.streakDay() ?: ledgerDay(now.toDate().time)
        val previous = if (updateStreak || action is LastHabitActionUndo) lastStreakDay() else null
        val daysSinceLast = if (provisional || (fixedId != null && !updateStreak)) 0 else previous?.let { today - it } ?: 1
        val (settled, destroySnap) = if (action is LastHabitActionUndo) action.reverseProfile(base, previous)
        else base.settle(
            delta, addedThinkMinutes, addedEpiphanies, updateStreak, succeededStreak, daysSinceLast
        )
        val entry = ScoreLedgerEntry(
            id = fixedId ?: if (action is LastHabitActionUndo) action.reversalId
                else if (updateStreak && daysSinceLast > 0) "${dailyLedgerId(today)}_${newId()}" else newId(),
            userId = GUEST_UID, delta = delta,
            scoreBefore = base.ruleScore, scoreAfter = settled.ruleScore,
            reason = reason, evidenceSummary = evidenceSummary,
            sourceModule = sourceModule.name, provisional = provisional,
            createdAt = now, updatedAt = now
        ).normalized()
        var next = copy(profile = settled.copy(updatedAt = now), ledger = listOf(entry) + ledger)
        val debtId = if (delta < 0 && spawnPhysicalDebtOnViolation) newId() else null
        if (debtId != null) {
            val debt = action.violationDebt(reason).copy(
                id = debtId, userId = GUEST_UID, createdAt = now, updatedAt = now
            ).normalized()
            next = next.copy(debts = listOf(debt) + debts)
        }
        when (action) {
            is HabitCheckIn -> {
                val habit = checkNotNull(habits.find { it.id == action.habitId }) { "习惯已删除，未记账。" }
                action.record(habit, base, delta, entry.id, debtId)
                coroutineContext[HabitWriteJournal]?.save(action.receipt)
                val updated = if (delta < 0) habit.copy(recentFailures = (habit.recentFailures + 1).coerceAtMost(1000))
                    else habit.copy(recentSuccesses = (habit.recentSuccesses + 1).coerceAtMost(1000))
                next = next.copy(habits = listOf(updated.copy(updatedAt = now)) + (habits - habit))
            }
            is LastHabitActionUndo -> {
                check(ledger.none { it.id == action.reversalId }) { "已撤销这次记录。" }
                val habit = checkNotNull(habits.find { it.id == action.habitId }) { "习惯已删除，无法撤销。" }
                val updated = action.reverseCount(habit).copy(updatedAt = now)
                next = next.copy(habits = listOf(updated) + (habits - habit), debts = debts.map { debt ->
                    if (debt.id == action.spawnedDebtId && debt.resolvedStatus() == DebtStatus.PENDING)
                        debt.copy(status = DebtStatus.REDEEMED.name, updatedAt = now)
                    else debt
                })
            }
            is SessionCompletion -> {
                val submitted = action.session
                val active = checkNotNull(sessions.find { it.id == submitted.id }) { "未找到闭关记录。" }
                check(active.resolvedState() == SocraticState.FEYNMAN_POLISH) { "本题已结算或尚未进入复述。" }
                val finished = active.copy(
                    state = SocraticState.COMPLETED.name,
                    feynmanDraft = submitted.feynmanDraft.take(4000),
                    feynmanProbe = submitted.feynmanProbe.take(1500),
                    durationMinutes = submitted.durationMinutes.coerceIn(active.durationMinutes, 600),
                    updatedAt = now
                )
                val card = action.card.normalized().copy(
                    id = newId(), userId = GUEST_UID, createdAt = now, updatedAt = now
                )
                val source = active.reforgeId?.let { id -> cards.find { it.id == id } }
                val archive = if (source == null) cards else listOf(source.copy(
                    unripeFruit = false, nextReforgeEpochMs = 0L,
                    reforgedCount = (source.reforgedCount + 1).coerceAtMost(50), updatedAt = now
                )) + (cards - source)
                next = next.copy(sessions = listOf(finished) + (sessions - active), cards = listOf(card) + archive)
            }
            is DebtRedemption -> {
                val debt = checkNotNull(debts.find { it.id == action.debtId }) { "未找到体能债。" }
                check(debt.resolvedStatus() == DebtStatus.PENDING) { "体能债已还清。" }
                val paid = debt.copy(
                    completedAmount = action.completedAmount, status = DebtStatus.REDEEMED.name, updatedAt = now
                )
                next = next.copy(debts = listOf(paid) + (debts - debt))
            }
            is NewReview -> {
                val item = action.item.normalized().copy(id = newId(), userId = GUEST_UID, createdAt = now, updatedAt = now)
                action.savedId = item.id
                next = next.copy(reviews = listOf(item) + reviews)
            }
            is GradedReview -> {
                val review = checkNotNull(reviews.find { it.id == action.reviewId }) { "未找到复查题。" }
                check(review.resolvedStatus() in listOf(ReviewStatus.READY, ReviewStatus.WAITING)) { "复查已结算。" }
                val graded = review.copy(
                    status = action.status.name, userResponse = action.userResponse.take(1500),
                    aiFeedback = action.aiFeedback.take(1000), updatedAt = now
                )
                next = next.copy(reviews = listOf(graded) + (reviews - review))
            }
            is OverdueDebtPenalty, null -> Unit
        }
        persistToDiskLocked(next)
        destroySnap
    }

    override suspend fun createHabit(habit: HabitRule): Result<String> = guestWrite {
        val id = newId()
        val now = nowTs()
        val status = if (habit.resolvedStatus() == HabitStatus.ACTIVE && habits.count { it.resolvedStatus() == HabitStatus.ACTIVE } >= 3) {
            HabitStatus.BENCH_POOL
        } else habit.resolvedStatus()
        val saved = habit.normalized().copy(id = id, userId = GUEST_UID, status = status.name, createdAt = now, updatedAt = now)
        persistToDiskLocked(copy(habits = listOf(saved) + habits))
        id
    }

    override suspend fun updateHabit(habitId: String, fields: Map<String, Any>): Result<Unit> = guestWrite {
        val h = checkNotNull(habits.find { it.id == habitId }) { "未找到习惯契约。" }
        if (fields["status"] == HabitStatus.ACTIVE.name && h.resolvedStatus() != HabitStatus.ACTIVE) {
            check(habits.count { it.resolvedStatus() == HabitStatus.ACTIVE } < 3) { "同时最多启用三个习惯。" }
        }
        val updated = h.copy(
            title = (fields["title"] as? String) ?: h.title,
            domain = (fields["domain"] as? String) ?: h.domain,
            status = (fields["status"] as? String) ?: h.status,
            targetDesc = (fields["targetDesc"] as? String) ?: h.targetDesc,
            targetValue = (fields["targetValue"] as? Number)?.toInt() ?: h.targetValue,
            unit = (fields["unit"] as? String) ?: h.unit,
            penaltyPoints = (fields["penaltyPoints"] as? Number)?.toInt() ?: h.penaltyPoints,
            rewardPoints = (fields["rewardPoints"] as? Number)?.toInt() ?: h.rewardPoints,
            sleepCutoffHour = (fields["sleepCutoffHour"] as? Number)?.toInt() ?: h.sleepCutoffHour,
            sleepCutoffMinute = (fields["sleepCutoffMinute"] as? Number)?.toInt() ?: h.sleepCutoffMinute,
            recentFailures = (fields["recentFailures"] as? Number)?.toInt() ?: h.recentFailures,
            recentSuccesses = (fields["recentSuccesses"] as? Number)?.toInt() ?: h.recentSuccesses,
            calibrationStep = (fields["calibrationStep"] as? Number)?.toInt() ?: h.calibrationStep,
            updatedAt = nowTs()
        ).normalized()
        persistToDiskLocked(copy(habits = listOf(updated) + (habits - h)))
    }

    override suspend fun deleteHabit(habitId: String): Result<Unit> = guestWrite {
        persistToDiskLocked(copy(habits = habits.filterNot { it.id == habitId }))
    }

    override suspend fun createSession(session: SocraticSession): Result<String> = guestWrite {
        val id = newId()
        val now = nowTs()
        val saved = session.normalized().copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
        persistToDiskLocked(copy(sessions = listOf(saved) + sessions))
        id
    }

    override suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit> = guestWrite {
        val s = checkNotNull(sessions.find { it.id == sessionId }) { "未找到闭关记录。" }
        s.checkUpdate(fields)
        val updated = s.copy(
            track = (fields["track"] as? String) ?: s.track,
            state = (fields["state"] as? String) ?: s.state,
            mentorStyle = (fields["mentorStyle"] as? String) ?: s.mentorStyle,
            draftText = (fields["draftText"] as? String) ?: s.draftText,
            stuckPoint = (fields["stuckPoint"] as? String) ?: s.stuckPoint,
            hintL1 = (fields["hintL1"] as? String) ?: s.hintL1,
            hintL2 = (fields["hintL2"] as? String) ?: s.hintL2,
            hintL3 = (fields["hintL3"] as? String) ?: s.hintL3,
            feynmanDraft = (fields["feynmanDraft"] as? String) ?: s.feynmanDraft,
            feynmanProbe = (fields["feynmanProbe"] as? String) ?: s.feynmanProbe,
            failCountAtLevel = (fields["failCountAtLevel"] as? Number)?.toInt() ?: s.failCountAtLevel,
            circuitBreakerTripped = (fields["circuitBreakerTripped"] as? Boolean) ?: s.circuitBreakerTripped,
            unripeFruit = (fields["unripeFruit"] as? Boolean) ?: s.unripeFruit,
            nextReforgeEpochMs = (fields["nextReforgeEpochMs"] as? Number)?.toLong() ?: s.nextReforgeEpochMs,
            durationMinutes = (fields["durationMinutes"] as? Number)?.toInt()
                ?.coerceAtLeast(if (s.durationMinutes > 1) s.durationMinutes else 0) ?: s.durationMinutes,
            updatedAt = nowTs()
        ).normalized()
        val next = copy(sessions = listOf(updated) + (sessions - s))
        if (updated.resolvedState() == SocraticState.COMPLETED) {
            val today = ledgerDay()
            val daysSinceLast = lastStreakDay()?.let { today - it } ?: 1
            val (settled, entry) = checkNotNull(profile).settleAbandonment(s, updated.durationMinutes, daysSinceLast)
            val id = if (daysSinceLast > 0) "${dailyLedgerId(today)}_${newId()}" else newId()
            val saved = entry.copy(id = id, userId = GUEST_UID, createdAt = updated.updatedAt, updatedAt = updated.updatedAt)
            persistToDiskLocked(next.copy(profile = settled.copy(updatedAt = updated.updatedAt), ledger = listOf(saved) + ledger))
        } else {
            persistToDiskLocked(next)
        }
    }

    override suspend fun createCard(card: CrystallizationCard): Result<String> = guestWrite {
        val id = newId()
        val now = nowTs()
        val saved = card.normalized().copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
        persistToDiskLocked(copy(cards = listOf(saved) + cards))
        id
    }

    override suspend fun createClue(clue: MultimodalClue): Result<String> = guestWrite {
        val id = newId()
        val now = nowTs()
        val saved = clue.normalized().copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
        persistToDiskLocked(copy(clues = listOf(saved) + clues))
        id
    }

    override suspend fun deleteClue(clueId: String): Result<Unit> = guestWrite {
        persistToDiskLocked(copy(clues = clues.filterNot { it.id == clueId }))
    }

    override suspend fun createDebt(debt: PhysicalDebt): Result<String> = guestWrite {
        val id = newId()
        val now = nowTs()
        val saved = debt.normalized().copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
        persistToDiskLocked(copy(debts = listOf(saved) + debts))
        id
    }

    override suspend fun updateDebt(debtId: String, completedAmount: Int, status: DebtStatus): Result<Unit> = guestWrite {
        val debt = checkNotNull(debts.find { it.id == debtId }) { "未找到体能债。" }
        check(debt.resolvedStatus() == DebtStatus.PENDING) { "体能债已还清。" }
        val updated = debt.copy(
            completedAmount = completedAmount.coerceIn(0, 1000), status = status.name, updatedAt = nowTs()
        )
        persistToDiskLocked(copy(debts = listOf(updated) + (debts - debt)))
    }

    // ==================== ATOMIC LOCAL JSON PERSISTENCE ====================

    private fun persistToDiskLocked(next: GuestDataSnapshot) {
        val root = codec.encode(next)
        next.migrationOwner?.let { root.put("migrationOwner", it) }
        storageFile.parentFile?.mkdirs()
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(storageFile)) throw IOException("游客记录写入失败，原文件已保留。")
        // 仅在文件替换成功后发布整份记录，避免内存显示尚未入账的分数或已完成状态。
        loadedVersion = ++guestFileVersion
        snapshot.value = next
    }

    private fun loadFromDiskLocked() {
        if (!storageFile.exists() || storageFile.length() == 0L) {
            snapshot.value = GuestDataSnapshot()
            return
        }
        try {
            val root = JSONObject(storageFile.readText(Charsets.UTF_8))
            snapshot.value = codec.decode(root).copy(migrationOwner = root.opt("migrationOwner") as? String)
        } catch (e: JSONException) {
            val backup = File(storageFile.parentFile, "${storageFile.name}.damaged")
            if (backup.exists() || !storageFile.renameTo(backup)) throw IOException("游客记录损坏，原文件已保留。", e)
            snapshot.value = GuestDataSnapshot()
            Log.w(TAG, "已保留损坏的游客记录，重新初始化。")
        }
    }

    private val codec = SnapshotJson(GUEST_UID)

    internal suspend fun restoreSnapshot(data: GuestDataSnapshot) = withGuestFile {
        check(readLocked().migrationOwner == null) { "请先完成游客迁移。" }
        persistToDiskLocked(data)
    }
}

// 备份与游客文件共用业务字段白名单。账号由当前会话指定，迁移标记只留在游客文件。
internal class SnapshotJson(private val ownerId: String) {
    fun encode(next: GuestDataSnapshot): JSONObject {
        val root = JSONObject()
        next.profile?.let { root.put("profile", profileToJson(it)) }
        root.put("habits", JSONArray().apply { next.habits.forEach { put(habitToJson(it)) } })
        root.put("ledger", JSONArray().apply { next.ledger.forEach { put(ledgerToJson(it)) } })
        root.put("sessions", JSONArray().apply { next.sessions.forEach { put(sessionToJson(it)) } })
        root.put("cards", JSONArray().apply { next.cards.forEach { put(cardToJson(it)) } })
        root.put("clues", JSONArray().apply { next.clues.forEach { put(clueToJson(it)) } })
        root.put("debts", JSONArray().apply { next.debts.forEach { put(debtToJson(it)) } })
        root.put("reviews", JSONArray().apply { next.reviews.forEach { put(reviewToJson(it)) } })
        return root
    }

    fun decode(root: JSONObject) = GuestDataSnapshot(
        profile = root.optJSONObject("profile")?.let(::jsonToProfile),
        habits = root.optJSONArray("habits").toObjList(::jsonToHabit),
        ledger = root.optJSONArray("ledger").toObjList(::jsonToLedger),
        sessions = root.optJSONArray("sessions").toObjList(::jsonToSession),
        cards = root.optJSONArray("cards").toObjList(::jsonToCard),
        clues = root.optJSONArray("clues").toObjList(::jsonToClue),
        debts = root.optJSONArray("debts").toObjList(::jsonToDebt),
        reviews = root.optJSONArray("reviews").toObjList(::jsonToReview)
    )

    private inline fun <T> JSONArray?.toObjList(mapper: (JSONObject) -> T): List<T> {
        if (this == null) return emptyList()
        val list = ArrayList<T>(length())
        val ids = mutableSetOf<String>()
        for (i in 0 until length()) {
            val obj = optJSONObject(i) ?: continue
            val id = obj.optString("id")
            if (id.matches(GUEST_ID) && ids.add(id)) list.add(mapper(obj))
        }
        return list
    }

    private fun tsToMs(ts: Timestamp?): Long = ts?.toDate()?.time ?: System.currentTimeMillis()
    private fun msToTs(ms: Long): Timestamp = Timestamp(Date(if (ms in 1..253402300799999L) ms else System.currentTimeMillis()))

    private fun profileToJson(p: UserProfile) = JSONObject().apply {
        put("id", p.id)
        put("userId", p.userId)
        put("displayName", p.displayName)
        put("ruleScore", p.ruleScore)
        put("punishmentThreshold", p.punishmentThreshold)
        put("themeState", p.themeState)
        put("backgroundPolicy", p.backgroundPolicy)
        put("danmakuLevel", p.danmakuLevel)
        put("mentorStyle", p.mentorStyle)
        put("emberCount", p.emberCount)
        put("streakDays", p.streakDays)
        put("totalThinkMinutes", p.totalThinkMinutes)
        put("totalEpiphanies", p.totalEpiphanies)
        put("petHealth", p.petHealth)
        put("petLevel", p.petLevel)
        put("petLazyStreak", p.petLazyStreak)
        put("petRecoveryStreak", p.petRecoveryStreak)
        put("petRunaway", p.petRunaway)
        put("petNote", p.petNote)
        put("createdAtMs", tsToMs(p.createdAt))
        put("updatedAtMs", tsToMs(p.updatedAt))
    }

    private fun jsonToProfile(o: JSONObject): UserProfile {
        return UserProfile(
            id = ownerId,
            userId = ownerId,
            displayName = o.optString("displayName", "游客学子"),
            ruleScore = o.optInt("ruleScore", 80),
            punishmentThreshold = o.optInt("punishmentThreshold", 60),
            backgroundPolicy = o.optString("backgroundPolicy"),
            mentorStyle = o.optString("mentorStyle", "STRICT_MASTER"),
            emberCount = o.optInt("emberCount", 1),
            streakDays = o.optInt("streakDays", 0),
            totalThinkMinutes = o.optInt("totalThinkMinutes", 0),
            totalEpiphanies = o.optInt("totalEpiphanies", 0),
            petHealth = o.optInt("petHealth", 85),
            petLevel = o.optInt("petLevel", 1),
            petLazyStreak = o.optInt("petLazyStreak", 0),
            petRecoveryStreak = o.optInt("petRecoveryStreak", 0),
            petRunaway = o.optBoolean("petRunaway", false),
            petNote = o.optString("petNote", "墨灵正守在书案旁，等待今日第一缕思考微光。"),
            createdAt = msToTs(o.optLong("createdAtMs")),
            updatedAt = msToTs(o.optLong("updatedAtMs"))
        ).normalized()
    }

    private fun habitToJson(h: HabitRule) = JSONObject().apply {
        put("id", h.id)
        put("userId", h.userId)
        put("title", h.title)
        put("domain", h.domain)
        put("moduleType", h.moduleType)
        put("status", h.status)
        put("targetDesc", h.targetDesc)
        put("targetValue", h.targetValue)
        put("unit", h.unit)
        put("penaltyPoints", h.penaltyPoints)
        put("rewardPoints", h.rewardPoints)
        put("sleepCutoffHour", h.sleepCutoffHour)
        put("sleepCutoffMinute", h.sleepCutoffMinute)
        put("recentFailures", h.recentFailures)
        put("recentSuccesses", h.recentSuccesses)
        put("calibrationStep", h.calibrationStep)
        put("createdAtMs", tsToMs(h.createdAt))
        put("updatedAtMs", tsToMs(h.updatedAt))
    }

    private fun jsonToHabit(o: JSONObject) = HabitRule(
        id = o.optString("id"),
        userId = ownerId,
        title = o.optString("title"),
        domain = o.optString("domain", "深度学习"),
        moduleType = o.optString("moduleType", HabitModuleType.DEEP_THINKING.name),
        status = o.optString("status", HabitStatus.ACTIVE.name),
        targetDesc = o.optString("targetDesc"),
        targetValue = o.optInt("targetValue", 1),
        unit = o.optString("unit", "次"),
        penaltyPoints = o.optInt("penaltyPoints", 5),
        rewardPoints = o.optInt("rewardPoints", 5),
        sleepCutoffHour = o.optInt("sleepCutoffHour", 23),
        sleepCutoffMinute = o.optInt("sleepCutoffMinute", 30),
        recentFailures = o.optInt("recentFailures", 0),
        recentSuccesses = o.optInt("recentSuccesses", 0),
        calibrationStep = o.optInt("calibrationStep", 0),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    ).normalized()

    private fun ledgerToJson(e: ScoreLedgerEntry) = JSONObject().apply {
        put("id", e.id)
        put("userId", e.userId)
        put("delta", e.delta)
        put("scoreBefore", e.scoreBefore)
        put("scoreAfter", e.scoreAfter)
        put("reason", e.reason)
        put("evidenceSummary", e.evidenceSummary)
        put("sourceModule", e.sourceModule)
        put("provisional", e.provisional)
        put("createdAtMs", tsToMs(e.createdAt))
        put("updatedAtMs", tsToMs(e.updatedAt))
    }

    private fun jsonToLedger(o: JSONObject) = ScoreLedgerEntry(
        id = o.optString("id"),
        userId = ownerId,
        delta = o.optInt("delta", 0),
        scoreBefore = o.optInt("scoreBefore", 80),
        scoreAfter = o.optInt("scoreAfter", 80),
        reason = o.optString("reason"),
        evidenceSummary = o.optString("evidenceSummary"),
        sourceModule = o.optString("sourceModule", LedgerSourceModule.SOCRATIC.name),
        provisional = o.optBoolean("provisional", false),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    ).normalized()

    private fun sessionToJson(s: SocraticSession) = JSONObject().apply {
        put("id", s.id)
        put("userId", s.userId)
        put("domain", s.domain)
        put("promptTitle", s.promptTitle)
        put("track", s.track)
        put("state", s.state)
        put("mentorStyle", s.mentorStyle)
        put("draftText", s.draftText)
        put("stuckPoint", s.stuckPoint)
        put("hintL1", s.hintL1)
        put("hintL2", s.hintL2)
        put("hintL3", s.hintL3)
        put("feynmanDraft", s.feynmanDraft)
        put("feynmanProbe", s.feynmanProbe)
        put("failCountAtLevel", s.failCountAtLevel)
        put("circuitBreakerTripped", s.circuitBreakerTripped)
        put("unripeFruit", s.unripeFruit)
        put("nextReforgeEpochMs", s.nextReforgeEpochMs)
        put("durationMinutes", s.durationMinutes)
        put("linkedClueId", s.linkedClueId)
        put("createdAtMs", tsToMs(s.createdAt))
        put("updatedAtMs", tsToMs(s.updatedAt))
    }

    private fun jsonToSession(o: JSONObject) = SocraticSession(
        id = o.optString("id"),
        userId = ownerId,
        domain = o.optString("domain", "深度思考"),
        promptTitle = o.optString("promptTitle"),
        track = o.optString("track", "REGULAR"),
        state = o.optString("state", "LOCKED"),
        mentorStyle = o.optString("mentorStyle", "STRICT_MASTER"),
        draftText = o.optString("draftText"),
        stuckPoint = o.optString("stuckPoint"),
        hintL1 = o.optString("hintL1"),
        hintL2 = o.optString("hintL2"),
        hintL3 = o.optString("hintL3"),
        feynmanDraft = o.optString("feynmanDraft"),
        feynmanProbe = o.optString("feynmanProbe"),
        failCountAtLevel = o.optInt("failCountAtLevel", 0),
        circuitBreakerTripped = o.optBoolean("circuitBreakerTripped", false),
        unripeFruit = o.optBoolean("unripeFruit", false),
        nextReforgeEpochMs = o.optLong("nextReforgeEpochMs", 0L),
        durationMinutes = o.optInt("durationMinutes", 1),
        linkedClueId = o.optString("linkedClueId"),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    ).normalized()

    private fun cardToJson(c: CrystallizationCard) = JSONObject().apply {
        put("id", c.id)
        put("userId", c.userId)
        put("domain", c.domain)
        put("title", c.title)
        put("originalStuckPoint", c.originalStuckPoint)
        put("ahaMoment", c.ahaMoment)
        put("finalArticulation", c.finalArticulation)
        put("tomorrowTeaser", c.tomorrowTeaser)
        put("unripeFruit", c.unripeFruit)
        put("nextReforgeEpochMs", c.nextReforgeEpochMs)
        put("reforgedCount", c.reforgedCount)
        put("createdAtMs", tsToMs(c.createdAt))
        put("updatedAtMs", tsToMs(c.updatedAt))
    }

    private fun jsonToCard(o: JSONObject) = CrystallizationCard(
        id = o.optString("id"),
        userId = ownerId,
        domain = o.optString("domain", "深度思考"),
        title = o.optString("title"),
        originalStuckPoint = o.optString("originalStuckPoint"),
        ahaMoment = o.optString("ahaMoment"),
        finalArticulation = o.optString("finalArticulation"),
        tomorrowTeaser = o.optString("tomorrowTeaser"),
        unripeFruit = o.optBoolean("unripeFruit", false),
        nextReforgeEpochMs = o.optLong("nextReforgeEpochMs", 0L),
        reforgedCount = o.optInt("reforgedCount", 0),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    ).normalized()

    private fun clueToJson(c: MultimodalClue) = JSONObject().apply {
        put("id", c.id)
        put("userId", c.userId)
        put("sourceType", c.sourceType)
        put("title", c.title)
        put("rawSource", c.rawSource)
        put("questionPrompt", c.questionPrompt)
        put("clueL1", c.clueL1)
        put("clueL2", c.clueL2)
        put("clueL3", c.clueL3)
        put("anchorRef", c.anchorRef)
        put("hesitationNotes", c.hesitationNotes)
        put("createdAtMs", tsToMs(c.createdAt))
        put("updatedAtMs", tsToMs(c.updatedAt))
    }

    private fun jsonToClue(o: JSONObject) = MultimodalClue(
        id = o.optString("id"),
        userId = ownerId,
        sourceType = o.optString("sourceType", "TEXT_CLIPBOARD"),
        title = o.optString("title"),
        rawSource = o.optString("rawSource"),
        questionPrompt = o.optString("questionPrompt"),
        clueL1 = o.optString("clueL1"),
        clueL2 = o.optString("clueL2"),
        clueL3 = o.optString("clueL3"),
        anchorRef = o.optString("anchorRef"),
        hesitationNotes = o.optString("hesitationNotes"),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    ).normalized()

    private fun debtToJson(d: PhysicalDebt) = JSONObject().apply {
        put("id", d.id)
        put("userId", d.userId)
        put("exerciseType", d.exerciseType)
        put("baseAmount", d.baseAmount)
        put("completedAmount", d.completedAmount)
        put("interestPercent", d.interestPercent)
        put("status", d.status)
        put("reason", d.reason)
        put("dueEpochMs", d.dueEpochMs)
        put("createdAtMs", tsToMs(d.createdAt))
        put("updatedAtMs", tsToMs(d.updatedAt))
    }

    private fun jsonToDebt(o: JSONObject) = PhysicalDebt(
        id = o.optString("id"),
        userId = ownerId,
        exerciseType = o.optString("exerciseType", ExerciseType.SQUATS.name),
        baseAmount = o.optInt("baseAmount", 20),
        completedAmount = o.optInt("completedAmount", 0),
        interestPercent = o.optInt("interestPercent", 0),
        status = o.optString("status", DebtStatus.PENDING.name),
        reason = o.optString("reason"),
        dueEpochMs = o.optLong("dueEpochMs", 0L),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    ).normalized()

    private fun reviewToJson(r: DelayedReviewItem) = JSONObject().apply {
        put("id", r.id)
        put("userId", r.userId)
        put("habitId", r.habitId)
        put("topic", r.topic)
        put("promptQuestion", r.promptQuestion)
        put("expectedConcept", r.expectedConcept)
        put("provisionalPoints", r.provisionalPoints)
        put("unlockEpochMs", r.unlockEpochMs)
        put("status", r.status)
        put("userResponse", r.userResponse)
        put("aiFeedback", r.aiFeedback)
        put("createdAtMs", tsToMs(r.createdAt))
        put("updatedAtMs", tsToMs(r.updatedAt))
    }

    private fun jsonToReview(o: JSONObject) = DelayedReviewItem(
        id = o.optString("id"),
        userId = ownerId,
        habitId = o.optString("habitId"),
        topic = o.optString("topic"),
        promptQuestion = o.optString("promptQuestion"),
        expectedConcept = o.optString("expectedConcept"),
        provisionalPoints = o.optInt("provisionalPoints", 3),
        unlockEpochMs = o.optLong("unlockEpochMs", 0L),
        status = o.optString("status", ReviewStatus.READY.name),
        userResponse = o.optString("userResponse"),
        aiFeedback = o.optString("aiFeedback"),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    ).normalized()
}
