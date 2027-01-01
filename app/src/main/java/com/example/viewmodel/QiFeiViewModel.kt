package com.example.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.ai.AiApiException
import com.example.ai.AiInsightHistoryEntry
import com.example.ai.AiInsightTurn
import com.example.ai.AiInsightUiState
import com.example.ai.AiProfileConfig
import com.example.ai.AiProviderStore
import com.example.ai.AiProviderType
import com.example.ai.AiSuggestionActionType
import com.example.ai.AiSuggestionCard
import com.example.ai.AiTask
import com.example.ai.DEFAULT_INSIGHT_PROMPT
import com.example.ai.InsightPlaceholder
import com.example.ai.InsightSection
import com.example.ai.InsightTimeRange
import com.example.ai.buildInsightSections
import com.example.ai.expandMessage
import com.example.ai.proposedHabit
import com.example.ai.PendingWebReply
import com.example.ai.WebAiResponseParser
import com.example.ai.WebReplyJournal
import com.example.data.CHECK_IN_MARKER
import com.example.data.DampAmbientAudioPlayer
import com.example.data.DebtRedemption
import com.example.data.DailySleepInsight
import com.example.data.EarlySleepAuditReport
import com.example.data.EarlySleepBacktrackVerifier
import com.example.data.GradedReview
import com.example.data.GuestDataSnapshot
import com.example.data.HabitCheckIn
import com.example.data.HabitWriteJournal
import com.example.data.IngestedClueResult
import com.example.data.LastHabitActionUndo
import com.example.data.DataBackupSyncManager
import com.example.data.JournalAndGoalStore
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.data.LongTermGoal
import com.example.data.MemoMood
import com.example.data.QuickMemo
import com.example.data.NewReview
import com.example.data.OverdueDebtPenalty
import com.example.data.QiFeiDataSource
import com.example.data.QiFeiRepository
import com.example.data.ReceiptAuditResult
import com.example.data.SessionCompletion
import com.example.data.SocraticAiService
import com.example.data.WebPageExtractor
import com.example.data.decodeScaledBitmapFromUri
import com.example.data.ledgerDay
import com.example.data.sleepLedgerId
import com.example.data.streakDay
import com.example.data.withHabitCheckIns
import com.example.domain.BackgroundPolicy
import com.example.domain.CARD_LINK
import com.example.domain.CalibrationAction
import com.example.domain.CalibrationDiagnosis
import com.example.domain.CrystallizationCard
import com.example.domain.DebtStatus
import com.example.domain.DelayedReviewItem
import com.example.domain.DifficultyTrack
import com.example.domain.EffortGateResult
import com.example.domain.ExerciseType
import com.example.domain.GoalCalibrationEngine
import com.example.domain.HabitCompletionMode
import com.example.domain.completionMode
import com.example.domain.cloudFocusSeconds
import com.example.domain.HabitCadence
import com.example.domain.HabitModuleType
import com.example.domain.HabitPeriodType
import com.example.domain.HabitRule
import com.example.domain.HabitStatus
import com.example.domain.LedgerSourceModule
import com.example.domain.MentorStyle
import com.example.domain.MultimodalClue
import com.example.domain.MultimodalSourceType
import com.example.domain.PhysicalDebt
import com.example.domain.ReviewStatus
import com.example.domain.ScoreLedgerEntry
import com.example.domain.SocraticSession
import com.example.domain.SocraticState
import com.example.domain.SocraticStateEngine
import com.example.domain.ThemeState
import com.example.domain.UserProfile
import com.example.domain.reforgeId
import com.example.domain.missedPeriods
import com.example.domain.sleepLimitMinutes
import com.google.firebase.Timestamp
import com.google.firebase.ai.type.FirebaseAIException
import com.example.notify.HabitReminderConfig
import com.example.notify.ReminderScheduler
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.IOException
import java.security.GeneralSecurityException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Success<T>(val data: T) : DataState<T>
    data class Error(val message: String) : DataState<Nothing>
}

data class TransientUiFeedback(
    val aiBusy: Boolean = false,
    val busyMessage: String = "",
    val bannerUndo: LastHabitActionUndo? = null,
    val bannerMessage: String? = null,
    val errorMessage: String? = null,
    val circuitBreakerDialog: String? = null,
    val calibrationDialog: Pair<HabitRule, CalibrationDiagnosis>? = null,
    val lastSleepAudit: EarlySleepAuditReport? = null,
    val lastReceiptAudit: ReceiptAuditResult? = null,
    val snapVersion: Int = 0
)

class QiFeiViewModel(
    private val appContext: Context,
    private val displayName: String?,
    private val repository: QiFeiDataSource = QiFeiRepository(appContext),
    val aiStore: AiProviderStore = AiProviderStore(appContext, (repository as? QiFeiRepository)?.owner ?: "guest_local"),
    internal val aiService: SocraticAiService = SocraticAiService(aiStore),
    val privacySandbox: LocalPrivacySandbox = LocalPrivacySandbox(appContext, (repository as? QiFeiRepository)?.owner)
) : ViewModel() {

    val journal = JournalAndGoalStore(appContext, (repository as? QiFeiRepository)?.owner)
    internal val backup by lazy { DataBackupSyncManager(appContext, repository, journal, privacySandbox) }
    private val audioPlayer = DampAmbientAudioPlayer()
    private val snapIo = Dispatchers.IO.limitedParallelism(1)
    private val habitCheckInMutex = Mutex()
    private val sleepReportMutex = Mutex()
    private val habitStatusMutex = Mutex()
    private val pendingWrites = mutableSetOf<String>()

    private val _feedback = MutableStateFlow(TransientUiFeedback())
    val feedback: StateFlow<TransientUiFeedback> = _feedback.asStateFlow()

    val dripSoundMuted: StateFlow<Boolean> = privacySandbox.observeDripMuted()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), false)

    val profileState: StateFlow<DataState<UserProfile?>> =
        repository.observeProfile().asUiState("加载书院档案失败")

    val habitsState: StateFlow<DataState<List<HabitRule>>> =
        repository.observeHabits().asUiState("加载习惯失败")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val history = habitsState.map { state ->
        (state as? DataState.Success)?.data.orEmpty().map { it.id }.sorted()
    }.distinctUntilChanged().flatMapLatest { ids -> privacySandbox.observeHabitCheckInHistory(ids) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val sleepInsights: StateFlow<Map<String, DailySleepInsight>> = privacySandbox.observeSleepInsights()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyMap())
    val sleepNotes: StateFlow<Map<String, String>> = privacySandbox.observeSleepNotes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyMap())
    val aiInsightPrompt: StateFlow<String?> = privacySandbox.aiInsightPrompt.map { it ?: DEFAULT_INSIGHT_PROMPT }
        .stateIn(viewModelScope, SharingStarted.Lazily, null)
    val aiInsightHistory = privacySandbox.aiInsightHistory.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    private val _aiInsightState = MutableStateFlow(AiInsightUiState())
    val aiInsightState = _aiInsightState.asStateFlow()
    private var promptSave: Job? = null
    val habitActions = privacySandbox.habitActions.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val pendingHistory = MutableStateFlow<Map<String, List<Long>>>(emptyMap())
    val pendingHabitOps = pendingHistory.asStateFlow()

    val fullLedger = repository.observeLedger(limit = null).asUiState("加载自律分记录失败")

    val ledgerState: StateFlow<DataState<List<ScoreLedgerEntry>>> =
        repository.observeLedger().asUiState("加载规则分账本失败")

    val sessionsState: StateFlow<DataState<List<SocraticSession>>> =
        repository.observeSessions().asUiState("加载闭关记录失败")
    val lastActiveSessionId = privacySandbox.lastActiveSessionId().asUiState("读取上次练习失败")
    private val waitingSession = MutableStateFlow<String?>(null)
    val pendingWebSessionId = waitingSession.asStateFlow()

    val cardsState: StateFlow<DataState<List<CrystallizationCard>>> =
        repository.observeCards().asUiState("加载认知结晶卡失败")

    val cluesState: StateFlow<DataState<List<MultimodalClue>>> =
        repository.observeClues().asUiState("加载学习素材失败")

    val debtsState: StateFlow<DataState<List<PhysicalDebt>>> =
        repository.observeDebts().asUiState("加载运动补打卡失败")

    val reviewsState: StateFlow<DataState<List<DelayedReviewItem>>> =
        repository.observeReviews().asUiState("加载延迟复查队列失败")

    init {
        viewModelScope.launch {
            try {
                aiStore.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                postError(e.message.orEmpty())
            }
        }
        viewModelScope.launch {
            if (repository is QiFeiRepository && repository.owner != null) {
                // 旧版本的定格照没有账号标记，不能让登录后的账号看到游客照片。
                if (!withContext(snapIo) { LocalPrivacySandbox(appContext).destroyLocalSnap() }) {
                    postError("未能清理本机旧抓拍，请检查设备存储。")
                }
                val localGuest = LocalGuestQiFeiRepository(appContext)
                val snapshot = localGuest.prepareGuestImport(repository.owner).onFailure {
                    postError(if (it is IllegalStateException) it.message.orEmpty() else "未能准备游客记录，已保留本地文件。")
                }.getOrNull()
                if (snapshot != null) {
                    repository.importGuestSnapshot(snapshot, displayName)
                        .onSuccess { (count, habitIds) ->
                            try {
                                privacySandbox.importGuestCheckIns(habitIds)
                            } catch (_: IOException) {
                                postError("未能同步打卡日期，已保留游客记录，下次登录时重试。")
                                return@onSuccess
                            }
                            if (!localGuest.clearLocalGuestFile()) {
                                postError("云端已同步，本机游客文件未能删除。")
                            } else if (count > 0) {
                                postBanner("已将 $count 条游客记录同步到云端。")
                            }
                        }
                        .onFailure {
                            postError("游客记录同步未完成，本机记录已保留，下次登录时重试。")
                        }
                }
            }
            val res = repository.ensureUserProfileInitialized(displayName)
            if (res.isSuccess) {
                habitCheckInMutex.withLock { reconcilePendingHabit() }
            }
            res.onFailure { e ->
                postError(e.localizedMessage ?: "初始化书院档案失败")
            }
        }
        viewModelScope.launch {
            profileState.collect { state ->
                if (state is DataState.Error) postError("档案加载失败，请检查网络或前往「笔记 → 设置」重新登录。")
                val profile = (state as? DataState.Success)?.data ?: return@collect
                val isDamp = profile.resolvedThemeState() == ThemeState.DAMP_DARK
                if (!isDamp) clearLocalSnap()
            }
        }
    }

    fun startAmbientAudio() = audioPlayer.start(viewModelScope)
    fun stopAmbientAudio() = audioPlayer.stop()

    override fun onCleared() {
        audioPlayer.stop()
        super.onCleared()
    }

    private fun <T> Flow<T>.asUiState(fallbackMsg: String): StateFlow<DataState<T>> =
        this.map<T, DataState<T>> { DataState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                emit(DataState.Error(rootError.message ?: fallbackMsg))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = DataState.Loading
            )

    private fun currentProfileOrNull(): UserProfile? =
        (profileState.value as? DataState.Success)?.data

    fun clearMessages() {
        _feedback.update { it.copy(bannerMessage = null, errorMessage = null, bannerUndo = null) }
    }

    fun dismissCircuitBreaker() {
        _feedback.update { it.copy(circuitBreakerDialog = null) }
    }

    fun dismissCalibrationDialog() {
        _feedback.update { it.copy(calibrationDialog = null) }
    }

    private fun postBanner(msg: String, undo: LastHabitActionUndo? = null) {
        _feedback.update { it.copy(bannerMessage = msg, errorMessage = null, bannerUndo = undo) }
    }

    private fun postError(msg: String) {
        _feedback.update { it.copy(errorMessage = msg, bannerMessage = null, bannerUndo = null) }
    }

    // 同一按钮连续点击只提交一次。主线程启动后再检查，覆盖排队等待执行的点击。
    private fun submitOnce(key: String, action: suspend () -> Unit) {
        viewModelScope.launch {
            if (!pendingWrites.add(key)) return@launch
            try {
                withTimeout(15_000L) { action() }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                postError("未收到保存确认，请联网核对记录后再试。")
            } finally {
                pendingWrites.remove(key)
            }
        }
    }

    // 只在打开复盘页时订阅全部记录。预览和发送使用同一份展开数据。
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal fun insightSections(range: InsightTimeRange): Flow<Map<InsightPlaceholder, InsightSection>> {
        val records = combine(repository.observeProfile(), repository.observeHabits(), repository.observeLedger(null),
            repository.observeSessions(), repository.observeCards()) { profile, habits, ledger, sessions, cards ->
            GuestDataSnapshot(profile, habits, ledger, sessions, cards)
        }.combine(repository.observeDebts()) { data, debts -> data.copy(debts = debts) }
            .combine(repository.observeReviews()) { data, reviews -> data.copy(reviews = reviews) }
        return records.flatMapLatest { data ->
            val focus = privacySandbox.sessionFocusSeconds(data.sessions.map { it.id })
            combine(privacySandbox.observeHabitCheckInHistory(data.habits.map { it.id }),
                privacySandbox.observeSleepInsights(), privacySandbox.observeSleepNotes(), journal.records
            ) { checkIns, reports, notes, entries ->
                buildInsightSections(range, data, checkIns, reports, notes, entries, focus)
            }
        }.onStart { journal.load() }.flowOn(Dispatchers.IO)
    }

    fun saveAiInsightPrompt(text: String): Job {
        // 读取加密配置需要切换线程，快速输入时只让最新一次编辑继续保存。
        promptSave?.cancel()
        return viewModelScope.launch {
            try {
                aiStore.checkWebReply(JSONObject().put("prompt", text))
                privacySandbox.saveAiInsightPrompt(text.takeUnless { it == DEFAULT_INSIGHT_PROMPT })
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                _aiInsightState.update { it.copy(error = "提示词中含有已保存的密钥，请移除后再试。") }
            } catch (_: IllegalStateException) {
                _aiInsightState.update { it.copy(error = "无法读取 AI 配置，提示词未保存。") }
            } catch (_: IOException) {
                _aiInsightState.update { it.copy(error = "提示词未能保存，请检查本机存储。") }
            }
        }.also { promptSave = it }
    }

    fun resetAiInsightPrompt() = saveAiInsightPrompt(DEFAULT_INSIGHT_PROMPT)

    private fun runInsightOperation(label: String? = null, action: suspend () -> Unit) = viewModelScope.launch {
        if (aiInsightState.value.loading) return@launch
        _aiInsightState.update { it.copy(loading = true, pendingLabel = label, error = null, notice = null) }
        val error = try {
            action()
            null
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            "请求超时，请稍后重试。"
        } catch (e: CancellationException) {
            throw e
        } catch (_: FirebaseAIException) {
            "内置引擎暂时不可用，请切换引擎或稍后重试。"
        } catch (_: FirebaseFirestoreException) {
            "云端数据读写失败，请检查网络和账号。"
        } catch (failure: AiApiException) {
            failure.message
        } catch (_: IOException) {
            "记录读写失败，请检查网络和本机存储。"
        } catch (failure: IllegalArgumentException) {
            failure.message
        } catch (_: IllegalStateException) {
            "操作未完成，请核对引擎设置和记录。"
        } finally {
            _aiInsightState.update { it.copy(loading = false, pendingLabel = null) }
        }
        if (error != null) _aiInsightState.update { it.copy(error = error) }
    }

    internal fun sendAiInsightMessage(
        displayLabel: String, rawPromptTemplate: String, range: InsightTimeRange = InsightTimeRange.LAST_30_DAYS,
        task: AiTask = AiTask.INSIGHT_ANALYSIS, profileIdOverride: String? = null,
        sections: Map<InsightPlaceholder, InsightSection>? = null
    ) = runInsightOperation(task.title) {
        require(rawPromptTemplate.isNotBlank()) { "请输入复盘问题或点击建议。" }
        aiStore.load()
        val profile = profileIdOverride?.let { id ->
            requireNotNull(aiStore.profiles.value.find { it.id == id }) { "请选择可用的 AI 引擎。" }
        }
        val state = aiInsightState.value
        val prompt = state.expandMessage(rawPromptTemplate, range, sections ?: insightSections(range).first())
        aiStore.checkWebReply(JSONObject().put("prompt", prompt.text).put("label", displayLabel))
        val result = aiService.runPersonalInsight(prompt.text, task, profile)
        aiStore.checkWebReply(result.json())
        val previous = state.entry ?: AiInsightHistoryEntry(UUID.randomUUID().toString(),
            System.currentTimeMillis(), range, emptyList())
        // 模型经常每轮从 1 开始编号，避免下一轮的不同建议被错误标上“已应用”。
        val usedIds = previous.turns.flatMap { it.reply.suggestions }.mapTo(mutableSetOf()) { it.id }
        val reply = result.copy(suggestions = result.suggestions.map { card ->
            if (card.id in usedIds) card.copy(id = UUID.randomUUID().toString()) else card
        })
        val turn = AiInsightTurn(displayLabel.take(80), reply, range)
        val entry = previous.copy(range = range, turns = previous.turns + turn)
        privacySandbox.saveAiInsightEntry(entry)
        _aiInsightState.update { it.copy(entry = entry, notice = prompt.compressionNote.ifEmpty { null }) }
    }

    fun loadAiInsightHistory(entry: AiInsightHistoryEntry?) {
        if (!aiInsightState.value.loading) _aiInsightState.value = AiInsightUiState(entry)
    }

    fun deleteAiInsightHistory(id: String) = runInsightOperation {
        privacySandbox.deleteAiInsightHistory(id)
        _aiInsightState.update { it.copy(entry = it.entry?.takeUnless { entry -> entry.id == id }) }
    }

    fun saveAiInsightReport(turn: AiInsightTurn) = runInsightOperation {
        val now = System.currentTimeMillis()
        journal.saveMemo(QuickMemo(UUID.randomUUID().toString(), turn.reply.report(), MemoMood.INSIGHT,
            createdAtMs = now, updatedAtMs = now, title = turn.displayLabel))
        _aiInsightState.update { it.copy(notice = "报告已存为便签") }
    }

    fun applyAiSuggestion(card: AiSuggestionCard) = runInsightOperation {
        val state = aiInsightState.value
        val entry = state.entry ?: return@runInsightOperation
        if (card !in state.suggestions || card.id in entry.appliedSuggestionIds) return@runInsightOperation
        val payload = card.actionPayload ?: return@runInsightOperation
        val now = System.currentTimeMillis()
        var message = "已应用「${card.title}」"
        when (card.actionType) {
            AiSuggestionActionType.ADD_GOAL -> journal.saveGoal(LongTermGoal(UUID.randomUUID().toString(),
                payload.goalTitle, payload.goalDescription, createdAtMs = now, updatedAtMs = now))
            AiSuggestionActionType.ADD_MEMO -> journal.saveMemo(QuickMemo(UUID.randomUUID().toString(),
                payload.checklist.joinToString("\n") { "- [ ] $it" }, MemoMood.IMPORTANT,
                createdAtMs = now, updatedAtMs = now, title = payload.memoTitle))
            AiSuggestionActionType.ADD_HABIT, AiSuggestionActionType.ADJUST_HABIT -> habitStatusMutex.withLock {
                val habits = repository.observeHabits().first()
                val rule = card.proposedHabit(habits)
                if (card.actionType == AiSuggestionActionType.ADD_HABIT) {
                    val id = repository.createHabit(rule).getOrThrow()
                    if (rule.resolvedStatus() == HabitStatus.ACTIVE) {
                        startHabitPeriod(rule.copy(id = id, createdAt = Timestamp.now()))
                    } else message = "活跃习惯已满，「${rule.title}」已加入备选列表"
                } else {
                    val original = habits.single { it.id == rule.id }
                    val fields = buildMap<String, Any> {
                        if (rule.rewardPoints != original.rewardPoints) put("rewardPoints", rule.rewardPoints)
                        if (rule.penaltyPoints != original.penaltyPoints) put("penaltyPoints", rule.penaltyPoints)
                        if (rule.sleepCutoffHour != original.sleepCutoffHour) put("sleepCutoffHour", rule.sleepCutoffHour)
                        if (rule.sleepCutoffMinute != original.sleepCutoffMinute) put("sleepCutoffMinute", rule.sleepCutoffMinute)
                        if (rule.targetValue != original.targetValue) put("targetValue", rule.targetValue)
                        if (rule.unit != original.unit) put("unit", rule.unit)
                    }
                    require(fields.isNotEmpty()) { "原习惯已经符合建议，无需调整。" }
                    repository.updateHabit(rule.id, fields).getOrThrow()
                    if (rule.resolvedStatus() == HabitStatus.ACTIVE &&
                        HabitCadence.fromHabit(rule) != HabitCadence.fromHabit(original)) startHabitPeriod(rule)
                }
            }
            AiSuggestionActionType.ADVICE_ONLY -> return@runInsightOperation
        }
        val saved = entry.copy(appliedSuggestionIds = entry.appliedSuggestionIds + card.id)
        _aiInsightState.update { it.copy(entry = saved, notice = message) }
        privacySandbox.saveAiInsightEntry(saved)
    }

    private fun launchAi(
        message: String, sessionId: String? = null, target: SocraticState? = null,
        restored: PendingWebReply? = null, action: suspend () -> Unit
    ) {
        viewModelScope.launch {
            if (feedback.value.aiBusy) return@launch
            if (sessionId != null && restored == null && waitingSession.value != null) {
                return@launch postError("请先继续或取消上次网页请求。")
            }
            _feedback.update { it.copy(aiBusy = true, busyMessage = message) }
            var clearWebReply = false
            try {
                if (sessionId != null) aiStore.load()
                val web = restored != null || aiStore.active.value.type == AiProviderType.WEB_BRIDGE
                when {
                    !web -> withTimeout(95_000L) { action() }
                    sessionId == null -> action()
                    else -> withContext(WebReplyJournal(onDismiss = { clearWebReply = true }) { request ->
                        val pending = restored ?: PendingWebReply(sessionId, request.task, target, request.prompt,
                            request.profile.id, System.currentTimeMillis())
                        if (restored == null) {
                            aiStore.checkWebReply(JSONObject().put("prompt", request.prompt))
                            privacySandbox.savePendingWebReply(pending)
                        }
                        waitingSession.value = sessionId
                        pending.savedAtMs
                    }) {
                        action()
                        clearWebReply = true
                    }
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                postError("请求超时，请联网核对当前进度后再试。")
            } catch (e: CancellationException) {
                throw e
            } catch (_: FirebaseAIException) {
                postError("云端模型暂时不可用，请稍后重试。")
            } catch (_: FirebaseFirestoreException) {
                postError("云端未能保存练习，请检查网络后重试。")
            } catch (_: SecurityException) {
                postError("无法读取所选图片，请重新授权并选择图片。")
            } catch (e: IOException) {
                postError(e.localizedMessage ?: "读写失败，请检查网络或设备存储。")
            } catch (e: IllegalArgumentException) {
                postError(e.localizedMessage ?: "内容不符合要求，请检查后重试。")
            } catch (e: IllegalStateException) {
                postError(e.localizedMessage ?: "请求未完成，请稍后重试。")
            } finally {
                // 解析成功后仍需等存储确认。写入失败或页面退出时保留原请求。
                if (clearWebReply && currentCoroutineContext().isActive) {
                    privacySandbox.savePendingWebReply(null)
                    waitingSession.value = null
                }
                _feedback.update { it.copy(aiBusy = false, busyMessage = "") }
            }
        }
    }

    // 网页任务没有人工等待时限。回填之后的写入仍须在有限时间内获得确认。
    private suspend fun <T> saveAiResult(write: suspend () -> T): T =
        if (aiStore.active.value.type == AiProviderType.WEB_BRIDGE) withTimeout(15_000L) { write() } else write()

    fun toggleDripSoundMuted() {
        viewModelScope.launch {
            privacySandbox.setDripMuted(!dripSoundMuted.value)
        }
    }

    fun onLocalSelfieCaptured(bitmap: Bitmap) {
        viewModelScope.launch(snapIo) {
            try {
                if (currentProfileOrNull()?.resolvedThemeState() != ThemeState.DAMP_DARK) return@launch
                privacySandbox.saveSnapBitmap(bitmap)
                _feedback.update { it.copy(snapVersion = it.snapVersion + 1) }
                postBanner("照片已在本机加密保存，自律分达标后自动删除。")
            } catch (_: GeneralSecurityException) {
                postError("本地抓拍加密失败，未保存照片。")
            } catch (_: IOException) {
                postError("照片保存失败，请检查设备存储空间。")
            }
        }.invokeOnCompletion { bitmap.recycle() }
    }

    private suspend fun clearLocalSnap(): Boolean {
        val deleted = withContext(snapIo) { privacySandbox.destroyLocalSnap() }
        if (!deleted) postError("本地抓拍清理失败，请检查设备存储。")
        return deleted
    }

    fun toggleBackgroundPolicy() {
        val profile = currentProfileOrNull() ?: return postError("书院档案尚未加载，请稍后重试。")
        val next = if (profile.resolvedBackgroundPolicy() == BackgroundPolicy.FRONT_CAMERA_LIVE) {
            BackgroundPolicy.FRONT_CAMERA_SNAP
        } else {
            BackgroundPolicy.FRONT_CAMERA_LIVE
        }
        viewModelScope.launch {
            repository.updateDampBackgroundMode(next)
                .onSuccess {
                    postBanner(
                        if (next == BackgroundPolicy.FRONT_CAMERA_LIVE) "已切换为低帧前置动态滤镜模式"
                        else "已切换为前置定格抓拍模式"
                    )
                }
                .onFailure { postError(it.localizedMessage ?: "切换背景策略失败") }
        }
    }

    fun toggleMentorStyle() {
        val profile = currentProfileOrNull() ?: return postError("书院档案尚未加载，请稍后重试。")
        val next = if (profile.resolvedMentorStyle() == MentorStyle.STRICT_MASTER) {
            MentorStyle.PEER_COMPANION
        } else {
            MentorStyle.STRICT_MASTER
        }
        viewModelScope.launch {
            repository.updateMentorStyle(next)
                .onSuccess {
                    postBanner(
                        if (next == MentorStyle.STRICT_MASTER) "已切换到严格点评"
                        else "已切换到温和引导"
                    )
                }
                .onFailure { postError(it.localizedMessage ?: "切换启发风格失败") }
        }
    }

    // ==================== 1. SOCRATIC HARD STATE MACHINE ====================

    fun startSocraticSession(
        domain: String,
        promptTitle: String,
        track: DifficultyTrack,
        linkedClueId: String = ""
    ) {
        if (promptTitle.isBlank()) {
            postError("请先写下想弄懂的问题。")
            return
        }
        val profile = currentProfileOrNull()
        val session = SocraticSession(
            domain = domain.ifBlank { "深度思考" },
            promptTitle = promptTitle.trim(),
            track = track.name,
            state = SocraticState.LOCKED.name,
            mentorStyle = (profile?.resolvedMentorStyle() ?: MentorStyle.STRICT_MASTER).name,
            linkedClueId = linkedClueId
        )
        submitOnce("newSession") {
            repository.createSession(session)
                .onSuccess {
                    privacySandbox.saveLastActiveSessionId(it)
                    postBanner("已进入闭关态（LOCKED）：请先在草稿板独立推演")
                }
                .onFailure { postError(it.localizedMessage ?: "创建闭关失败") }
        }
    }

    fun sessionFocusSeconds(session: SocraticSession): Flow<Int> =
        privacySandbox.sessionFocusSeconds(session.id, session.cloudFocusSeconds)

    fun saveLastActiveSessionId(id: String) {
        viewModelScope.launch { privacySandbox.saveLastActiveSessionId(id) }
    }

    fun saveSessionFocusSeconds(session: SocraticSession, seconds: Int, syncDuration: Boolean) {
        // 完成或放弃会让旧页面退出，退出回调不能重新写入已经清理的计时。
        val latest = (sessionsState.value as? DataState.Success)?.data?.find { it.id == session.id } ?: session
        if (seconds <= 0 || latest.resolvedState() == SocraticState.COMPLETED) return
        viewModelScope.launch {
            try {
                privacySandbox.saveSessionFocusSeconds(session.id, seconds)
            } catch (_: IOException) {
                postError("本机专注时间保存失败，请检查设备存储。")
            }
            val nextMinutes = (seconds / 60).coerceAtMost(600)
            if (syncDuration && nextMinutes > latest.durationMinutes) {
                repository.updateSession(session.id, mapOf("durationMinutes" to nextMinutes))
                    .onFailure { postError("专注时间同步失败，请检查网络。") }
            }
        }
    }

    fun saveSessionDraft(session: SocraticSession, draftText: String, stuckPoint: String) {
        if (session.id.isBlank() || session.resolvedState() == SocraticState.COMPLETED) return
        viewModelScope.launch {
            repository.updateSession(
                session.id,
                mapOf(
                    "draftText" to draftText.take(4000),
                    "stuckPoint" to stuckPoint.take(1000)
                )
            ).onFailure { postError("思考草稿保存失败，请重试。") }
        }
    }

    fun saveFeynmanDraft(session: SocraticSession, feynmanText: String) {
        if (session.id.isBlank() || session.resolvedState() != SocraticState.FEYNMAN_POLISH) return
        viewModelScope.launch {
            repository.updateSession(session.id, mapOf("feynmanDraft" to feynmanText.take(4000)))
                .onFailure { postError("复述草稿保存失败，请重试。") }
        }
    }

    fun requestNextSocraticHint(
        session: SocraticSession,
        draftText: String,
        stuckPoint: String,
        linkedClue: MultimodalClue?,
        overdraftPlankCompleted: Boolean = false
    ) {
        val currentState = session.resolvedState()
        if (!SocraticStateEngine.canRequestHint(currentState)) {
            postBanner("当前无法获取更多提示，请先整理思路。")
            return
        }
        val preCheck = SocraticStateEngine.preCheckDraftEffort(draftText, stuckPoint, session.resolvedTrack())
        if (preCheck is EffortGateResult.RejectedLocally) {
            postError(preCheck.gentleFeedback)
            return
        }

        assessHint(session, currentState, draftText, stuckPoint, linkedClue, overdraftPlankCompleted)
    }

    private fun assessHint(
        session: SocraticSession, currentState: SocraticState, draftText: String, stuckPoint: String,
        linkedClue: MultimodalClue?, overdraftPlankCompleted: Boolean, restored: PendingWebReply? = null
    ) {
        val targetHintLevel = SocraticStateEngine.nextHintState(currentState)
        val profile = currentProfileOrNull()
        val mentorStyle = profile?.resolvedMentorStyle() ?: session.resolvedMentorStyle()

        // 断网时给每次状态写入和中断恢复各自留出确认时间。
        suspend fun writeAssessment(fields: Map<String, Any>): Result<Unit> =
            withTimeoutOrNull(10_000L) { repository.updateSession(session.id, fields) }
                ?: Result.failure(IOException("闭关进度同步超时，请检查网络后重试。"))

        launchAi("正在检查思路，准备下一步提示…", session.id, targetHintLevel, restored) {
            var restoreState = true
            try {
                if (session.resolvedState() != SocraticState.ASSESSING_EFFORT) {
                    // 另一台设备已恢复原层级时，只重启评估，不回写旧草稿。
                    writeAssessment(buildMap {
                        put("state", SocraticState.ASSESSING_EFFORT.name)
                        if (restored == null) {
                            put("draftText", draftText.take(4000))
                            put("stuckPoint", stuckPoint.take(1000))
                        }
                    }).onFailure {
                        // 存储明确拒绝开始评估时，不能撤销另一台设备正在进行的评估。
                        if (it is IllegalStateException) restoreState = false
                    }.getOrThrow()
                }
                val res = if (restored != null) restored.awaitParsedReply(session) {
                    aiService.parseEffort(it, targetHintLevel)
                } else aiService.assessEffortAndGenerateHint(
                    promptTitle = session.promptTitle,
                    domain = session.domain,
                    draftText = draftText,
                    stuckPoint = stuckPoint,
                    targetHintLevel = targetHintLevel,
                    mentorStyle = mentorStyle,
                    linkedClue = linkedClue
                )
                if (!res.sincere) {
                    val nextFails = (session.failCountAtLevel + 1).coerceAtMost(50)
                    val tripBreaker = SocraticStateEngine.shouldTripCircuitBreaker(nextFails, res.frustrationDetected)
                    writeAssessment(
                        mapOf(
                            "state" to currentState.name,
                            "failCountAtLevel" to nextFails,
                            "circuitBreakerTripped" to tripBreaker
                        )
                    ).getOrThrow()
                    restoreState = false
                    if (tripBreaker) {
                        _feedback.update {
                            it.copy(
                                circuitBreakerDialog = "${res.feedback}\n\n可以先休息 3 分钟，或切换到快速模式继续练习。"
                            )
                        }
                    } else {
                        postError("请再补充一步思路。${res.feedback}")
                    }
                } else {
                    val hintField = when (targetHintLevel) {
                        SocraticState.HINT_L1 -> "hintL1"
                        SocraticState.HINT_L2 -> "hintL2"
                        else -> "hintL3"
                    }
                    val isL3 = targetHintLevel == SocraticState.HINT_L3
                    val updates = mutableMapOf<String, Any>(
                        "state" to targetHintLevel.name,
                        hintField to res.hintText.take(1500),
                        "failCountAtLevel" to 0
                    )
                    if (isL3) {
                        updates["unripeFruit"] = true
                        updates["nextReforgeEpochMs"] = SocraticStateEngine.computeNextReforgeEpochMs(
                            nowEpochMs = System.currentTimeMillis(),
                            usedL3OrCircuitBreaker = true,
                            previousReforgeCount = if (session.reforgeId != null) 1 else 0
                        )
                    }
                    writeAssessment(updates).getOrThrow()
                    restoreState = false
                    val extraNote = if (isL3) {
                        val days = if (session.reforgeId != null) 7 else 3
                        val plank = if (overdraftPlankCompleted) "已完成平板支撑，" else ""
                        "（${plank}本题将在 $days 天后换题重练）"
                    } else ""
                    postBanner("已解锁新提示。${res.feedback}$extraNote")

                    if (res.frustrationDetected) {
                        _feedback.update {
                            it.copy(circuitBreakerDialog = "先喝口水，放松 2 分钟。也可以切换到快速模式继续练习。")
                        }
                    }
                }
            } finally {
                if (restoreState && (currentCoroutineContext().isActive || waitingSession.value != session.id)) {
                    withContext(NonCancellable) {
                        writeAssessment(mapOf("state" to currentState.name))
                            .onFailure { postError("评估已中断，原进度未收到同步确认，请检查网络后重试。") }
                    }
                }
            }
        }
    }

    private val SocraticSession.beforeAssessment: SocraticState
        get() = when {
            hintL2.isNotBlank() -> SocraticState.HINT_L2
            hintL1.isNotBlank() -> SocraticState.HINT_L1
            else -> SocraticState.LOCKED
        }

    private fun SocraticSession.canResume(reply: PendingWebReply): Boolean = when (reply.task) {
        AiTask.HINT -> (resolvedState() == SocraticState.ASSESSING_EFFORT || resolvedState() == beforeAssessment) &&
            reply.targetHintLevel == SocraticStateEngine.nextHintState(beforeAssessment)
        AiTask.FEYNMAN -> resolvedState() == SocraticState.FEYNMAN_POLISH
        else -> false
    }

    suspend fun recoverSocraticSessions(sessions: List<SocraticSession>, nowMs: Long = System.currentTimeMillis()) {
        if (feedback.value.aiBusy) return
        val pending = privacySandbox.pendingWebReply(nowMs)
        val waiting = pending?.let { reply ->
            // 云端会话尚未返回时保留粘贴内容，也不锁住别的题目。
            val session = sessions.find { it.id == reply.sessionId } ?: return@let null
            val valid = session.canResume(reply)
            if (!valid) privacySandbox.savePendingWebReply(null)
            session.takeIf { valid }
        }
        waitingSession.value = waiting?.id
        sessions.filter { it.id != waiting?.id && it.resolvedState() == SocraticState.ASSESSING_EFFORT }
            .forEach { resumeAssessment(it, silent = true) }
    }

    fun resumeWebReply(session: SocraticSession) {
        viewModelScope.launch {
            val reply = privacySandbox.pendingWebReply()
            if (reply == null) {
                waitingSession.value = null
                resumeAssessment(session, silent = true)
                return@launch postError("上次网页请求已过期，请重新申请。")
            }
            if (reply.sessionId != session.id || !session.canResume(reply)) return@launch
            when (reply.task) {
                AiTask.HINT -> assessHint(session, session.beforeAssessment, session.draftText, session.stuckPoint,
                    null, false, reply)
                AiTask.FEYNMAN -> evaluateRetelling(session, session.feynmanDraft, null,
                    sessionFocusSeconds(session).first(), reply)
                else -> Unit
            }
        }
    }

    private suspend fun <T> PendingWebReply.awaitParsedReply(session: SocraticSession, parse: (JSONObject) -> T): T {
        val profile = aiStore.profiles.value.firstOrNull { it.id == profileId && it.type == AiProviderType.WEB_BRIDGE }
            ?: AiProfileConfig(profileId, "上次网页请求", AiProviderType.WEB_BRIDGE)
        return aiService.webBridge.awaitReply(profile, task, prompt, null, restored = true) { raw ->
            val json = WebAiResponseParser.parse(task, raw, session.promptTitle, targetHintLevel)
            aiStore.checkWebReply(json)
            parse(json)
        }
    }

    fun resumeAssessment(session: SocraticSession, silent: Boolean = false) {
        if (feedback.value.aiBusy || waitingSession.value == session.id ||
            session.resolvedState() != SocraticState.ASSESSING_EFFORT) return
        val previous = session.beforeAssessment
        submitOnce("session:${session.id}") {
            repository.updateSession(session.id, mapOf("state" to previous.name))
                .onSuccess { if (!silent) postBanner("已恢复评估前的进度，草稿和已解锁提示均已保留。") }
                .onFailure { if (!silent) postError("恢复失败，请联网核对题目进度。") }
        }
    }

    fun downgradeSessionToBaseline(session: SocraticSession) {
        viewModelScope.launch {
            repository.updateSession(
                session.id,
                mapOf(
                    "track" to DifficultyTrack.BASELINE.name,
                    "circuitBreakerTripped" to true,
                    "unripeFruit" to true,
                    "nextReforgeEpochMs" to SocraticStateEngine.computeNextReforgeEpochMs(
                        System.currentTimeMillis(), true, if (session.reforgeId != null) 1 else 0
                    ),
                    "failCountAtLevel" to 0
                )
            ).onSuccess {
                dismissCircuitBreaker()
                postBanner("已切换到快速模式，先专注思考 3 到 5 分钟。")
            }.onFailure { postError(it.localizedMessage ?: "切换快速模式失败") }
        }
    }

    fun enterFeynmanPolish(session: SocraticSession, draftText: String, stuckPoint: String) {
        if (feedback.value.aiBusy || session.resolvedState() !in setOf(
                SocraticState.LOCKED, SocraticState.HINT_L1, SocraticState.HINT_L2, SocraticState.HINT_L3
            )) return
        if (draftText.trim().length < 8 || !SocraticStateEngine.effortDraftProgress(
                draftText, stuckPoint, session.resolvedTrack()).ready) {
            postError("复述前，请先在草稿中写下思路。")
            return
        }
        submitOnce("session:${session.id}") {
            repository.updateSession(
                session.id,
                mapOf(
                    "draftText" to draftText.take(4000),
                    "stuckPoint" to stuckPoint.take(1000),
                    "state" to SocraticState.FEYNMAN_POLISH.name
                )
            ).onSuccess {
                postBanner("请用文字或录音复述你的思路。")
            }.onFailure { postError(it.localizedMessage ?: "进入复述失败") }
        }
    }

    fun abandonSocraticSession(session: SocraticSession, elapsedFocusSeconds: Int = 0) {
        if (session.resolvedState() == SocraticState.COMPLETED || feedback.value.aiBusy) return
        if (currentProfileOrNull() == null) return postError("书院档案还未加载，请稍后再退堂。")
        val minutes = maxOf(focusMinutes(elapsedFocusSeconds), session.cloudFocusSeconds / 60)
        submitOnce("session:${session.id}") {
            repository.updateSession(
                session.id,
                mapOf(
                    "state" to SocraticState.COMPLETED.name,
                    "unripeFruit" to true,
                    "durationMinutes" to minutes
                )
            ).onSuccess {
                privacySandbox.clearSessionFocus(session.id)
                postBanner("已退堂，规则分 −3。本题记为未熟之果。")
            }.onFailure {
                postError("退堂未能保存，本次未扣分。")
            }
        }
    }

    fun submitFeynmanArticulation(
        session: SocraticSession,
        feynmanText: String,
        audioBytes: ByteArray? = null,
        elapsedFocusSeconds: Int = 0
    ) {
        if (session.resolvedState() != SocraticState.FEYNMAN_POLISH) return
        if (feynmanText.trim().length < 10 && (audioBytes == null || audioBytes.isEmpty())) {
            postError("请至少写 10 个字，或录制一段语音。")
            return
        }
        evaluateRetelling(session, feynmanText, audioBytes, elapsedFocusSeconds)
    }

    private fun evaluateRetelling(
        session: SocraticSession, feynmanText: String, audioBytes: ByteArray?, elapsedFocusSeconds: Int,
        restored: PendingWebReply? = null
    ) {
        val profile = currentProfileOrNull() ?: return postError("书院档案尚未加载，请稍后重试。")
        launchAi("正在检查复述，整理笔记…", session.id, restored = restored) {
            if (restored == null && aiStore.active.value.type == AiProviderType.WEB_BRIDGE &&
                feynmanText.isNotBlank() && feynmanText != session.feynmanDraft) {
                saveAiResult { repository.updateSession(session.id, mapOf("feynmanDraft" to feynmanText.take(4000))) }.getOrThrow()
            }
            val res = if (restored != null) restored.awaitParsedReply(session, aiService::parseFeynman)
            else aiService.evaluateFeynmanArticulation(
                promptTitle = session.promptTitle,
                domain = session.domain,
                originalStuckPoint = session.stuckPoint.ifBlank { session.draftText.take(200) },
                feynmanDraft = feynmanText.ifBlank { "（已提交语音口述复述）" },
                mentorStyle = profile.resolvedMentorStyle(),
                audioBytes = audioBytes
            )
            if (!res.clearEnough) {
                saveAiResult {
                    repository.updateSession(
                        session.id,
                        mapOf(
                            "feynmanDraft" to feynmanText.take(4000),
                            "feynmanProbe" to res.probeQuestion.take(1500)
                        )
                    )
                }.getOrThrow()
                postBanner("还有一处需要说明，请先回答 AI 的追问。")
            } else {
                val thinkMins = maxOf(session.durationMinutes, focusMinutes(elapsedFocusSeconds, session.resolvedTrack()))
                val card = CrystallizationCard(
                    domain = session.domain,
                    title = session.promptTitle,
                    originalStuckPoint = session.stuckPoint.ifBlank { session.draftText.take(220) }.ifBlank { "初始盲区" },
                    ahaMoment = res.ahaMoment,
                    finalArticulation = res.polishedArticulation,
                    tomorrowTeaser = res.tomorrowTeaser,
                    unripeFruit = session.unripeFruit,
                    nextReforgeEpochMs = session.nextReforgeEpochMs
                )
                savePassedArticulation(profile, session.copy(
                    feynmanDraft = feynmanText.take(4000), feynmanProbe = res.probeQuestion, durationMinutes = thinkMins
                ), card)
            }
        }
    }

    internal suspend fun savePassedArticulation(profile: UserProfile, session: SocraticSession, card: CrystallizationCard) {
        val now = System.currentTimeMillis()
        val goals = verifiedGoals(HabitCompletionMode.AUTO_DEEP_THINKING, now)
        val recovered = saveAiResult {
            repository.applyRuleScoreChange(
                currentProfile = profile, delta = 5,
                reason = "完成「启悱」闭关结晶：${session.promptTitle.take(40)}",
                evidenceSummary = "费曼复述通过，累计专注 +${session.durationMinutes} 分钟".withHabitCheckIns(now, goals),
                sourceModule = LedgerSourceModule.SOCRATIC, addedThinkMinutes = session.durationMinutes,
                addedEpiphanies = 1, updateStreak = true, succeededStreak = true,
                action = SessionCompletion(session, card)
            )
        }.getOrElse {
            if (it is CancellationException) throw it
            throw IOException("结晶未能保存，请核对闭关进度后重试。", it)
        }
        privacySandbox.clearSessionFocus(session.id)
        creditVerifiedHabits(goals, now, "深度思考",
            "结晶蓄火成功！规则分 +5，已生成个人认知结晶卡与明日引子。", recovered)
    }

    // 同一次核验共用打卡时间和习惯列表，确保账本与本机记录可以逐笔核对。
    private suspend fun verifiedGoals(mode: HabitCompletionMode, now: Long): List<HabitRule> {
        val active = repository.observeHabits().first().filter {
            it.resolvedStatus() == HabitStatus.ACTIVE && it.completionMode() == mode
        }
        val history = privacySandbox.observeHabitCheckInHistory(active.map { it.id }).first()
        return active.filterNot { HabitCadence.fromHabit(it).progressInCurrentPeriod(history.getValue(it.id), now).completed }
    }

    // 练习、抽查和账单已经分别结算。只追加周期进度，不生成第二笔账或手动撤销凭据。
    private suspend fun creditVerifiedHabits(
        goals: List<HabitRule>, now: Long, name: String, message: String, recovered: Boolean
    ) {
        val failures = mutableListOf<String>()
        var credited = false
        habitCheckInMutex.withLock {
            for (habit in goals) {
                val count = (habit.recentSuccesses + 1).coerceAtMost(1000)
                if (repository.updateHabit(habit.id, mapOf("recentSuccesses" to count)).isFailure) {
                    failures += "「${habit.title}」"
                    continue
                }
                try {
                    privacySandbox.appendHabitCheckIn(habit.id, now)
                    credited = true
                } catch (_: IOException) {
                    val restored = count == habit.recentSuccesses || repository.updateHabit(
                        habit.id, mapOf("recentSuccesses" to habit.recentSuccesses)
                    ).isSuccess
                    failures += "「${habit.title}」" + if (restored) "" else "（近期成功次数未能恢复）"
                }
            }
        }
        val result = message + if (credited) "已自动计入${name}进度。" else ""
        val warning = buildString {
            if (failures.isNotEmpty()) append("${failures.joinToString("、")}进度未能保存。")
            if (recovered && !withContext(snapIo) { privacySandbox.destroyLocalSnap() }) {
                append("本地抓拍清理失败，请检查设备存储。")
            }
        }
        if (warning.isNotEmpty()) postError(result + warning)
        else postBanner(result + if (recovered) "已重回安全线并清除本地抓拍。" else "")
    }

    // ==================== 2. MULTIMODAL INGESTION PIPELINE ====================

    fun ingestMultimodal(
        sourceType: MultimodalSourceType,
        rawInput: String,
        anchorHint: String,
        audioBytes: ByteArray? = null
    ) {
        if (rawInput.isBlank() && (audioBytes == null || audioBytes.isEmpty())) {
            postError("请粘贴文字、链接或先录制语音素材")
            return
        }
        ingestClue(sourceType, rawInput.take(2800)) {
            val prepared = if (sourceType == MultimodalSourceType.WEB_URL) {
                WebPageExtractor.fetchCleanedText(rawInput)
            } else rawInput
            aiService.ingestMultimodalSource(sourceType, prepared, anchorHint, audioBytes)
        }
    }

    fun ingestMultimodalImageUri(uri: Uri, anchorHint: String) {
        ingestClue(MultimodalSourceType.TEXT_CLIPBOARD, "相册图片") {
            withPickedImage(uri) { aiService.ingestMultimodalImage(it, anchorHint) }
        }
    }

    private suspend fun <T> withPickedImage(uri: Uri, block: suspend (Bitmap) -> T): T =
        withContext(Dispatchers.IO) {
            val bitmap = decodeScaledBitmapFromUri(appContext, uri)
                ?: throw IllegalArgumentException("无法读取所选图片，请重新选择。")
            try {
                block(bitmap)
            } finally {
                bitmap.recycle()
            }
        }

    private fun ingestClue(sourceType: MultimodalSourceType, source: String, generate: suspend () -> IngestedClueResult) {
        launchAi("正在生成思考题和分步提示…") {
            val result = generate()
            val clue = MultimodalClue(
                sourceType = sourceType.name,
                title = result.title,
                rawSource = source,
                questionPrompt = result.questionPrompt,
                clueL1 = result.clueL1,
                clueL2 = result.clueL2,
                clueL3 = result.clueL3,
                anchorRef = result.anchorRef,
                hesitationNotes = result.hesitationNotes
            )
            saveAiResult { repository.createClue(clue) }
                .onSuccess { postBanner("已摄入私有线索库（闭关期锁定），点击即可发起闭关挑战！") }
                .onFailure { postError(it.localizedMessage ?: "保存线索失败") }
        }
    }

    fun deleteClue(clueId: String) {
        viewModelScope.launch {
            repository.deleteClue(clueId)
                .onFailure { postError(it.localizedMessage ?: "删除线索失败") }
        }
    }

    // ==================== 3. LAYER 1 RULES, VERIFIERS & CALIBRATION ====================

    private suspend fun activeHabitCount(excludeId: String? = null): Int? {
        val habits = repository.observeHabits().catch { error ->
            if (error is CancellationException) throw error
            postError("无法读取活跃习惯数量，请稍后重试。")
        }.firstOrNull() ?: return null
        return habits.count { it.id != excludeId && it.resolvedStatus() == HabitStatus.ACTIVE }
    }

    private suspend fun startHabitPeriod(habit: HabitRule): Boolean {
        if (habit.resolvedModuleType() == HabitModuleType.EARLY_SLEEP) return true
        val start = HabitCadence.fromHabit(habit).currentWindowBounds(System.currentTimeMillis()).first
        return try {
            privacySandbox.saveHabitSettledPeriods(mapOf(habit.id to start))
            true
        } catch (_: IOException) {
            postError("习惯已保存，本机未能记录周期起点，请检查设备存储。")
            false
        }
    }

    fun createHabitRule(
        title: String,
        domain: String,
        moduleType: HabitModuleType,
        targetDesc: String,
        targetValue: Int,
        unit: String,
        penaltyPoints: Int = 5,
        sleepCutoffHour: Int,
        sleepCutoffMinute: Int,
        forceBenchPool: Boolean = false,
        reminder: HabitReminderConfig? = null,
        rewardPoints: Int = 3
    ) {
        if (rewardPoints !in 1..50 || penaltyPoints !in 1..50) {
            postError("奖惩分值应在 1 到 50 之间")
            return
        }
        val rule = HabitRule(
            title = title.trim(),
            domain = domain.ifBlank { "自律契约" },
            moduleType = moduleType.name,
            targetDesc = targetDesc.ifBlank { "目标 $targetValue $unit" },
            targetValue = targetValue.coerceIn(1, 100000),
            unit = unit.ifBlank { "次" },
            penaltyPoints = penaltyPoints,
            rewardPoints = rewardPoints,
            sleepCutoffHour = sleepCutoffHour.coerceIn(0, 23),
            sleepCutoffMinute = sleepCutoffMinute.coerceIn(0, 59)
        )
        submitOnce("newHabit") {
            habitStatusMutex.withLock {
                val activeCount = activeHabitCount() ?: return@submitOnce
                val status = if (forceBenchPool || activeCount >= 3) HabitStatus.BENCH_POOL else HabitStatus.ACTIVE
                repository.createHabit(rule.copy(status = status.name))
                    .onSuccess { id ->
                        if (status == HabitStatus.ACTIVE && !startHabitPeriod(rule.copy(id = id, createdAt = Timestamp.now())))
                            return@onSuccess
                        if (reminder != null && !saveReminder(id, reminder)) return@onSuccess
                        if (status == HabitStatus.BENCH_POOL) {
                            postBanner("防暴走初筛生效：已有 $activeCount 个活跃习惯，新契约已放入「候补池」！")
                        } else {
                            postBanner("已新建习惯「${rule.title}」")
                        }
                    }
                    .onFailure { postError(it.localizedMessage ?: "创建契约失败") }
            }
        }
    }

    fun editHabitRule(
        habit: HabitRule,
        title: String,
        targetDesc: String,
        targetValue: Int,
        unit: String,
        penaltyPoints: Int,
        sleepCutoffHour: Int,
        sleepCutoffMinute: Int,
        reminder: HabitReminderConfig? = null,
        rewardPoints: Int = habit.rewardPoints
    ) {
        val name = title.trim()
        val description = targetDesc.trim()
        val measure = unit.trim()
        val error = when {
            name.length !in 1..80 -> "契约名称请填写 1 到 80 个字"
            description.length !in 1..120 -> "目标说明请填写 1 到 120 个字"
            targetValue !in 1..100000 -> "目标值应在 1 到 100000 之间"
            measure.length !in 1..20 -> "单位请填写 1 到 20 个字"
            penaltyPoints !in 1..50 || rewardPoints !in 1..50 -> "奖惩分值应在 1 到 50 之间"
            sleepCutoffHour !in 0..23 || sleepCutoffMinute !in 0..59 -> "早睡时间应在 00:00 到 23:59 之间"
            else -> null
        }
        if (error != null) {
            postError(error)
            return
        }
        viewModelScope.launch {
            repository.updateHabit(
                habit.id,
                mapOf(
                    "title" to name,
                    "targetDesc" to description,
                    "targetValue" to targetValue,
                    "unit" to measure,
                    "penaltyPoints" to penaltyPoints,
                    "rewardPoints" to rewardPoints,
                    "sleepCutoffHour" to sleepCutoffHour,
                    "sleepCutoffMinute" to sleepCutoffMinute
                )
            ).onSuccess {
                val edited = habit.copy(unit = measure, targetValue = targetValue)
                if (habit.resolvedStatus() == HabitStatus.ACTIVE &&
                    HabitCadence.fromHabit(edited) != HabitCadence.fromHabit(habit) && !startHabitPeriod(edited))
                    return@onSuccess
                if (reminder == null || saveReminder(habit.id, reminder)) postBanner("已更新契约「$name」")
            }
                .onFailure { postError(it.localizedMessage ?: "更新契约失败") }
        }
    }

    private suspend fun saveReminder(id: String, reminder: HabitReminderConfig?): Boolean = try {
        ReminderScheduler(appContext).saveHabitReminder((repository as? QiFeiRepository)?.owner ?: "guest_local", id, reminder)
        true
    } catch (_: IOException) {
        postError("习惯已保存，提醒设置保存失败，请检查设备存储。")
        false
    }

    fun deleteHabitRule(habitId: String) {
        viewModelScope.launch {
            repository.deleteHabit(habitId)
                .onSuccess { if (saveReminder(habitId, null)) postBanner("已删除契约，历史账本保留。") }
                .onFailure { postError(it.localizedMessage ?: "删除契约失败") }
        }
    }

    private fun habitDateKey(date: Date = Date()): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

    fun recordHabitSuccess(habit: HabitRule) {
        val current = (habitsState.value as? DataState.Success)?.data?.find { it.id == habit.id }
        if (habit.completionMode() != HabitCompletionMode.MANUAL ||
            (current != null && current.completionMode() != HabitCompletionMode.MANUAL)) {
            return postError("「${habit.title}」需通过核验或思考练习自动完成，不能手动打卡。")
        }
        val rule = current ?: habit
        val times = history.value[rule.id].orEmpty()
        val now = System.currentTimeMillis()
        val projected = if (HabitCadence.fromHabit(rule).progressInCurrentPeriod(times, now).completed) times else times + now
        optimisticHabitWrite(rule.id, projected) { settleHabit(rule, true) }
    }

    private fun optimisticHabitWrite(id: String, projected: List<Long>, write: suspend () -> Unit) {
        if (id in pendingHistory.value) return
        pendingHistory.update { it + (id to projected) }
        clearMessages()
        viewModelScope.launch {
            try {
                write()
            } catch (_: IOException) {
                postError("本机保存失败，请检查存储空间后重试。")
            } finally {
                pendingHistory.update { it - id }
            }
        }
    }

    fun recordHonestSlip(habit: HabitRule) {
        optimisticHabitWrite(habit.id, history.value[habit.id].orEmpty()) { settleHabit(habit, false) }
    }

    fun refreshAutomaticPenalties(nowMs: Long = System.currentTimeMillis()) = viewModelScope.launch(Dispatchers.IO) {
        val profile = currentProfileOrNull() ?: return@launch
        val state = habitsState.first { it !is DataState.Loading } as? DataState.Success ?: return@launch
        val active = state.data.filter {
            it.resolvedStatus() == HabitStatus.ACTIVE && it.resolvedModuleType() != HabitModuleType.EARLY_SLEEP
        }
        try {
            habitCheckInMutex.withLock {
                if (!reconcilePendingHabit()) return@launch
                settleMissedHabits(active, profile, nowMs)

                val date = habitDateKey(Date(nowMs))
                if (privacySandbox.lastDebtOverduePenaltyDate.first() == date) return@launch
                val debts = debtsState.first { it !is DataState.Loading } as? DataState.Success ?: return@launch
                val overdue = debts.data.count {
                    it.resolvedStatus() == DebtStatus.PENDING && it.dueEpochMs > 0 && nowMs > it.dueEpochMs
                }
                if (overdue > 0) {
                    writeHabitScore {
                        repository.applyRuleScoreChange(
                            profile, -2 * minOf(overdue, 3), "体能债逾期", "$date 有 $overdue 笔逾期，每天最多扣 6 分",
                            LedgerSourceModule.PHYSICAL_DEBT, spawnPhysicalDebtOnViolation = false,
                            action = OverdueDebtPenalty(date)
                        )
                    }.onFailure { return@launch postError("逾期扣分未完成，下次打开时将核对账本。") }
                }
                privacySandbox.saveDebtPenaltyDate(date)
            }
        } catch (_: IOException) {
            postError("无法保存结算进度，下次打开时将核对账本。")
        }
    }

    private suspend fun settleMissedHabits(active: List<HabitRule>, profile: UserProfile, nowMs: Long) {
        val initial = mutableMapOf<String, Long>()
        val next = mutableMapOf<String, Long>()
        val due = active.mapNotNull { habit ->
            val start = HabitCadence.fromHabit(habit).currentWindowBounds(nowMs).first
            val checked = privacySandbox.habitSettledPeriod(habit.id)
            if (checked == null) {
                initial[habit.id] = start
                return@mapNotNull null
            }
            if (checked >= start) return@mapNotNull null
            next[habit.id] = start
            habit to checked
        }
        // 首次升级只记当前周期，已有习惯的账本暂时不可用也不影响新习惯。
        if (initial.isNotEmpty()) privacySandbox.saveHabitSettledPeriods(initial)
        if (due.isEmpty()) return

        // 读到本次检查为止，包含周期结束后才写入的撤销记录。
        val ledger = repository.readLedgerWindow(due.minOf { it.second }, nowMs + 1).getOrElse {
            if (it is CancellationException) throw it
            return postError("无法核对打卡账本，已保留结算起点，请联网后重试。")
        }
        val reversed = ledger.filter { it.id.startsWith("undo_") || it.id.startsWith("transfer_") }
            .mapTo(mutableSetOf()) { it.evidenceSummary.removePrefix("冲正原记录 ") }
        val confirmed = mutableMapOf<String, MutableList<Long>>()
        val revoked = mutableMapOf<String, MutableSet<Long>>()
        val unidentified = mutableMapOf<HabitCompletionMode, MutableList<Long>>()
        for (entry in ledger) {
            if (entry.delta <= 0 || entry.provisional) continue
            val stamp = entry.evidenceSummary.substringAfterLast(CHECK_IN_MARKER, "")
            val time = stamp.substringBefore(':').toLongOrNull()
            if (time != null) {
                if (stamp.endsWith(':')) continue
                for (id in stamp.substringAfter(':').split(',')) {
                    if (entry.id in reversed) revoked.getOrPut(id) { mutableSetOf() }.add(time)
                    else confirmed.getOrPut(id) { mutableListOf() }.add(time)
                }
            } else if (entry.id !in reversed) {
                // 旧版账目没有编号。改名或同名后无法确认归属，只暂缓同类习惯在当期的补扣。
                val mode = when {
                    entry.reason.startsWith("契约守约打卡：") -> HabitCompletionMode.MANUAL
                    entry.reason.startsWith("完成「启悱」闭关结晶：") -> HabitCompletionMode.AUTO_DEEP_THINKING
                    entry.reason.startsWith("延迟微抽查通过转正：") -> HabitCompletionMode.AUTO_DELAYED_REVIEW
                    entry.reason.startsWith("消费预算截屏核验（") -> HabitCompletionMode.AUTO_SPENDING_BUDGET
                    else -> continue
                }
                entry.createdAt?.let { unidentified.getOrPut(mode) { mutableListOf() }.add(it.toDate().time) }
            }
        }
        val history = privacySandbox.observeHabitCheckInHistory(due.map { it.first.id }).first()
        val missed = due.flatMap { (habit, checked) ->
            val cadence = HabitCadence.fromHabit(habit)
            val unconfirmed = unidentified[habit.completionMode()].orEmpty().mapTo(mutableSetOf()) {
                cadence.currentWindowBounds(it).first
            }
            // 同一次打卡在两处共用毫秒值。账本中已撤销的打卡也要从本次计算中剔除。
            val shared = confirmed[habit.id].orEmpty()
            val localOnly = history.getValue(habit.id) - (revoked[habit.id].orEmpty() + shared)
            val times = localOnly + shared
            val periods = habit.missedPeriods(checked, nowMs, times)
            if (periods.any { it in unconfirmed }) next.remove(habit.id)
            periods.filterNot { it in unconfirmed }.take(3).map { period ->
                Triple(habit, period, cadence.currentWindowBounds(period).second)
            }
        }.sortedWith(compareByDescending<Triple<HabitRule, Long, Long>> { it.third }
            .thenByDescending { it.second }.thenBy { it.first.id })

        // 先选定最近三笔再记账。部分提交后重试，已入账的周期仍占用原来的额度。
        var remaining = 15
        for ((habit, period, end) in missed.take(3)) {
            if (remaining == 0) break
            val points = minOf(habit.penaltyPoints, remaining)
            val key = if (habit.id.length <= 100 && '-' !in habit.id) habit.id else habit.id.encodeUtf8().sha256().hex()
            val action = HabitCheckIn(habit.id, nowMs, "miss_${key}_${ledgerDay(period)}")
            writeHabitScore {
                repository.applyRuleScoreChange(
                    profile, -points, "漏打卡：${habit.title}",
                    "${habitDateKey(Date(period))} 至 ${habitDateKey(Date(end - 1))} 未完成目标",
                    LedgerSourceModule.MANUAL_PLEDGE, spawnPhysicalDebtOnViolation = true, action = action
                )
            }.onFailure { return postError("漏打卡结算未完成，下次打开时将核对账本。") }
            remaining -= points
        }
        if (next.isNotEmpty()) privacySandbox.saveHabitSettledPeriods(next)
    }

    fun saveSleepNote(dateKey: String, note: String) {
        viewModelScope.launch {
            try {
                privacySandbox.saveSleepNote(dateKey, note)
            } catch (_: IOException) {
                postError("入睡备注未能保存，请检查设备存储。")
            }
        }
    }

    fun refreshSleepInsight(nowMs: Long = System.currentTimeMillis()) =
        viewModelScope.launch(Dispatchers.IO) {
            val morning = Calendar.getInstance().apply { timeInMillis = nowMs }
            if (morning.get(Calendar.HOUR_OF_DAY) * 60 + morning.get(Calendar.MINUTE) < 390 ||
                !EarlySleepBacktrackVerifier.hasUsageStatsPermission(appContext)) return@launch
            val state = habitsState.first { it !is DataState.Loading } as? DataState.Success ?: return@launch
            val habit = state.data.firstOrNull {
                it.resolvedStatus() == HabitStatus.ACTIVE && it.completionMode() == HabitCompletionMode.AUTO_EARLY_SLEEP
            } ?: return@launch
            try {
                val report = sleepReportMutex.withLock {
                    val date = habitDateKey(Date(nowMs))
                    val existing = if (privacySandbox.lastSleepAuditDate.first() == date)
                        privacySandbox.sleepInsight(date).first() else null
                    if (existing?.lastActiveTimeLabel != null && !existing.briefSummary.startsWith("昨晚 ")) return@launch
                    val audit = EarlySleepBacktrackVerifier.auditLastNightSleep(appContext,
                        habit.sleepCutoffHour, habit.sleepCutoffMinute, maxAllowedMinutes = habit.sleepLimitMinutes,
                        nowMs = nowMs)
                    privacySandbox.saveSleepInsight(audit.insight ?: return@launch)
                    // 当天已结算，只补展示报告，不再进入打卡、记分或建债流程。
                    if (existing != null) return@launch
                    audit
                }
                settleHabit(habit, !report.violated, report, nowMs, automatic = true)
            } catch (_: IOException) {
                postError("早睡记录未能保存，下次打开时将核对账本。")
            }
        }

    fun runEarlySleepBacktrack(habit: HabitRule) {
        val rule = (habitsState.value as? DataState.Success)?.data?.find { it.id == habit.id } ?: habit
        if (rule.completionMode() != HabitCompletionMode.AUTO_EARLY_SLEEP) return postError("请选择早睡习惯。")
        viewModelScope.launch {
            val report = try {
                withContext(Dispatchers.IO) {
                    sleepReportMutex.withLock {
                        val audit = EarlySleepBacktrackVerifier.auditLastNightSleep(appContext,
                            rule.sleepCutoffHour, rule.sleepCutoffMinute, maxAllowedMinutes = rule.sleepLimitMinutes)
                        audit.insight?.let { privacySandbox.saveSleepInsight(it) }
                        audit
                    }
                }
            } catch (_: IOException) {
                return@launch postError("早睡总结未能保存，本次未结算。")
            }
            _feedback.update { it.copy(lastSleepAudit = report) }
            if (report.windowEndMs == null) return@launch postError(report.summary)
            try {
                settleHabit(rule, !report.violated, report)
            } catch (_: IOException) {
                postError("早睡记录未能保存，下次打开时将核对账本。")
            }
        }
    }

    // 事务可能已经提交，即使客户端没收到回执也不能直接恢复旧进度。
    private suspend fun writeHabitScore(write: suspend () -> Result<Boolean>): Result<Boolean> = try {
        write()
    } catch (timeout: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(timeout)
    } catch (failure: IOException) {
        Result.failure(failure)
    }

    private suspend fun habitCommitted(receipt: LastHabitActionUndo, reversing: Boolean): Boolean? {
        val id = if (reversing) receipt.reversalId else receipt.entryId
        val entry = if (repository is QiFeiRepository) {
            repository.readLedgerEntry(id).getOrElse { return null }
        } else {
            val entries = repository.observeLedger(limit = null).catch { error ->
                if (error !is IOException) throw error
            }.firstOrNull() ?: return null
            entries.find { it.id == id }
        } ?: return false
        // 首笔日账编号由日期决定，还要核对记账内容。
        return if (reversing) entry.evidenceSummary == "冲正原记录 ${receipt.entryId}"
        else entry.reason.endsWith("：${receipt.habitTitle}") && entry.scoreBefore == receipt.previousScore &&
            entry.scoreAfter - entry.scoreBefore == receipt.deltaApplied
    }

    // 启动或再次操作前只核对未完成的本机写入，绝不重新记分。
    private suspend fun reconcilePendingHabit(): Boolean {
        try {
            val (receipt, reversing) = privacySandbox.pendingHabitWrite() ?: return true
            val committed = habitCommitted(receipt, reversing)
            // 历史保存失败后，补偿撤销也可能已入账。只补回仍然有效的原账。
            val shouldApply = if (!reversing && committed == true) {
                habitCommitted(receipt, reversing = true)?.not()
            } else committed
            when (shouldApply) {
                null -> postError("上次记账尚未确认，请联网后再试。")
                false -> {
                    privacySandbox.discardPendingHabitWrite()
                    return true
                }
                true -> {
                    if (reversing) privacySandbox.removeLastHabitCheckIn(receipt.habitId, receipt)
                    else privacySandbox.appendHabitCheckIn(receipt.habitId, receipt.checkinTimestampMs, receipt)
                    postBanner("已按账本恢复「${receipt.habitTitle}」的进度。")
                }
            }
        } catch (_: IOException) {
            postError("无法核对上次打卡，请检查本机存储后重试。")
        }
        return false
    }

    private suspend fun settleHabit(
        habit: HabitRule, success: Boolean, report: EarlySleepAuditReport? = null,
        now: Long = System.currentTimeMillis(), automatic: Boolean = false
    ) {
        if (habit.resolvedStatus() != HabitStatus.ACTIVE) return postError("请先启用习惯「${habit.title}」再打卡。")
        habitCheckInMutex.withLock {
            if (!reconcilePendingHabit()) return
            val auditDate = report?.windowEndMs?.let { habitDateKey(Date(it)) }
            val auditId = report?.windowEndMs?.let { sleepLedgerId(ledgerDay(it)) }
            val cadence = HabitCadence.fromHabit(habit)
            val times = privacySandbox.observeHabitCheckInHistory(habit.id).first()
            val completed = cadence.progressInCurrentPeriod(times, now).completed
            if (auditDate != null) {
                val last = privacySandbox.lastSleepAuditDate.first()
                // 旧版账目没有固定编号。按两次 06:30 之间的写入时间核对旧账，避免下载全量账本。
                val recorded = if (last == auditDate) true else {
                    val start = report.windowEndMs
                    val end = Calendar.getInstance().apply { timeInMillis = start; add(Calendar.DATE, 1) }.timeInMillis
                    val entries = repository.readLedgerWindow(start, end).getOrElse {
                        return postError("无法核对早睡账本，请联网后重试。")
                    }
                    entries.any { entry ->
                        entry.id == auditId || (!entry.id.endsWith("_sleep") &&
                            entry.resolvedSourceModule() == LedgerSourceModule.EARLY_SLEEP && entry.reason.startsWith("早睡回溯"))
                    }
                }
                if (recorded || (last == null && success && privacySandbox.getHabitSuccessDate(habit.id) == auditDate)) {
                    if (last != auditDate) privacySandbox.setLastSleepAuditDate(auditDate)
                    if (!automatic) postBanner("$auditDate 的早睡记录已结算，本次仅刷新报告。")
                    return
                }
            }
            if (report == null && success && completed) {
                return postBanner(if (cadence.periodType == HabitPeriodType.DAILY)
                    "今日已完成「${habit.title}」守约打卡，明天继续保持！" else "本周期目标已全部完成！")
            }
            val profile = currentProfileOrNull() ?: return postError("档案尚未加载，请稍后重试。")
            val source = if (!success && report == null) LedgerSourceModule.MANUAL_PLEDGE else when (habit.resolvedModuleType()) {
                HabitModuleType.EARLY_SLEEP -> LedgerSourceModule.EARLY_SLEEP
                HabitModuleType.DELAYED_REVIEW -> LedgerSourceModule.DELAYED_REVIEW
                HabitModuleType.PHYSICAL_DEBT -> LedgerSourceModule.PHYSICAL_DEBT
                HabitModuleType.SPENDING_BUDGET -> LedgerSourceModule.SPENDING_BUDGET
                HabitModuleType.DEEP_THINKING -> LedgerSourceModule.SOCRATIC
            }
            val reason = when {
                report != null -> if (success) "早睡回溯守约" else "早睡回溯违约"
                success -> "契约守约打卡"
                else -> "契约违约自报"
            }
            val action = HabitCheckIn(habit.id, now, auditId)
            val result = withContext(HabitWriteJournal(privacySandbox, auditDate)) {
                writeHabitScore {
                    repository.applyRuleScoreChange(
                        currentProfile = profile,
                        delta = if (success) habit.rewardPoints else -habit.penaltyPoints,
                        reason = "$reason：${habit.title}",
                        evidenceSummary = when {
                            report != null -> "${report.checkedWindowLabel} 有效亮屏 ${report.totalActiveSeconds} 秒"
                            success -> "完成 1 次 · ${cadence.formatSummary()} · ${habit.targetDesc}".withHabitCheckIns(now, listOf(habit))
                            else -> "主动记录未完成，生成 20 个深蹲的运动补打卡。"
                        },
                        sourceModule = source, updateStreak = true, succeededStreak = success,
                        spawnPhysicalDebtOnViolation = !success, action = action
                    )
                }
            }
            result.onFailure { failure ->
                val receipt = privacySandbox.pendingHabitWrite()?.first
                    ?: return postError(failure.localizedMessage ?: "打卡未保存，请重试。")
                when (habitCommitted(receipt, reversing = false)) {
                    true -> Unit
                    false -> {
                        privacySandbox.discardPendingHabitWrite()
                        return postError("打卡未保存，请重试。")
                    }
                    null -> return postError("打卡结果尚未确认，请联网核对，勿重复打卡。")
                }
            }
            if (auditDate != null && action.alreadyRecorded) {
                privacySandbox.discardPendingHabitWrite()
                privacySandbox.setLastSleepAuditDate(auditDate)
                if (!automatic) postBanner("$auditDate 的早睡记录已结算，本次仅刷新报告。")
                return
            }
            val undo = action.receipt.copy(auditDate = auditDate)
            try {
                privacySandbox.appendHabitCheckIn(habit.id, now, undo)
            } catch (_: IOException) {
                if (report != null) return postError("早睡已记账，本机记录将在下次打开时恢复。")
                val reversed = writeHabitScore {
                    repository.applyRuleScoreChange(
                        profile, -undo.deltaApplied, "撤销保存失败的打卡：${habit.title}", "冲正原记录 ${undo.entryId}",
                        LedgerSourceModule.MANUAL_PLEDGE, spawnPhysicalDebtOnViolation = false, action = undo
                    )
                }
                if (reversed.isSuccess || habitCommitted(undo, reversing = true) == true) {
                    privacySandbox.discardPendingHabitWrite()
                    return postError("本机保存失败，已撤销记分。")
                }
                return postError("本机保存失败，撤销尚未确认。已保留打卡凭据，重新打开时将核对账本。")
            }
            val recovered = result.getOrDefault(false)
            if (recovered && !clearLocalSnap()) return
            if (automatic) return
            checkHabitCalibration(habit.copy(
                recentSuccesses = (undo.previousRecentSuccesses + if (success) 1 else 0).coerceAtMost(1000),
                recentFailures = (undo.previousRecentFailures + if (success) 0 else 1).coerceAtMost(1000)
            ))
            val message = report?.summary ?: if (success) {
                "「${habit.title}」打卡成功，规则分 +${undo.deltaApplied}" + if (recovered) "，已重回安全线并清除本地抓拍" else ""
            } else "已记账 ${undo.deltaApplied} 分（含 48 小时体能赎罪窗口）"
            postBanner(message, undo.takeIf { report == null })
        }
    }

    fun undoLastHabitAction(habitId: String? = null) {
        val last = habitActions.value.lastOrNull { habitId == null || it.habitId == habitId }
        val id = habitId ?: last?.habitId.orEmpty()
        val times = history.value[id].orEmpty()
        optimisticHabitWrite(id, if (last?.wasSuccess == false) times else times.dropLast(1)) {
            habitCheckInMutex.withLock {
                if (!reconcilePendingHabit()) return@optimisticHabitWrite
                val profile = currentProfileOrNull() ?: return@optimisticHabitWrite postError("档案尚未加载，请稍后重试。")
                val actions = privacySandbox.habitActions.first()
                val original = actions.lastOrNull { habitId == null || it.habitId == habitId } ?: run {
                    // 旧版只存日期。必须找到同日、同名且唯一的原账，不能按现在的奖励猜分数。
                    if (habitId == null) return@optimisticHabitWrite postError("没有可撤销的记录。")
                    val time = privacySandbox.observeHabitCheckInHistory(habitId).first().lastOrNull()
                        ?: return@optimisticHabitWrite postError("没有可撤销的记录。")
                    val habit = (habitsState.value as? DataState.Success)?.data?.find { it.id == habitId }
                        ?: return@optimisticHabitWrite postError("请等待习惯加载完成。")
                    if (habit.completionMode() != HabitCompletionMode.MANUAL)
                        return@optimisticHabitWrite postError("自动核验的记录不能撤销。")
                    val entries = repository.observeLedger(limit = null).catch {
                        postError("无法读取旧账本，请联网后重试。")
                    }.firstOrNull() ?: return@optimisticHabitWrite
                    val credit = entries.singleOrNull { entry ->
                        entry.reason == "契约守约打卡：${habit.title}" &&
                            entry.createdAt?.let { ledgerDay(it.toDate().time) } == ledgerDay(time) &&
                            entries.none { it.id == "undo_${entry.id}" }
                    } ?: return@optimisticHabitWrite postError("旧版只保存了打卡日期，未找到唯一对应的加分记录。")
                    val firstToday = credit.id.streakDay() != null
                    val earned = firstToday && profile.streakDays > 0 && profile.streakDays % 5 == 0
                    val prior = profile.copy(
                        ruleScore = credit.scoreBefore, petHealth = credit.scoreBefore.coerceAtMost(100),
                        streakDays = if (firstToday) (profile.streakDays - 1).coerceAtLeast(0) else profile.streakDays,
                        emberCount = if (earned) (profile.emberCount - 1).coerceAtLeast(0) else profile.emberCount
                    )
                    val action = HabitCheckIn(habit.id, time)
                    action.record(habit.copy(recentSuccesses = (habit.recentSuccesses - 1).coerceAtLeast(0)),
                        prior, credit.delta, credit.id, null)
                    action.receipt
                }
                if (original.wasSuccess && (habitsState.value as? DataState.Success)?.data
                        ?.find { it.id == original.habitId }?.completionMode() != HabitCompletionMode.MANUAL)
                    return@optimisticHabitWrite postError("仅支持撤销手动打卡和手动自报。")
                val next = if (original.streakEntryId == null) null else actions.getOrNull(actions.indexOf(original) + 1)
                val undo = original.copy(nextSameDay = next?.takeIf {
                    ledgerDay(it.checkinTimestampMs) == ledgerDay(original.checkinTimestampMs)
                })
                val reason = if (undo.wasSuccess) "撤销误打卡" else "撤销误记未完成"
                privacySandbox.savePendingHabitWrite(undo, reversing = true)
                val result = writeHabitScore {
                    repository.applyRuleScoreChange(
                        currentProfile = profile, delta = -undo.deltaApplied,
                        reason = "$reason：${undo.habitTitle}", evidenceSummary = "冲正原记录 ${undo.entryId}",
                        sourceModule = LedgerSourceModule.MANUAL_PLEDGE,
                        spawnPhysicalDebtOnViolation = false, action = undo
                    )
                }
                result.onFailure { failure ->
                    when (habitCommitted(undo, reversing = true)) {
                        true -> Unit
                        false -> {
                            privacySandbox.discardPendingHabitWrite()
                            return@optimisticHabitWrite postError(failure.localizedMessage ?: "撤销失败，请重试。")
                        }
                        null -> return@optimisticHabitWrite postError("撤销结果尚未确认，已保留原打卡，请联网核对。")
                    }
                }
                try {
                    privacySandbox.removeLastHabitCheckIn(undo.habitId, undo)
                } catch (_: IOException) {
                    return@optimisticHabitWrite postError("账本已冲正，本机记录清理失败，重新打开时将再次核对。")
                }
                if (result.getOrDefault(false) && !clearLocalSnap()) return@optimisticHabitWrite
                if (feedback.value.calibrationDialog?.first?.id == undo.habitId) dismissCalibrationDialog()
                postBanner("已撤销「${undo.habitTitle}」的记录")
            }
        }
    }

    fun checkHabitCalibration(updatedHabit: HabitRule) {
        val diagnosis = GoalCalibrationEngine.evaluateHabit(updatedHabit)
        if (diagnosis.action != CalibrationAction.NONE) {
            _feedback.update { it.copy(calibrationDialog = updatedHabit to diagnosis) }
        }
    }

    fun applyCalibrationCutScale(habit: HabitRule, newValue: Int) {
        viewModelScope.launch {
            repository.updateHabit(
                habit.id,
                mapOf(
                    "targetValue" to newValue.coerceAtLeast(1),
                    "targetDesc" to "目标已调整为 $newValue ${habit.unit}",
                    "recentFailures" to 0,
                    "recentSuccesses" to 0,
                    "calibrationStep" to (habit.calibrationStep + 1).coerceAtMost(20)
                )
            ).onSuccess {
                dismissCalibrationDialog()
                val action = if (newValue > habit.targetValue) "棘轮爬坡" else "减压校准"
                postBanner("已采纳$action，目标调整为 $newValue ${habit.unit}")
            }.onFailure { postError(it.localizedMessage ?: "保存目标调整失败") }
        }
    }

    fun applyCalibrationShiftBaseline(habit: HabitRule, newHour: Int, newMinute: Int) {
        viewModelScope.launch {
            repository.updateHabit(
                habit.id,
                mapOf(
                    "sleepCutoffHour" to newHour,
                    "sleepCutoffMinute" to newMinute,
                    "targetDesc" to "基线已平滑微调至 %02d:%02d".format(newHour, newMinute),
                    "recentFailures" to 0,
                    "calibrationStep" to (habit.calibrationStep + 1).coerceAtMost(20)
                )
            ).onSuccess {
                dismissCalibrationDialog()
                postBanner("已将入睡时间调整为 %02d:%02d。".format(newHour, newMinute))
            }.onFailure { postError("早睡时间调整失败，请重试。") }
        }
    }

    fun setHabitStatus(habit: HabitRule, status: HabitStatus) {
        submitOnce("habit:${habit.id}") {
            habitStatusMutex.withLock {
                if (status == HabitStatus.ACTIVE) {
                    val activeCount = activeHabitCount(habit.id) ?: return@submitOnce
                    if (activeCount >= 3) {
                        postError("防暴走初筛生效：同时最多保持 3 个活跃习惯，请先将其他习惯移入休眠态后再启用")
                        return@submitOnce
                    }
                }
                repository.updateHabit(habit.id, mapOf("status" to status.name))
                    .onSuccess {
                        if (status == HabitStatus.ACTIVE && habit.resolvedStatus() != HabitStatus.ACTIVE &&
                            !startHabitPeriod(habit)) return@onSuccess
                        dismissCalibrationDialog()
                        postBanner("契约「${habit.title}」状态已更新为 ${status.name}")
                    }.onFailure { postError(it.localizedMessage ?: "更新习惯状态失败") }
            }
        }
    }

    fun auditSpendingReceiptUri(uri: Uri, budgetYuan: Int, isPenaltyTransferCheck: Boolean) {
        val profile = currentProfileOrNull() ?: return postError("书院档案尚未加载，请稍后重试。")
        launchAi("正在核验账单或转账回执…") {
            val result = withPickedImage(uri) {
                aiService.verifySpendingReceiptImage(it, budgetYuan, isPenaltyTransferCheck)
            }
            if (!isPenaltyTransferCheck && result.verified && result.withinBudget != (result.extractedAmountYuan <= budgetYuan)) {
                postError("识别金额与预算判断不符，未计分。请核对截图后重试。")
                return@launchAi
            }
            _feedback.update { it.copy(lastReceiptAudit = result) }

            val delta = when {
                !result.verified -> 0
                isPenaltyTransferCheck -> if (result.withinBudget) 4 else 0
                result.withinBudget -> 3
                else -> -6
            }
            val now = System.currentTimeMillis()
            val goals = if (!isPenaltyTransferCheck && delta > 0)
                verifiedGoals(HabitCompletionMode.AUTO_SPENDING_BUDGET, now) else null
            val recovered = if (delta != 0) {
                val settle = saveAiResult {
                    repository.applyRuleScoreChange(
                        currentProfile = profile,
                        delta = delta,
                        reason = if (isPenaltyTransferCheck) "冷账户转账回执核验销账" else "消费预算截屏核验（¥${result.extractedAmountYuan}）",
                        evidenceSummary = goals?.let { result.verdictMessage.withHabitCheckIns(now, it) } ?: result.verdictMessage,
                        sourceModule = LedgerSourceModule.SPENDING_BUDGET,
                        updateStreak = true,
                        succeededStreak = delta > 0,
                        spawnPhysicalDebtOnViolation = delta < 0
                    )
                }
                settle.getOrElse {
                    postError("回执已核验，规则分未能入账，请核对账本。")
                    return@launchAi
                }
            } else false
            if (goals != null) {
                creditVerifiedHabits(goals, now, "预算控制", result.verdictMessage, recovered)
            } else if (!recovered || clearLocalSnap()) postBanner(result.verdictMessage)
        }
    }

    fun createDelayedReviewCheckIn(
        topic: String,
        question: String,
        expectedConcept: String,
        fullPoints: Int = 6,
        delayHours: Int = 0,
        writeAlarm: Boolean = false
    ) {
        val profile = currentProfileOrNull() ?: return postError("书院档案尚未加载，请稍后重试。")
        if (topic.isBlank() || question.isBlank()) {
            postError("请填写复查主题与抽查问题")
            return
        }
        val half = (fullPoints / 2).coerceIn(1, 50)
        submitOnce("newReview") {
            val item = DelayedReviewItem(
                topic = topic.trim().take(160),
                promptQuestion = question.trim().take(800),
                expectedConcept = expectedConcept.trim().take(800),
                provisionalPoints = half,
                unlockEpochMs = System.currentTimeMillis() + delayHours.coerceAtLeast(0) * 3_600_000L,
                status = if (delayHours > 0) ReviewStatus.WAITING.name else ReviewStatus.READY.name
            )
            val review = NewReview(item)
            repository.applyRuleScoreChange(
                currentProfile = profile,
                delta = half,
                reason = "延迟复查暂定 50% 分：$topic",
                evidenceSummary = "已入账 +$half 暂定分，完成 30 秒微抽查后转正剩余 +$half 分。",
                sourceModule = LedgerSourceModule.DELAYED_REVIEW,
                provisional = true,
                action = review
            ).onSuccess { recovered ->
                if (recovered && !clearLocalSnap()) return@submitOnce
                val schedule = if (delayHours > 0) "$delayHours 小时后解锁" else "可立即自测"
                val alarm = if (delayHours > 0) {
                    ReminderScheduler(appContext).reviewSaved(review.savedId, item.unlockEpochMs, writeAlarm)
                } else ""
                postBanner("已记 50% 暂定分（+$half），$schedule。$alarm")
            }.onFailure { postError("复查题和暂定分未能保存，请重试。") }
        }
    }

    fun submitDelayedReviewResponse(item: DelayedReviewItem, userResponse: String, timedOut: Boolean = false) {
        val profile = currentProfileOrNull() ?: return postError("书院档案尚未加载，请稍后重试。")
        if (item.resolvedStatus() !in setOf(ReviewStatus.READY, ReviewStatus.WAITING) ||
            item.unlockEpochMs > System.currentTimeMillis()) {
            postError("抽查尚未解锁或已经结算。")
            return
        }
        if (userResponse.trim().length < 4) {
            postError("请认真作答后再提交核验")
            return
        }
        launchAi("正在批改 30 秒微抽查…") {
            val grade = aiService.gradeDelayedReview(
                topic = item.topic,
                promptQuestion = item.promptQuestion,
                expectedConcept = item.expectedConcept,
                userResponse = userResponse.trim()
            )
            val newStatus = if (grade.passed) ReviewStatus.PASSED else ReviewStatus.FAILED
            val delta = if (grade.passed) item.provisionalPoints else -item.provisionalPoints
            val now = System.currentTimeMillis()
            val goals = if (grade.passed) verifiedGoals(HabitCompletionMode.AUTO_DELAYED_REVIEW, now) else emptyList()
            val evidence = if (timedOut) "超过 30 秒快答窗口后提交 · ${grade.feedback}" else grade.feedback
            val res = saveAiResult {
                repository.applyRuleScoreChange(
                    currentProfile = profile,
                    delta = delta,
                    reason = if (grade.passed) "延迟微抽查通过转正：${item.topic}" else "延迟微抽查未通过撤回：${item.topic}",
                    evidenceSummary = if (grade.passed) evidence.withHabitCheckIns(now, goals) else evidence,
                    sourceModule = LedgerSourceModule.DELAYED_REVIEW,
                    updateStreak = true,
                    succeededStreak = grade.passed,
                    action = GradedReview(item.id, newStatus, userResponse.trim(), grade.feedback)
                )
            }
            val recovered = res.getOrElse {
                postError("抽查结果和规则分未能保存，请核对记录。")
                return@launchAi
            }
            if (grade.passed) creditVerifiedHabits(goals, now, "记忆抽查",
                "微抽查通过！剩余 +${item.provisionalPoints} 分已转正：${grade.feedback}", recovered)
            else if (!recovered || clearLocalSnap()) postBanner("抽查未通过（-${item.provisionalPoints}）：${grade.feedback}")
        }
    }

    fun createPhysicalDebt(exerciseType: ExerciseType, amount: Int) {
        if (amount !in 1..500) {
            postError("体能债数量应在 1 到 500 之间。")
            return
        }
        val debt = PhysicalDebt(
            exerciseType = exerciseType.name,
            baseAmount = amount,
            reason = "主动记入的体能债",
            dueEpochMs = System.currentTimeMillis() + 48L * 3_600_000L
        )
        submitOnce("newDebt") {
            repository.createDebt(debt)
                .onSuccess { postBanner("体能债已记入，48 小时内免息。") }
                .onFailure { postError(it.localizedMessage ?: "体能债保存失败") }
        }
    }

    fun logPhysicalDebtProgress(debt: PhysicalDebt, increment: Int) {
        val profile = currentProfileOrNull() ?: return postError("书院档案尚未加载，请稍后重试。")
        if (increment <= 0 || debt.resolvedStatus() != DebtStatus.PENDING) return
        submitOnce("debt:${debt.id}") {
            val required = debt.totalRequired()
            val updated = (debt.completedAmount.toLong() + increment).coerceAtMost(required.toLong()).toInt()
            if (updated < required) {
                repository.updateDebt(debt.id, updated, DebtStatus.PENDING)
                    .onSuccess { postBanner("还债进度：$updated / $required") }
                    .onFailure { postError(it.localizedMessage ?: "更新体能还债失败") }
                return@submitOnce
            }
            repository.applyRuleScoreChange(
                currentProfile = profile,
                delta = 5,
                reason = "体能还债赎罪清零：${debt.reason.take(40)}",
                evidenceSummary = "已完成 $required 单位 ${debt.exerciseType}，戴罪立功 +5 分！",
                sourceModule = LedgerSourceModule.PHYSICAL_DEBT,
                updateStreak = true,
                action = DebtRedemption(debt.id, updated)
            ).onSuccess { recovered ->
                if (recovered) {
                    if (clearLocalSnap()) postBanner("体能还债完成且规则分恢复！阴暗潮湿态已驱散！")
                } else {
                    postBanner("体能还债清零！戴罪立功规则分 +5！")
                }
            }.onFailure { postError(it.localizedMessage ?: "还债和记分未能保存，请核对记录。") }
        }
    }

    fun launchReforgeFromCard(card: CrystallizationCard) {
        // 冒号不属于合法的线索文档编号，重炼只引用原卡，不会给模型提供原卡表述。
        startSocraticSession(
            domain = card.domain,
            promptTitle = "【变式重炼】${card.title.removePrefix("【变式重炼】")}".take(200),
            track = DifficultyTrack.REGULAR,
            linkedClueId = CARD_LINK + card.id
        )
    }

    companion object {
        internal fun focusMinutes(elapsedFocusSeconds: Int, fallbackTrack: DifficultyTrack? = null): Int = when {
            elapsedFocusSeconds > 0 -> ((elapsedFocusSeconds + 59L) / 60).coerceIn(1, 600).toInt()
            fallbackTrack == DifficultyTrack.REGULAR -> 15
            fallbackTrack == DifficultyTrack.BASELINE -> 5
            else -> 0
        }

        fun factory(
            appContext: Context,
            displayName: String?,
            ownerId: String?
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val app = appContext.applicationContext
                    val dataSource: QiFeiDataSource = if (ownerId == null) {
                        LocalGuestQiFeiRepository(app)
                    } else {
                        QiFeiRepository(app, ownerId)
                    }
                    return QiFeiViewModel(
                        appContext = app,
                        displayName = displayName,
                        repository = dataSource,
                        privacySandbox = LocalPrivacySandbox(app, ownerId)
                    ) as T
                }
            }
    }
}
