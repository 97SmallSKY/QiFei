package com.example.data

import android.content.Context
import com.example.R
import com.example.data.DiagnosticEvent.GUEST_IMPORTED
import com.example.domain.BackgroundPolicy
import com.example.domain.CrystallizationCard
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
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
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.auth
import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import java.util.Date
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await

// 仓库读到真实分数并分配账目编号后才能生成凭据。只随本次打卡传递账号存储和核验日期。
internal class HabitWriteJournal(
    private val storage: LocalPrivacySandbox,
    private val auditDate: String?
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<HabitWriteJournal>

    suspend fun save(receipt: LastHabitActionUndo) {
        storage.savePendingHabitWrite(receipt.copy(auditDate = auditDate), reversing = false)
    }
}

internal fun streakSelection(today: Int, days: List<String>, reversals: Set<String>): Pair<Int?, String> {
    val daily = dailyLedgerId(today)
    var next = daily
    for (id in days) {
        val day = id.streakDay()
        if ("undo_$id" !in reversals) return day to next
        if (day == today && next == daily) {
            val sequence = (id.substringAfter("_redo_", "0").toIntOrNull() ?: 0) + 1
            next = "${daily}_redo_" + sequence.toString().padStart(8, '0')
        }
    }
    return null to next
}

data class GuestImport(val count: Int, val habitIds: Map<String, String>)

internal data class HabitImport(val newHabits: List<HabitRule>, val references: Map<String, String>)

internal fun GuestDataSnapshot.planHabitImport(existing: List<HabitRule>): HabitImport {
    // 同名契约的目标可以不同。只有内容一致的契约才共用编号，复查题也要指向合并后的编号。
    fun HabitRule.definition() = copy(id = "", userId = "", createdAt = null, updatedAt = null)
    val byId = existing.associateBy { it.id }
    val byDefinition = existing.associateBy { it.definition() }.toMutableMap()
    var active = existing.count { it.resolvedStatus() == HabitStatus.ACTIVE }
    val additions = mutableListOf<HabitRule>()
    val references = habits.associate { habit ->
        val key = habit.definition()
        val target = byId[habit.id] ?: byDefinition[key] ?: run {
            val imported = when {
                habit.resolvedStatus() != HabitStatus.ACTIVE -> habit
                active >= 3 -> habit.copy(status = HabitStatus.BENCH_POOL.name)
                else -> habit.also { active++ }
            }
            additions.add(imported)
            imported
        }
        // 同编号的本机习惯可能改过目标。旧定义不能把另一项习惯的抽查和打卡指向新目标。
        // 导入时因名额不足转入候补的习惯，重试时仍按原定义去重。
        val saved = target.definition()
        if (saved == key || habit.resolvedStatus() == HabitStatus.ACTIVE && saved == key.copy(status = HabitStatus.BENCH_POOL.name)) {
            byDefinition[key] = target
        }
        habit.id to target.id
    }
    return HabitImport(additions, references)
}

class QiFeiRepository(
    private val db: FirebaseFirestore,
    internal val owner: String? = Firebase.auth.currentUser?.uid
) : QiFeiDataSource {

    constructor(context: Context, ownerId: String? = Firebase.auth.currentUser?.uid) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ), ownerId
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String {
        check(!owner.isNullOrBlank() && auth.currentUser?.uid == owner) { "登录账号已变更，请重新进入书院。" }
        return owner
    }

    private fun userDoc(uid: String) = db.collection("users").document(uid)

    private suspend fun <T> write(
        operation: OperationType,
        block: suspend (DocumentReference) -> T
    ): Result<T> = try {
        Result.success(block(userDoc(requireUserId())))
    } catch (e: CancellationException) {
        throw e
    } catch (e: FirebaseFirestoreException) {
        handleFirestoreError(e, operation)
        Result.failure(e)
    } catch (e: IllegalStateException) {
        Result.failure(e)
    } catch (e: IllegalArgumentException) {
        Result.failure(e)
    }

    override suspend fun ensureUserProfileInitialized(displayName: String?): Result<Unit> =
        write(OperationType.WRITE) { ref ->
            db.runTransaction { transaction ->
                if (!transaction.get(ref).exists()) {
                    val initial = UserProfile(displayName = displayName.orEmpty())
                    transaction.set(ref, initial.toCreateMap(ref.id))
                    starterHabits.forEach { habit ->
                        transaction.set(ref.collection("habits").document(), habit.toCreateMap(ref.id))
                    }
                }
            }.await()
        }

    suspend fun importGuestSnapshot(snapshot: GuestDataSnapshot, googleDisplayName: String?): Result<GuestImport> =
        write(OperationType.WRITE) { user ->
            val uid = user.id
            val guest = snapshot.profile?.normalized()
            var importedCount = db.runTransaction { transaction ->
                val current = transaction.get(user)
                if (!current.exists()) {
                    val name = googleDisplayName?.trim()?.ifBlank { null } ?: guest?.displayName ?: "书院学子"
                    transaction.set(user, (guest ?: UserProfile()).copy(displayName = name).toCreateMap(uid))
                    1
                } else {
                    if (guest != null) {
                        val minutes = current.getLong("totalThinkMinutes") ?: 0L
                        val insights = current.getLong("totalEpiphanies") ?: 0L
                        if (guest.totalThinkMinutes > minutes || guest.totalEpiphanies > insights) {
                            transaction.update(user, mapOf(
                                "totalThinkMinutes" to maxOf(minutes, guest.totalThinkMinutes.toLong()),
                                "totalEpiphanies" to maxOf(insights, guest.totalEpiphanies.toLong()),
                                "updatedAt" to FieldValue.serverTimestamp()
                            ))
                        }
                    }
                    0
                }
            }.await()

            // 沿用游客记录的编号及历史日期。中断重试时，事务只创建云端缺少的记录。
            val now = Timestamp.now()
            suspend fun createMissing(
                collection: String,
                id: String,
                fields: Map<String, Any>,
                createdAt: Timestamp?,
                updatedAt: Timestamp?
            ) {
                val ref = user.collection(collection).document(id)
                val payload = fields.toMutableMap()
                if (createdAt != null && createdAt <= now) payload["createdAt"] = createdAt
                if (updatedAt != null && updatedAt <= now) payload["updatedAt"] = updatedAt
                val created = db.runTransaction { transaction ->
                    val exists = transaction.get(ref).exists()
                    if (!exists) transaction.set(ref, payload)
                    !exists
                }.await()
                if (created) importedCount++
            }
            val existing = user.collection("habits").get(Source.SERVER).await().toObjects(HabitRule::class.java)
            val contracts = snapshot.planHabitImport(existing)
            contracts.newHabits.forEach { createMissing("habits", it.id, it.toCreateMap(uid), it.createdAt, it.updatedAt) }
            snapshot.clues.forEach { createMissing("clues", it.id, it.toCreateMap(uid), it.createdAt, it.updatedAt) }
            snapshot.sessions.forEach { createMissing("sessions", it.id, it.toCreateMap(uid), it.createdAt, it.updatedAt) }
            snapshot.cards.forEach { createMissing("cards", it.id, it.toCreateMap(uid), it.createdAt, it.updatedAt) }
            snapshot.ledger.forEach { createMissing("scoreLedger", it.id, it.toCreateMap(uid), it.createdAt, it.updatedAt) }
            snapshot.debts.forEach { createMissing("debts", it.id, it.toCreateMap(uid), it.createdAt, it.updatedAt) }
            snapshot.reviews.forEach {
                val review = it.copy(habitId = contracts.references[it.habitId] ?: it.habitId)
                createMissing("reviews", it.id, review.toCreateMap(uid), it.createdAt, it.updatedAt)
            }
            AppDiagnosticLogger.info(GUEST_IMPORTED, importedCount.toLong())
            GuestImport(importedCount, contracts.references)
        }

    // 全量导出必须读取服务器上的完整集合，不能把离线缓存或界面分页当作完整备份。
    internal suspend fun backupSnapshot(): GuestDataSnapshot {
        val user = userDoc(requireUserId())
        suspend fun <T : Any> read(collection: String, type: Class<T>) = user.collection(collection)
            .orderBy("updatedAt", Query.Direction.DESCENDING).get(Source.SERVER).await().toObjects(type)
        return GuestDataSnapshot(
            user.get(Source.SERVER).await().toObject(UserProfile::class.java)?.normalized(),
            read("habits", HabitRule::class.java), read("scoreLedger", ScoreLedgerEntry::class.java),
            read("sessions", SocraticSession::class.java), read("cards", CrystallizationCard::class.java),
            read("clues", MultimodalClue::class.java), read("debts", PhysicalDebt::class.java),
            read("reviews", DelayedReviewItem::class.java)
        )
    }

    internal suspend fun restoreSnapshot(before: GuestDataSnapshot, next: GuestDataSnapshot, profile: UserProfile) {
        val uid = requireUserId()
        val user = userDoc(uid)
        val batch = db.batch()
        batch.update(user, profile.toCreateMap(uid) - "createdAt")

        // 只写现有创建白名单。已有记录保留创建时间，账本不能删除或改写。
        fun <T> restore(collection: String, current: List<T>, target: List<T>, id: (T) -> String,
                        created: (T) -> Timestamp?, updated: (T) -> Timestamp?, fields: (T, String) -> Map<String, Any>) {
            val records = user.collection(collection)
            val existing = current.associateBy(id)
            val desired = target.associateBy(id)
            if (collection != "scoreLedger") {
                (existing.keys - desired.keys).forEach { batch.delete(records.document(it)) }
            }
            desired.forEach { (key, record) ->
                val previous = existing[key]
                val values = fields(record, uid).toMutableMap()
                updated(record)?.let { values["updatedAt"] = it }
                if (previous == null) {
                    created(record)?.let { values["createdAt"] = it }
                    batch.set(records.document(key), values)
                } else if (collection != "scoreLedger" && fields(previous, uid) - "updatedAt" - "createdAt" !=
                    values - "updatedAt" - "createdAt") {
                    batch.update(records.document(key), values - "createdAt")
                }
            }
        }
        restore("habits", before.habits, next.habits, HabitRule::id, HabitRule::createdAt, HabitRule::updatedAt, HabitRule::toCreateMap)
        restore("scoreLedger", before.ledger, next.ledger, ScoreLedgerEntry::id, ScoreLedgerEntry::createdAt,
            ScoreLedgerEntry::updatedAt, ScoreLedgerEntry::toCreateMap)
        restore("sessions", before.sessions, next.sessions, SocraticSession::id, SocraticSession::createdAt,
            SocraticSession::updatedAt, SocraticSession::toCreateMap)
        restore("cards", before.cards, next.cards, CrystallizationCard::id, CrystallizationCard::createdAt,
            CrystallizationCard::updatedAt, CrystallizationCard::toCreateMap)
        restore("clues", before.clues, next.clues, MultimodalClue::id, MultimodalClue::createdAt,
            MultimodalClue::updatedAt, MultimodalClue::toCreateMap)
        restore("debts", before.debts, next.debts, PhysicalDebt::id, PhysicalDebt::createdAt, PhysicalDebt::updatedAt, PhysicalDebt::toCreateMap)
        restore("reviews", before.reviews, next.reviews, DelayedReviewItem::id, DelayedReviewItem::createdAt,
            DelayedReviewItem::updatedAt, DelayedReviewItem::toCreateMap)
        batch.commit().await()
    }

    override fun observeProfile(): Flow<UserProfile?> = flow {
        val uid = requireUserId()
        emitAll(
            userDoc(uid).snapshots()
                .map { snap ->
                    if (snap.exists()) {
                        snap.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.normalized()
                    } else null
                }
                .catch { error -> logAndRethrowFlowError(error, uid, OperationType.GET) }
        )
    }

    override fun observeHabits(): Flow<List<HabitRule>> = observeSubcollection("habits", HabitRule::class.java)
    override fun observeLedger(limit: Int?): Flow<List<ScoreLedgerEntry>> = observeSubcollection("scoreLedger", ScoreLedgerEntry::class.java, limit = limit?.toLong())
    override fun observeSessions(): Flow<List<SocraticSession>> = observeSubcollection("sessions", SocraticSession::class.java)
    override fun observeCards(): Flow<List<CrystallizationCard>> = observeSubcollection("cards", CrystallizationCard::class.java)
    override fun observeClues(): Flow<List<MultimodalClue>> = observeSubcollection("clues", MultimodalClue::class.java)
    override fun observeDebts(): Flow<List<PhysicalDebt>> = observeSubcollection("debts", PhysicalDebt::class.java)
    override fun observeReviews(): Flow<List<DelayedReviewItem>> = observeSubcollection("reviews", DelayedReviewItem::class.java)

    private fun <T : Any> observeSubcollection(
        subcollection: String,
        clazz: Class<T>,
        limit: Long? = null
    ): Flow<List<T>> = flow {
        val uid = requireUserId()
        emitAll(
            userDoc(uid).collection(subcollection)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .let { if (limit == null) it else it.limit(limit) }
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(clazz, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error -> logAndRethrowFlowError(error, uid, OperationType.LIST) }
        )
    }

    private fun logAndRethrowFlowError(
        error: Throwable,
        uid: String,
        operationType: OperationType
    ): Nothing {
        if (auth.currentUser?.uid == uid) handleFirestoreError(error, operationType)
        throw error
    }

    override suspend fun updateMentorStyle(style: MentorStyle): Result<Unit> = write(OperationType.UPDATE) {
        it.update("mentorStyle", style.name, "updatedAt", FieldValue.serverTimestamp()).await()
    }

    override suspend fun updateDampBackgroundMode(policy: BackgroundPolicy): Result<Unit> = write(OperationType.UPDATE) {
        it.update("backgroundPolicy", policy.name, "updatedAt", FieldValue.serverTimestamp()).await()
    }

    // 提交回执丢失时只读原编号，不能把离线缓存中的缺失当成提交失败。
    internal suspend fun readLedgerEntry(id: String): Result<ScoreLedgerEntry?> = write(OperationType.GET) { user ->
        user.collection("scoreLedger").document(id).get(Source.SERVER).await().toObject(ScoreLedgerEntry::class.java)
    }

    override suspend fun readLedgerWindow(startMs: Long, endMs: Long) = write(OperationType.LIST) { user ->
        val snapshot = user.collection("scoreLedger")
            .whereGreaterThanOrEqualTo("createdAt", Timestamp(Date(startMs)))
            .whereLessThan("createdAt", Timestamp(Date(endMs)))
            .get(Source.SERVER).await()
        check(!snapshot.metadata.hasPendingWrites()) { "账本仍有未确认的记录。" }
        snapshot.toObjects(ScoreLedgerEntry::class.java)
    }

    // 账本只追加。已撤销的首笔不能占住当天连胜，再次打卡时使用新的日账编号。
    private suspend fun CollectionReference.streakWindow(today: Int): Pair<Int?, DocumentReference> {
        val ordered = orderBy(FieldPath.documentId(), Query.Direction.DESCENDING)
        val days = mutableListOf<String>()
        val reversals = mutableSetOf<String>()
        var selection: Pair<Int?, String>
        do {
            // 两个查询从同一条日账之后开始。每条日账最多有一条撤销记录。
            val cursor = days.lastOrNull()
            val page = coroutineScope {
                val undo = async {
                    val query = if (cursor == null) ordered.startAt("undo_day_99999999")
                        else ordered.startAfter("undo_$cursor")
                    query.endAt("undo_day_00000000").limit(24).get(Source.SERVER).await().documents
                }
                val query = if (cursor == null) ordered.startAt("day_99999999") else ordered.startAfter(cursor)
                val entries = query.endAt("day_00000000").limit(12).get(Source.SERVER).await().documents
                undo.await().mapTo(reversals) { it.id }
                entries
            }
            page.mapTo(days) { it.id }
            selection = streakSelection(today, days, reversals)
        } while (selection.first == null && page.size == 12)
        return selection.first to document(selection.second)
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
    ): Result<Boolean> = write(OperationType.WRITE) { user ->
        val uid = user.id
        val ledger = user.collection("scoreLedger")
        val fixedEntry = action?.fixedLedgerId?.let { ledger.document(it) }
        val today = fixedEntry?.id?.streakDay() ?: ledgerDay()
        val (previous, daily) = if (updateStreak || action is LastHabitActionUndo) ledger.streakWindow(today)
            else null to ledger.document(dailyLedgerId(today))
        val journal = coroutineContext[HabitWriteJournal]
        val debtRef = if (delta < 0 && spawnPhysicalDebtOnViolation) user.collection("debts").document() else null
        db.runTransaction { transaction ->
            if (fixedEntry != null && transaction.get(fixedEntry).exists()) {
                if (action is HabitCheckIn) action.alreadyRecorded = true
                return@runTransaction false
            }
            // 两台设备在同日首次记分时，第二笔事务重读当天账目，只增加分数。
            val countedToday = updateStreak && (previous == today || transaction.get(daily).exists() ||
                (fixedEntry == null && transaction.get(ledger.document(sleepLedgerId(today))).exists()))
            val daysSinceLast = if (provisional || countedToday || (fixedEntry != null && !updateStreak)) 0
                else previous?.let { today - it } ?: 1
            val base = checkNotNull(transaction.get(user).toObject(UserProfile::class.java)) { "书院档案尚未加载。" }
            val now = FieldValue.serverTimestamp()
            val entryRef = fixedEntry ?: when {
                action is LastHabitActionUndo -> ledger.document(action.reversalId)
                updateStreak && daysSinceLast > 0 -> daily
                else -> ledger.document()
            }
            when (action) {
                is HabitCheckIn -> {
                    val ref = user.collection("habits").document(action.habitId)
                    val field = if (delta < 0) "recentFailures" else "recentSuccesses"
                    val habit = checkNotNull(transaction.get(ref).toObject(HabitRule::class.java)) { "习惯已删除，未记账。" }
                    action.record(habit, base, delta, entryRef.id, debtRef?.id)
                    // Firestore 在后台同步执行事务回调。重试时用本次读取的档案和编号覆盖旧凭据。
                    if (journal != null) runBlocking { journal.save(action.receipt) }
                    val count = if (delta < 0) habit.recentFailures else habit.recentSuccesses
                    transaction.update(ref, field, (count + 1).coerceAtMost(1000), "updatedAt", now)
                }
                is LastHabitActionUndo -> {
                    check(!transaction.get(entryRef).exists()) { "已撤销这次记录。" }
                    val ref = user.collection("habits").document(action.habitId)
                    val habit = checkNotNull(transaction.get(ref).toObject(HabitRule::class.java)) { "习惯已删除，无法撤销。" }
                    val updated = action.reverseCount(habit)
                    action.spawnedDebtId?.let { id ->
                        val debt = user.collection("debts").document(id)
                        if (transaction.get(debt).getString("status") == DebtStatus.PENDING.name) {
                            transaction.update(debt, "status", DebtStatus.REDEEMED.name, "updatedAt", now)
                        }
                    }
                    transaction.update(ref, "recentFailures", updated.recentFailures,
                        "recentSuccesses", updated.recentSuccesses, "updatedAt", now)
                }
                is SessionCompletion -> {
                    val submitted = action.session
                    val ref = user.collection("sessions").document(submitted.id)
                    val session = transaction.get(ref)
                    check(session.getString("state") == SocraticState.FEYNMAN_POLISH.name) { "本题已结算或尚未进入复述。" }
                    val source = submitted.reforgeId?.let { transaction.get(user.collection("cards").document(it)) }
                    transaction.update(ref, mapOf(
                        "state" to SocraticState.COMPLETED.name,
                        "feynmanDraft" to submitted.feynmanDraft.take(4000),
                        "feynmanProbe" to submitted.feynmanProbe.take(1500),
                        "durationMinutes" to submitted.durationMinutes.coerceIn(session.getLong("durationMinutes")?.toInt() ?: 0, 600),
                        "updatedAt" to now
                    ))
                    transaction.set(user.collection("cards").document(), action.card.toCreateMap(uid))
                    if (source != null && source.exists()) {
                        transaction.update(source.reference, mapOf(
                            "unripeFruit" to false, "nextReforgeEpochMs" to 0L,
                            "reforgedCount" to ((source.getLong("reforgedCount") ?: 0L) + 1).coerceAtMost(50L),
                            "updatedAt" to now
                        ))
                    }
                }
                is DebtRedemption -> {
                    val ref = user.collection("debts").document(action.debtId)
                    check(transaction.get(ref).getString("status") == DebtStatus.PENDING.name) { "体能债已还清。" }
                    transaction.update(ref, mapOf(
                        "completedAmount" to action.completedAmount, "status" to DebtStatus.REDEEMED.name, "updatedAt" to now
                    ))
                }
                is NewReview -> {
                    val ref = user.collection("reviews").document()
                    transaction.set(ref, action.item.toCreateMap(uid))
                    action.savedId = ref.id
                }
                is GradedReview -> {
                    val ref = user.collection("reviews").document(action.reviewId)
                    val previous = transaction.get(ref).getString("status")
                    check(previous == ReviewStatus.READY.name || previous == ReviewStatus.WAITING.name) { "复查已结算。" }
                    transaction.update(ref, mapOf(
                        "status" to action.status.name,
                        "userResponse" to action.userResponse.take(1500),
                        "aiFeedback" to action.aiFeedback.take(1000),
                        "updatedAt" to now
                    ))
                }
                is OverdueDebtPenalty, null -> Unit
            }
            val (settled, destroySnap) = if (action is LastHabitActionUndo) action.reverseProfile(base, previous)
            else base.settle(
                delta, addedThinkMinutes, addedEpiphanies, updateStreak, succeededStreak, daysSinceLast
            )
            transaction.update(user, settled.toCreateMap(uid) - "createdAt" - "userId")
            val entry = ScoreLedgerEntry(
                delta = delta, scoreBefore = base.ruleScore, scoreAfter = settled.ruleScore,
                reason = reason, evidenceSummary = evidenceSummary, sourceModule = sourceModule.name,
                provisional = provisional
            )
            transaction.set(entryRef, entry.toCreateMap(uid))

            if (debtRef != null) {
                transaction.set(debtRef, action.violationDebt(reason).toCreateMap(uid))
            }
            destroySnap
        }.await()
    }

    override suspend fun createHabit(habit: HabitRule): Result<String> =
        write(OperationType.CREATE) { user ->
            val ref = user.collection("habits").document()
            ref.set(habit.toCreateMap(user.id)).await()
            ref.id
        }

    override suspend fun updateHabit(habitId: String, fields: Map<String, Any>): Result<Unit> =
        write(OperationType.UPDATE) { user ->
            val ref = user.collection("habits").document(habitId)
            ref.update(fields + ("updatedAt" to FieldValue.serverTimestamp())).await()
        }

    override suspend fun deleteHabit(habitId: String): Result<Unit> =
        write(OperationType.DELETE) { user ->
            user.collection("habits").document(habitId).delete().await()
        }

    override suspend fun createSession(session: SocraticSession): Result<String> =
        write(OperationType.CREATE) { user ->
            val ref = user.collection("sessions").document()
            ref.set(session.toCreateMap(user.id)).await()
            ref.id
        }

    override suspend fun updateSession(sessionId: String, fields: Map<String, Any>): Result<Unit> =
        write(OperationType.UPDATE) { user ->
            val ref = user.collection("sessions").document(sessionId)
            val payload = fields + ("updatedAt" to FieldValue.serverTimestamp())
            if ("state" in fields || "durationMinutes" in fields) {
                val abandoning = fields["state"] == SocraticState.COMPLETED.name
                val ledger = user.collection("scoreLedger")
                val today = ledgerDay()
                val (previous, daily) = if (abandoning) ledger.streakWindow(today) else null to ledger.document()
                db.runTransaction { transaction ->
                    val stored = checkNotNull(transaction.get(ref).toObject(SocraticSession::class.java)) { "未找到闭关记录。" }
                    stored.checkUpdate(fields)
                    val minutes = (fields["durationMinutes"] as? Number)?.toInt()
                        ?.coerceIn(if (stored.durationMinutes > 1) stored.durationMinutes else 0, 600)
                    if (abandoning) {
                        val profile = checkNotNull(transaction.get(user).toObject(UserProfile::class.java)) { "书院档案尚未加载。" }
                        val daysSinceLast = if (transaction.get(daily).exists()) 0 else previous?.let { today - it } ?: 1
                        val (settled, entry) = profile.settleAbandonment(stored, minutes ?: stored.durationMinutes, daysSinceLast)
                        transaction.update(user, settled.toCreateMap(user.id) - "createdAt" - "userId")
                        transaction.set(if (daysSinceLast > 0) daily else ledger.document(), entry.toCreateMap(user.id))
                    }
                    transaction.update(ref, if (minutes == null) payload else payload + ("durationMinutes" to minutes))
                }.await()
            } else {
                ref.update(payload).await()
            }
        }

    override suspend fun createCard(card: CrystallizationCard): Result<String> =
        write(OperationType.CREATE) { user ->
            val ref = user.collection("cards").document()
            ref.set(card.toCreateMap(user.id)).await()
            ref.id
        }

    override suspend fun createClue(clue: MultimodalClue): Result<String> =
        write(OperationType.CREATE) { user ->
            val ref = user.collection("clues").document()
            ref.set(clue.toCreateMap(user.id)).await()
            ref.id
        }

    override suspend fun deleteClue(clueId: String): Result<Unit> =
        write(OperationType.DELETE) { user ->
            user.collection("clues").document(clueId).delete().await()
        }

    override suspend fun createDebt(debt: PhysicalDebt): Result<String> =
        write(OperationType.CREATE) { user ->
            val ref = user.collection("debts").document()
            ref.set(debt.toCreateMap(user.id)).await()
            ref.id
        }

    override suspend fun updateDebt(debtId: String, completedAmount: Int, status: DebtStatus): Result<Unit> =
        write(OperationType.UPDATE) { user ->
            user.collection("debts").document(debtId).update(mapOf(
                "completedAmount" to completedAmount.coerceIn(0, 1000),
                "status" to status.name,
                "updatedAt" to FieldValue.serverTimestamp()
            )).await()
        }
}
