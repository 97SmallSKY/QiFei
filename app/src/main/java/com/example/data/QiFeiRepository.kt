package com.example.data

import android.content.Context
import com.example.R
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
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class QiFeiRepository(private val db: FirebaseFirestore) : QiFeiDataSource {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("请先使用 Google 账号登录再访问云端书院数据。")
        }
        return uid
    }

    private fun userDoc(uid: String) = db.collection("users").document(uid)

    override suspend fun ensureUserProfileInitialized(displayName: String?): Result<Unit> {
        var path = "users"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid)
            path = ref.path
            val snap = ref.get().await()
            if (!snap.exists()) {
                val safeName = displayName?.trim()?.ifBlank { "书院学子" }?.take(60) ?: "书院学子"
                val initial = UserProfile(userId = uid, displayName = safeName)
                ref.set(initial.toCreateMap(uid)).await()

                // Seed two real starter contracts so user immediately experiences early sleep & deep thinking
                val sleepHabit = HabitRule(
                    userId = uid,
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
                    sleepCutoffMinute = 30
                )
                val thinkHabit = HabitRule(
                    userId = uid,
                    title = "每日深度闭关一题",
                    domain = "深度思考",
                    moduleType = HabitModuleType.DEEP_THINKING.name,
                    status = HabitStatus.ACTIVE.name,
                    targetDesc = "完成独立草稿推演与费曼复述结晶",
                    targetValue = 1,
                    unit = "题",
                    penaltyPoints = 5,
                    rewardPoints = 5
                )
                ref.collection("habits").document().set(sleepHabit.toCreateMap(uid)).await()
                ref.collection("habits").document().set(thinkHabit.toCreateMap(uid)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    /**
     * Migrates locally saved Guest Mode records into the authenticated user's Firestore space.
     * Preserves all Firestore schema invariants (owner-scoped userId + FieldValue.serverTimestamp()).
     */
    suspend fun importGuestSnapshot(snapshot: GuestDataSnapshot, googleDisplayName: String?): Result<Int> {
        var path = "users"
        return try {
            val uid = requireUserId()
            val uRef = userDoc(uid)
            path = uRef.path

            val existingSnap = uRef.get().await()
            var importedCount = 0

            val guestProfile = snapshot.profile
            if (!existingSnap.exists()) {
                val safeName = googleDisplayName?.trim()?.ifBlank { guestProfile?.displayName ?: "书院学子" }?.take(60)
                    ?: guestProfile?.displayName
                    ?: "书院学子"
                val mergedProfile = (guestProfile ?: UserProfile(userId = uid)).copy(
                    userId = uid,
                    displayName = safeName
                )
                uRef.set(mergedProfile.toCreateMap(uid)).await()
                importedCount++
            } else if (guestProfile != null && snapshot.hasMeaningfulProgress()) {
                val cloudProfile = existingSnap.toObject(UserProfile::class.java)
                val mergedMinutes = maxOf(cloudProfile?.totalThinkMinutes ?: 0, guestProfile.totalThinkMinutes)
                val mergedEpiphanies = maxOf(cloudProfile?.totalEpiphanies ?: 0, guestProfile.totalEpiphanies)
                uRef.update(
                    mapOf(
                        "totalThinkMinutes" to mergedMinutes,
                        "totalEpiphanies" to mergedEpiphanies,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            // Copy guest subcollections using fresh Firestore document IDs to avoid collisions
            val existingHabitTitles = uRef.collection("habits").get().await().documents
                .mapNotNull { it.getString("title") }
                .toSet()

            snapshot.habits.filterNot { it.title in existingHabitTitles }.forEach { h ->
                uRef.collection("habits").document().set(h.toCreateMap(uid)).await()
                importedCount++
            }
            snapshot.sessions.forEach { s ->
                uRef.collection("sessions").document().set(s.toCreateMap(uid)).await()
                importedCount++
            }
            snapshot.cards.forEach { c ->
                uRef.collection("cards").document().set(c.toCreateMap(uid)).await()
                importedCount++
            }
            snapshot.clues.forEach { cl ->
                uRef.collection("clues").document().set(cl.toCreateMap(uid)).await()
                importedCount++
            }
            snapshot.ledger.forEach { l ->
                uRef.collection("scoreLedger").document().set(l.toCreateMap(uid)).await()
                importedCount++
            }
            snapshot.debts.forEach { d ->
                uRef.collection("debts").document().set(d.toCreateMap(uid)).await()
                importedCount++
            }
            snapshot.reviews.forEach { r ->
                uRef.collection("reviews").document().set(r.toCreateMap(uid)).await()
                importedCount++
            }

            Result.success(importedCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    override fun observeProfile(): Flow<UserProfile?> = flow {
        val uid = requireUserId()
        val path = "users/$uid"
        emitAll(
            userDoc(uid).snapshots()
                .map { snap ->
                    if (snap.exists()) {
                        snap.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    } else null
                }
                .catch { error -> logAndRethrowFlowError(error, uid, OperationType.GET, path) }
        )
    }

    override fun observeHabits(): Flow<List<HabitRule>> = observeSubcollection("habits", HabitRule::class.java)
    override fun observeLedger(): Flow<List<ScoreLedgerEntry>> = observeSubcollection("scoreLedger", ScoreLedgerEntry::class.java, limit = 40)
    override fun observeSessions(): Flow<List<SocraticSession>> = observeSubcollection("sessions", SocraticSession::class.java, limit = 25)
    override fun observeCards(): Flow<List<CrystallizationCard>> = observeSubcollection("cards", CrystallizationCard::class.java, limit = 60)
    override fun observeClues(): Flow<List<MultimodalClue>> = observeSubcollection("clues", MultimodalClue::class.java, limit = 40)
    override fun observeDebts(): Flow<List<PhysicalDebt>> = observeSubcollection("debts", PhysicalDebt::class.java, limit = 30)
    override fun observeReviews(): Flow<List<DelayedReviewItem>> = observeSubcollection("reviews", DelayedReviewItem::class.java, limit = 30)

    private fun <T : Any> observeSubcollection(
        subcollection: String,
        clazz: Class<T>,
        limit: Long = 50L
    ): Flow<List<T>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/$subcollection"
        emitAll(
            userDoc(uid).collection(subcollection)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .limit(limit)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(clazz, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error -> logAndRethrowFlowError(error, uid, OperationType.LIST, path) }
        )
    }

    private fun logAndRethrowFlowError(
        error: Throwable,
        uid: String,
        operationType: OperationType,
        path: String
    ): Nothing {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, operationType, path)
        }
        throw error
    }

    override suspend fun updateMentorStyle(style: MentorStyle): Result<Unit> {
        var path = "users"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid)
            path = ref.path
            ref.update(
                mapOf(
                    "mentorStyle" to style.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateDampBackgroundMode(policy: BackgroundPolicy): Result<Unit> {
        var path = "users"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid)
            path = ref.path
            ref.update(
                mapOf(
                    "backgroundPolicy" to policy.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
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
    ): Result<Boolean> {
        var path = "users"
        return try {
            val uid = requireUserId()
            val uRef = userDoc(uid)
            path = uRef.path

            val settled = RuleScoreEngine.settleScore(
                currentScore = currentProfile.ruleScore,
                delta = delta,
                punishmentThreshold = currentProfile.punishmentThreshold,
                preferredDampBackground = currentProfile.resolvedBackgroundPolicy()
            )
            val isViolation = delta < 0
            val epiphanies = currentProfile.totalEpiphanies + addedEpiphanies.coerceAtLeast(0)
            val pet = RuleScoreEngine.updatePet(currentProfile, settled.newScore, isViolation, epiphanies)
            val streak = if (updateStreak) {
                RuleScoreEngine.updateStreakAndEmbers(
                    currentStreak = currentProfile.streakDays,
                    currentEmbers = currentProfile.emberCount,
                    succeededToday = succeededStreak
                )
            } else null

            val updates = mutableMapOf<String, Any>(
                "ruleScore" to settled.newScore,
                "themeState" to settled.themeState.name,
                "backgroundPolicy" to settled.backgroundPolicy.name,
                "danmakuLevel" to settled.danmakuLevel.name,
                "petHealth" to pet.petHealth,
                "petLevel" to pet.petLevel,
                "petLazyStreak" to pet.petLazyStreak,
                "petRecoveryStreak" to pet.petRecoveryStreak,
                "petRunaway" to pet.petRunaway,
                "petNote" to pet.petNote.take(300),
                "totalThinkMinutes" to (currentProfile.totalThinkMinutes + addedThinkMinutes.coerceAtLeast(0)),
                "totalEpiphanies" to epiphanies,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (streak != null) {
                updates["streakDays"] = streak.streakDays
                updates["emberCount"] = streak.emberCount
            }

            val ledgerEntry = ScoreLedgerEntry(
                userId = uid,
                delta = delta,
                scoreBefore = currentProfile.ruleScore,
                scoreAfter = settled.newScore,
                reason = reason,
                evidenceSummary = evidenceSummary,
                sourceModule = sourceModule.name,
                provisional = provisional
            )

            val batch = db.batch()
            batch.update(uRef, updates)
            val ledgerRef = uRef.collection("scoreLedger").document()
            batch.set(ledgerRef, ledgerEntry.toCreateMap(uid))

            if (successfulHabit != null) {
                batch.update(
                    uRef.collection("habits").document(successfulHabit.id),
                    "recentSuccesses", successfulHabit.recentSuccesses,
                    "updatedAt", FieldValue.serverTimestamp()
                )
            }

            if (isViolation && spawnPhysicalDebtOnViolation) {
                val debt = PhysicalDebt(
                    userId = uid,
                    exerciseType = ExerciseType.SQUATS.name,
                    baseAmount = 20,
                    completedAmount = 0,
                    interestPercent = 0,
                    status = DebtStatus.PENDING.name,
                    reason = reason.take(180),
                    dueEpochMs = System.currentTimeMillis() + 48L * 3_600_000L
                )
                batch.set(uRef.collection("debts").document(), debt.toCreateMap(uid))
            }

            batch.commit().await()
            Result.success(settled.shouldDestroyLocalSnap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    override suspend fun createHabit(habit: HabitRule): Result<String> {
        var path = "users/habits"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("habits").document()
            path = ref.path
            ref.set(habit.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateHabit(habitId: String, fields: Map<String, Any>): Result<Unit> {
        var path = "users/habits/$habitId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("habits").document(habitId)
            path = ref.path
            val payload = fields.toMutableMap()
            payload["updatedAt"] = FieldValue.serverTimestamp()
            ref.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun deleteHabit(habitId: String): Result<Unit> {
        var path = "users/habits/$habitId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("habits").document(habitId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    override suspend fun createSession(session: SocraticSession): Result<String> {
        var path = "users/sessions"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("sessions").document()
            path = ref.path
            ref.set(session.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit> {
        var path = "users/sessions/$sessionId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("sessions").document(sessionId)
            path = ref.path
            val payload = fields.toMutableMap()
            payload["updatedAt"] = FieldValue.serverTimestamp()
            ref.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun createCard(card: CrystallizationCard): Result<String> {
        var path = "users/cards"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("cards").document()
            path = ref.path
            ref.set(card.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateCard(cardId: String, fields: Map<String, Any>): Result<Unit> {
        var path = "users/cards/$cardId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("cards").document(cardId)
            path = ref.path
            val payload = fields.toMutableMap()
            payload["updatedAt"] = FieldValue.serverTimestamp()
            ref.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun createClue(clue: MultimodalClue): Result<String> {
        var path = "users/clues"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("clues").document()
            path = ref.path
            ref.set(clue.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun deleteClue(clueId: String): Result<Unit> {
        var path = "users/clues/$clueId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("clues").document(clueId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    override suspend fun createDebt(debt: PhysicalDebt): Result<String> {
        var path = "users/debts"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("debts").document()
            path = ref.path
            ref.set(debt.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateDebt(debtId: String, completedAmount: Int, status: DebtStatus): Result<Unit> {
        var path = "users/debts/$debtId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("debts").document(debtId)
            path = ref.path
            ref.update(
                mapOf(
                    "completedAmount" to completedAmount.coerceIn(0, 1000),
                    "status" to status.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun createDelayedReview(item: DelayedReviewItem): Result<String> {
        var path = "users/reviews"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("reviews").document()
            path = ref.path
            ref.set(item.toCreateMap(uid)).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateDelayedReview(
        reviewId: String,
        status: ReviewStatus,
        userResponse: String,
        aiFeedback: String
    ): Result<Unit> {
        var path = "users/reviews/$reviewId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("reviews").document(reviewId)
            path = ref.path
            ref.update(
                mapOf(
                    "status" to status.name,
                    "userResponse" to userResponse.take(1500),
                    "aiFeedback" to aiFeedback.take(1000),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }
}
