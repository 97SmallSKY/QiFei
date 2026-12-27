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
import com.example.domain.RuleScoreEngine
import com.example.domain.ScoreLedgerEntry
import com.example.domain.SocraticSession
import com.example.domain.UserProfile
import com.google.firebase.Timestamp
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

data class GuestDataSnapshot(
    val profile: UserProfile?,
    val habits: List<HabitRule>,
    val ledger: List<ScoreLedgerEntry>,
    val sessions: List<SocraticSession>,
    val cards: List<CrystallizationCard>,
    val clues: List<MultimodalClue>,
    val debts: List<PhysicalDebt>,
    val reviews: List<DelayedReviewItem>
) {
    fun hasMeaningfulProgress(): Boolean =
        ledger.isNotEmpty() || sessions.isNotEmpty() || cards.isNotEmpty() ||
            clues.isNotEmpty() || debts.isNotEmpty() || reviews.isNotEmpty() ||
            habits.size > 2 || (profile != null && (profile.ruleScore != 80 || profile.totalEpiphanies > 0 || profile.totalThinkMinutes > 0))
}

/**
 * Strictly device-local repository for Guest Mode (游客模式).
 * Never invokes Firebase Auth or Firestore; persists all state atomically as JSON in app filesDir.
 */
class LocalGuestQiFeiRepository(
    private val storageFile: File
) : QiFeiDataSource {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, GUEST_STORE_FILE))

    private val mutex = Mutex()

    private val profileFlow = MutableStateFlow<UserProfile?>(null)
    private val habitsFlow = MutableStateFlow<List<HabitRule>>(emptyList())
    private val ledgerFlow = MutableStateFlow<List<ScoreLedgerEntry>>(emptyList())
    private val sessionsFlow = MutableStateFlow<List<SocraticSession>>(emptyList())
    private val cardsFlow = MutableStateFlow<List<CrystallizationCard>>(emptyList())
    private val cluesFlow = MutableStateFlow<List<MultimodalClue>>(emptyList())
    private val debtsFlow = MutableStateFlow<List<PhysicalDebt>>(emptyList())
    private val reviewsFlow = MutableStateFlow<List<DelayedReviewItem>>(emptyList())

    private var loadedFromDisk = false

    suspend fun loadSnapshotForMigration(): GuestDataSnapshot = mutex.withLock {
        if (!loadedFromDisk) {
            loadFromDiskLocked()
            loadedFromDisk = true
        }
        GuestDataSnapshot(
            profile = profileFlow.value,
            habits = habitsFlow.value,
            ledger = ledgerFlow.value,
            sessions = sessionsFlow.value,
            cards = cardsFlow.value,
            clues = cluesFlow.value,
            debts = debtsFlow.value,
            reviews = reviewsFlow.value
        )
    }

    suspend fun clearLocalGuestFile() = mutex.withLock {
        val cleared = withContext(Dispatchers.IO) { !storageFile.exists() || storageFile.delete() }
        if (!cleared) return@withLock false
        profileFlow.value = null
        habitsFlow.value = emptyList()
        ledgerFlow.value = emptyList()
        sessionsFlow.value = emptyList()
        cardsFlow.value = emptyList()
        cluesFlow.value = emptyList()
        debtsFlow.value = emptyList()
        reviewsFlow.value = emptyList()
        loadedFromDisk = false
        true
    }

    private inline fun <T> guestWrite(block: () -> T): Result<T> = try {
        Result.success(block())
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
            mutex.withLock {
                if (!loadedFromDisk) {
                    loadFromDiskLocked()
                    loadedFromDisk = true
                }
                if (profileFlow.value == null) {
                    val safeName = displayName?.trim()?.ifBlank { "游客学子" }?.take(60) ?: "游客学子"
                    val now = nowTs()
                    profileFlow.value = UserProfile(
                        id = GUEST_UID,
                        userId = GUEST_UID,
                        displayName = safeName,
                        createdAt = now,
                        updatedAt = now
                    )
                    if (habitsFlow.value.isEmpty()) {
                        val sleepHabit = HabitRule(
                            id = newId(),
                            userId = GUEST_UID,
                            title = "子时前收心早睡",
                            domain = "作息节律",
                            moduleType = HabitModuleType.EARLY_SLEEP.name,
                            status = HabitStatus.ACTIVE.name,
                            targetDesc = "23:30 - 06:30 娱乐应用累计不超 3 分钟",
                            targetValue = 3,
                            unit = "分钟",
                            penaltyPoints = 5,
                            rewardPoints = 5,
                            sleepCutoffHour = 23,
                            sleepCutoffMinute = 30,
                            createdAt = now,
                            updatedAt = now
                        )
                        val thinkHabit = HabitRule(
                            id = newId(),
                            userId = GUEST_UID,
                            title = "每日深度闭关一题",
                            domain = "深度思考",
                            moduleType = HabitModuleType.DEEP_THINKING.name,
                            status = HabitStatus.ACTIVE.name,
                            targetDesc = "完成独立草稿推演与费曼复述结晶",
                            targetValue = 1,
                            unit = "题",
                            penaltyPoints = 5,
                            rewardPoints = 5,
                            createdAt = now,
                            updatedAt = now
                        )
                        habitsFlow.value = listOf(sleepHabit, thinkHabit)
                    }
                    persistToDiskLocked()
                }
            }
        }

    override fun observeProfile(): Flow<UserProfile?> = profileFlow.asStateFlow()
    override fun observeHabits(): Flow<List<HabitRule>> = habitsFlow.asStateFlow()
    override fun observeLedger(): Flow<List<ScoreLedgerEntry>> = ledgerFlow.asStateFlow()
    override fun observeSessions(): Flow<List<SocraticSession>> = sessionsFlow.asStateFlow()
    override fun observeCards(): Flow<List<CrystallizationCard>> = cardsFlow.asStateFlow()
    override fun observeClues(): Flow<List<MultimodalClue>> = cluesFlow.asStateFlow()
    override fun observeDebts(): Flow<List<PhysicalDebt>> = debtsFlow.asStateFlow()
    override fun observeReviews(): Flow<List<DelayedReviewItem>> = reviewsFlow.asStateFlow()

    override suspend fun updateMentorStyle(style: MentorStyle): Result<Unit> = guestWrite {
        mutex.withLock {
            val current = profileFlow.value ?: return@withLock
            profileFlow.value = current.copy(mentorStyle = style.name, updatedAt = nowTs())
            persistToDiskLocked()
        }
    }

    override suspend fun updateDampBackgroundMode(policy: BackgroundPolicy): Result<Unit> = guestWrite {
        mutex.withLock {
            val current = profileFlow.value ?: return@withLock
            profileFlow.value = current.copy(backgroundPolicy = policy.name, updatedAt = nowTs())
            persistToDiskLocked()
        }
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
        successfulHabit: HabitRule?
    ): Result<Boolean> = guestWrite {
        mutex.withLock {
            val base = profileFlow.value ?: currentProfile
            val settled = RuleScoreEngine.settleScore(
                currentScore = base.ruleScore,
                delta = delta,
                punishmentThreshold = base.punishmentThreshold,
                preferredDampBackground = base.resolvedBackgroundPolicy()
            )
            val isViolation = delta < 0
            val epiphanies = base.totalEpiphanies + addedEpiphanies.coerceAtLeast(0)
            val pet = RuleScoreEngine.updatePet(base, settled.newScore, isViolation, epiphanies)
            val streak = if (updateStreak) {
                RuleScoreEngine.updateStreakAndEmbers(
                    currentStreak = base.streakDays,
                    currentEmbers = base.emberCount,
                    succeededToday = succeededStreak
                )
            } else null

            val now = nowTs()
            profileFlow.value = base.copy(
                ruleScore = settled.newScore,
                themeState = settled.themeState.name,
                backgroundPolicy = settled.backgroundPolicy.name,
                danmakuLevel = settled.danmakuLevel.name,
                petHealth = pet.petHealth,
                petLevel = pet.petLevel,
                petLazyStreak = pet.petLazyStreak,
                petRecoveryStreak = pet.petRecoveryStreak,
                petRunaway = pet.petRunaway,
                petNote = pet.petNote.take(300),
                totalThinkMinutes = base.totalThinkMinutes + addedThinkMinutes.coerceAtLeast(0),
                totalEpiphanies = epiphanies,
                streakDays = streak?.streakDays ?: base.streakDays,
                emberCount = streak?.emberCount ?: base.emberCount,
                updatedAt = now
            )

            val entry = ScoreLedgerEntry(
                id = newId(),
                userId = GUEST_UID,
                delta = delta.coerceIn(-100, 100),
                scoreBefore = base.ruleScore,
                scoreAfter = settled.newScore,
                reason = reason.trim().ifBlank { "规则结算" }.take(200),
                evidenceSummary = evidenceSummary.take(500),
                sourceModule = sourceModule.name,
                provisional = provisional,
                createdAt = now,
                updatedAt = now
            )
            ledgerFlow.value = (listOf(entry) + ledgerFlow.value).take(40)

            if (successfulHabit != null) {
                habitsFlow.value = habitsFlow.value.map { habit ->
                    if (habit.id != successfulHabit.id) habit
                    else habit.copy(recentSuccesses = successfulHabit.recentSuccesses, updatedAt = now)
                }
            }

            if (isViolation && spawnPhysicalDebtOnViolation) {
                val debt = PhysicalDebt(
                    id = newId(),
                    userId = GUEST_UID,
                    exerciseType = ExerciseType.SQUATS.name,
                    baseAmount = 20,
                    completedAmount = 0,
                    interestPercent = 0,
                    status = DebtStatus.PENDING.name,
                    reason = reason.take(180),
                    dueEpochMs = System.currentTimeMillis() + 48L * 3_600_000L,
                    createdAt = now,
                    updatedAt = now
                )
                debtsFlow.value = (listOf(debt) + debtsFlow.value).take(30)
            }

            persistToDiskLocked()
            settled.shouldDestroyLocalSnap
        }
    }

    override suspend fun createHabit(habit: HabitRule): Result<String> = guestWrite {
        mutex.withLock {
            val id = newId()
            val now = nowTs()
            val item = habit.copy(
                id = id,
                userId = GUEST_UID,
                createdAt = now,
                updatedAt = now
            )
            habitsFlow.value = listOf(item) + habitsFlow.value
            persistToDiskLocked()
            id
        }
    }

    override suspend fun updateHabit(habitId: String, fields: Map<String, Any>): Result<Unit> = guestWrite {
        mutex.withLock {
            val now = nowTs()
            habitsFlow.value = habitsFlow.value.map { h ->
                if (h.id != habitId) h else h.copy(
                    title = (fields["title"] as? String) ?: h.title,
                    domain = (fields["domain"] as? String) ?: h.domain,
                    status = (fields["status"] as? String) ?: h.status,
                    targetDesc = (fields["targetDesc"] as? String) ?: h.targetDesc,
                    targetValue = (fields["targetValue"] as? Number)?.toInt() ?: h.targetValue,
                    unit = (fields["unit"] as? String) ?: h.unit,
                    penaltyPoints = (fields["penaltyPoints"] as? Number)?.toInt() ?: h.penaltyPoints,
                    sleepCutoffHour = (fields["sleepCutoffHour"] as? Number)?.toInt() ?: h.sleepCutoffHour,
                    sleepCutoffMinute = (fields["sleepCutoffMinute"] as? Number)?.toInt() ?: h.sleepCutoffMinute,
                    recentFailures = (fields["recentFailures"] as? Number)?.toInt() ?: h.recentFailures,
                    recentSuccesses = (fields["recentSuccesses"] as? Number)?.toInt() ?: h.recentSuccesses,
                    calibrationStep = (fields["calibrationStep"] as? Number)?.toInt() ?: h.calibrationStep,
                    updatedAt = now
                )
            }
            persistToDiskLocked()
        }
    }

    override suspend fun deleteHabit(habitId: String): Result<Unit> = guestWrite {
        mutex.withLock {
            habitsFlow.value = habitsFlow.value.filterNot { it.id == habitId }
            persistToDiskLocked()
        }
    }

    override suspend fun createSession(session: SocraticSession): Result<String> = guestWrite {
        mutex.withLock {
            val id = newId()
            val now = nowTs()
            val item = session.copy(
                id = id,
                userId = GUEST_UID,
                createdAt = now,
                updatedAt = now
            )
            sessionsFlow.value = (listOf(item) + sessionsFlow.value).take(25)
            persistToDiskLocked()
            id
        }
    }

    override suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit> = guestWrite {
        mutex.withLock {
            val now = nowTs()
            val updatedList = sessionsFlow.value.map { s ->
                if (s.id != sessionId) s else s.copy(
                    track = (fields["track"] as? String) ?: s.track,
                    state = (fields["state"] as? String) ?: s.state,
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
                    durationMinutes = (fields["durationMinutes"] as? Number)?.toInt() ?: s.durationMinutes,
                    updatedAt = now
                )
            }
            sessionsFlow.value = updatedList.sortedByDescending { it.updatedAt?.toDate()?.time ?: 0L }
            persistToDiskLocked()
        }
    }

    override suspend fun createCard(card: CrystallizationCard): Result<String> = guestWrite {
        mutex.withLock {
            val id = newId()
            val now = nowTs()
            val item = card.copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
            cardsFlow.value = listOf(item) + cardsFlow.value
            persistToDiskLocked()
            id
        }
    }

    override suspend fun updateCard(cardId: String, fields: Map<String, Any>): Result<Unit> = guestWrite {
        mutex.withLock {
            val now = nowTs()
            cardsFlow.value = cardsFlow.value.map { c ->
                if (c.id != cardId) c else c.copy(
                    unripeFruit = (fields["unripeFruit"] as? Boolean) ?: c.unripeFruit,
                    nextReforgeEpochMs = (fields["nextReforgeEpochMs"] as? Long) ?: c.nextReforgeEpochMs,
                    reforgedCount = (fields["reforgedCount"] as? Number)?.toInt() ?: c.reforgedCount,
                    updatedAt = now
                )
            }
            persistToDiskLocked()
        }
    }

    override suspend fun createClue(clue: MultimodalClue): Result<String> = guestWrite {
        mutex.withLock {
            val id = newId()
            val now = nowTs()
            val item = clue.copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
            cluesFlow.value = (listOf(item) + cluesFlow.value).take(40)
            persistToDiskLocked()
            id
        }
    }

    override suspend fun deleteClue(clueId: String): Result<Unit> = guestWrite {
        mutex.withLock {
            cluesFlow.value = cluesFlow.value.filterNot { it.id == clueId }
            persistToDiskLocked()
        }
    }

    override suspend fun createDebt(debt: PhysicalDebt): Result<String> = guestWrite {
        mutex.withLock {
            val id = newId()
            val now = nowTs()
            val item = debt.copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
            debtsFlow.value = (listOf(item) + debtsFlow.value).take(30)
            persistToDiskLocked()
            id
        }
    }

    override suspend fun updateDebt(debtId: String, completedAmount: Int, status: DebtStatus): Result<Unit> = guestWrite {
        mutex.withLock {
            val now = nowTs()
            debtsFlow.value = debtsFlow.value.map { d ->
                if (d.id != debtId) d else d.copy(
                    completedAmount = completedAmount.coerceIn(0, 1000),
                    status = status.name,
                    updatedAt = now
                )
            }
            persistToDiskLocked()
        }
    }

    override suspend fun createDelayedReview(item: DelayedReviewItem): Result<String> = guestWrite {
        mutex.withLock {
            val id = newId()
            val now = nowTs()
            val saved = item.copy(id = id, userId = GUEST_UID, createdAt = now, updatedAt = now)
            reviewsFlow.value = listOf(saved) + reviewsFlow.value
            persistToDiskLocked()
            id
        }
    }

    override suspend fun updateDelayedReview(
        reviewId: String,
        status: ReviewStatus,
        userResponse: String,
        aiFeedback: String
    ): Result<Unit> = guestWrite {
        mutex.withLock {
            val now = nowTs()
            reviewsFlow.value = reviewsFlow.value.map { r ->
                if (r.id != reviewId) r else r.copy(
                    status = status.name,
                    userResponse = userResponse.take(1500),
                    aiFeedback = aiFeedback.take(1000),
                    updatedAt = now
                )
            }
            persistToDiskLocked()
        }
    }

    // ==================== ATOMIC LOCAL JSON PERSISTENCE ====================

    private suspend fun persistToDiskLocked() = withContext(Dispatchers.IO) {
        val root = JSONObject()
        profileFlow.value?.let { root.put("profile", profileToJson(it)) }
        root.put("habits", JSONArray().apply { habitsFlow.value.forEach { put(habitToJson(it)) } })
        root.put("ledger", JSONArray().apply { ledgerFlow.value.forEach { put(ledgerToJson(it)) } })
        root.put("sessions", JSONArray().apply { sessionsFlow.value.forEach { put(sessionToJson(it)) } })
        root.put("cards", JSONArray().apply { cardsFlow.value.forEach { put(cardToJson(it)) } })
        root.put("clues", JSONArray().apply { cluesFlow.value.forEach { put(clueToJson(it)) } })
        root.put("debts", JSONArray().apply { debtsFlow.value.forEach { put(debtToJson(it)) } })
        root.put("reviews", JSONArray().apply { reviewsFlow.value.forEach { put(reviewToJson(it)) } })

        storageFile.parentFile?.mkdirs()
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(storageFile)) throw IOException("游客记录写入失败，原文件已保留。")
    }

    private suspend fun loadFromDiskLocked() = withContext(Dispatchers.IO) {
        if (!storageFile.exists() || storageFile.length() == 0L) return@withContext
        try {
            val root = JSONObject(storageFile.readText(Charsets.UTF_8))
            profileFlow.value = root.optJSONObject("profile")?.let(::jsonToProfile)
            habitsFlow.value = root.optJSONArray("habits").toObjList(::jsonToHabit)
            ledgerFlow.value = root.optJSONArray("ledger").toObjList(::jsonToLedger)
            sessionsFlow.value = root.optJSONArray("sessions").toObjList(::jsonToSession)
            cardsFlow.value = root.optJSONArray("cards").toObjList(::jsonToCard)
            cluesFlow.value = root.optJSONArray("clues").toObjList(::jsonToClue)
            debtsFlow.value = root.optJSONArray("debts").toObjList(::jsonToDebt)
            reviewsFlow.value = root.optJSONArray("reviews").toObjList(::jsonToReview)
        } catch (e: JSONException) {
            val backup = File(storageFile.parentFile, "${storageFile.name}.damaged")
            if (backup.exists() || !storageFile.renameTo(backup)) throw IOException("游客记录损坏，原文件已保留。", e)
            Log.w(TAG, "已保留损坏的游客记录，重新初始化。")
        }
    }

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
        val score = o.optInt("ruleScore", 80).coerceIn(0, 200)
        val threshold = o.optInt("punishmentThreshold", 60).coerceIn(10, 100)
        val state = RuleScoreEngine.settleScore(score, 0, threshold, BackgroundPolicy.fromWire(o.optString("backgroundPolicy")))
        return UserProfile(
            id = o.optString("id", GUEST_UID),
            userId = o.optString("userId", GUEST_UID),
            displayName = o.optString("displayName", "游客学子"),
            ruleScore = score,
            punishmentThreshold = threshold,
            themeState = state.themeState.name,
            backgroundPolicy = state.backgroundPolicy.name,
            danmakuLevel = state.danmakuLevel.name,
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
        )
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
        userId = o.optString("userId", GUEST_UID),
        title = o.optString("title"),
        domain = o.optString("domain", "深度学习"),
        moduleType = o.optString("moduleType", HabitModuleType.DEEP_THINKING.name),
        status = o.optString("status", HabitStatus.ACTIVE.name),
        targetDesc = o.optString("targetDesc"),
        targetValue = o.optInt("targetValue", 1),
        unit = o.optString("unit", "次"),
        penaltyPoints = o.optInt("penaltyPoints", 5),
        rewardPoints = o.optInt("rewardPoints", 5),
        sleepCutoffHour = o.optInt("sleepCutoffHour", 23).coerceIn(0, 23),
        sleepCutoffMinute = o.optInt("sleepCutoffMinute", 30).coerceIn(0, 59),
        recentFailures = o.optInt("recentFailures", 0),
        recentSuccesses = o.optInt("recentSuccesses", 0),
        calibrationStep = o.optInt("calibrationStep", 0),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    )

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
        userId = o.optString("userId", GUEST_UID),
        delta = o.optInt("delta", 0),
        scoreBefore = o.optInt("scoreBefore", 80),
        scoreAfter = o.optInt("scoreAfter", 80),
        reason = o.optString("reason"),
        evidenceSummary = o.optString("evidenceSummary"),
        sourceModule = o.optString("sourceModule", LedgerSourceModule.SOCRATIC.name),
        provisional = o.optBoolean("provisional", false),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    )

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
        userId = o.optString("userId", GUEST_UID),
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
    )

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
        userId = o.optString("userId", GUEST_UID),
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
    )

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
        userId = o.optString("userId", GUEST_UID),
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
    )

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
        userId = o.optString("userId", GUEST_UID),
        exerciseType = o.optString("exerciseType", ExerciseType.SQUATS.name),
        baseAmount = o.optInt("baseAmount", 20).coerceIn(1, 500),
        completedAmount = o.optInt("completedAmount", 0).coerceIn(0, 1000),
        interestPercent = o.optInt("interestPercent", 0).coerceIn(0, 200),
        status = o.optString("status", DebtStatus.PENDING.name),
        reason = o.optString("reason"),
        dueEpochMs = o.optLong("dueEpochMs", 0L),
        createdAt = msToTs(o.optLong("createdAtMs")),
        updatedAt = msToTs(o.optLong("updatedAtMs"))
    )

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
        userId = o.optString("userId", GUEST_UID),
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
    )
}
