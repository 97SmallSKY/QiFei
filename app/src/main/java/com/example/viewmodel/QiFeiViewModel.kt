package com.example.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.DampAmbientAudioPlayer
import com.example.data.EarlySleepAuditReport
import com.example.data.EarlySleepBacktrackVerifier
import com.example.data.IngestedClueResult
import com.example.data.LocalGuestQiFeiRepository
import com.example.data.LocalPrivacySandbox
import com.example.data.QiFeiDataSource
import com.example.data.QiFeiRepository
import com.example.data.ReceiptAuditResult
import com.example.data.SocraticAiService
import com.example.data.WebPageExtractor
import com.example.data.decodeScaledBitmapFromUri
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
import com.example.domain.HabitModuleType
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
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.IOException
import java.security.GeneralSecurityException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "QiFeiViewModel"

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Success<T>(val data: T) : DataState<T>
    data class Error(val message: String) : DataState<Nothing>
}

data class TransientUiFeedback(
    val aiBusy: Boolean = false,
    val busyMessage: String = "",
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
    private val aiService: SocraticAiService = SocraticAiService(),
    val privacySandbox: LocalPrivacySandbox = LocalPrivacySandbox(appContext)
) : ViewModel() {

    private val audioPlayer = DampAmbientAudioPlayer()
    private val snapIo = Dispatchers.IO.limitedParallelism(1)
    private val habitCheckInMutex = Mutex()

    private val _feedback = MutableStateFlow(TransientUiFeedback())
    val feedback: StateFlow<TransientUiFeedback> = _feedback.asStateFlow()

    val dripSoundMuted: StateFlow<Boolean> = privacySandbox.observeDripMuted()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), false)

    val profileState: StateFlow<DataState<UserProfile?>> =
        repository.observeProfile().asUiState("加载书院档案失败")

    val habitsState: StateFlow<DataState<List<HabitRule>>> =
        repository.observeHabits().asUiState("加载习惯契约失败")

    val ledgerState: StateFlow<DataState<List<ScoreLedgerEntry>>> =
        repository.observeLedger().asUiState("加载规则分账本失败")

    val sessionsState: StateFlow<DataState<List<SocraticSession>>> =
        repository.observeSessions().asUiState("加载闭关记录失败")

    val cardsState: StateFlow<DataState<List<CrystallizationCard>>> =
        repository.observeCards().asUiState("加载认知结晶卡失败")

    val cluesState: StateFlow<DataState<List<MultimodalClue>>> =
        repository.observeClues().asUiState("加载多模态线索库失败")

    val debtsState: StateFlow<DataState<List<PhysicalDebt>>> =
        repository.observeDebts().asUiState("加载体能债务失败")

    val reviewsState: StateFlow<DataState<List<DelayedReviewItem>>> =
        repository.observeReviews().asUiState("加载延迟复查队列失败")

    init {
        viewModelScope.launch {
            if (repository is QiFeiRepository) {
                val localGuest = LocalGuestQiFeiRepository(appContext)
                val snapshot = try {
                    localGuest.loadSnapshotForMigration()
                } catch (_: IOException) {
                    postError("未能读取游客记录，已保留本地文件。")
                    null
                }
                if (snapshot != null && snapshot.hasMeaningfulProgress()) {
                    repository.importGuestSnapshot(snapshot, displayName)
                        .onSuccess { count ->
                            if (!localGuest.clearLocalGuestFile()) {
                                postError("云端已同步，本机游客文件未能删除。")
                            } else if (count > 0) {
                                postBanner("已将本地游客模式的 $count 条书院记录自动同步至 Google 云端！")
                            }
                        }
                        .onFailure { e ->
                            Log.w(TAG, "Guest migration skipped: ${e.message}")
                            postError("游客记录同步未完成，本机记录已保留，下次登录时重试。")
                        }
                }
            }
            val res = repository.ensureUserProfileInitialized(displayName)
            res.onFailure { e ->
                postError(e.localizedMessage ?: "初始化书院档案失败")
            }
        }
        viewModelScope.launch {
            profileState.collect { state ->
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
        _feedback.update { it.copy(bannerMessage = null, errorMessage = null) }
    }

    fun dismissCircuitBreaker() {
        _feedback.update { it.copy(circuitBreakerDialog = null) }
    }

    fun dismissCalibrationDialog() {
        _feedback.update { it.copy(calibrationDialog = null) }
    }

    private fun postBanner(msg: String) {
        _feedback.update { it.copy(bannerMessage = msg, errorMessage = null) }
    }

    private fun postError(msg: String) {
        _feedback.update { it.copy(errorMessage = msg, bannerMessage = null) }
    }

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
                postBanner("已将阴暗态背景定格于本地私密沙盒（永不上传，达标即毁）")
            } catch (e: GeneralSecurityException) {
                postError("本地抓拍加密失败，未保存照片。")
            } catch (e: IOException) {
                postError("本地定格保存失败：${e.localizedMessage}")
            } finally {
                bitmap.recycle()
            }
        }
    }

    private suspend fun clearLocalSnap(): Boolean {
        val deleted = withContext(snapIo) { privacySandbox.destroyLocalSnap() }
        if (!deleted) postError("本地抓拍清理失败，请检查设备存储。")
        return deleted
    }

    fun toggleBackgroundPolicy() {
        val profile = currentProfileOrNull() ?: return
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
        val profile = currentProfileOrNull() ?: return
        val next = if (profile.resolvedMentorStyle() == MentorStyle.STRICT_MASTER) {
            MentorStyle.PEER_COMPANION
        } else {
            MentorStyle.STRICT_MASTER
        }
        viewModelScope.launch {
            repository.updateMentorStyle(next)
                .onSuccess {
                    postBanner(
                        if (next == MentorStyle.STRICT_MASTER) "已切换至【严师模式】：严查逻辑漏洞"
                        else "已切换至【同窗模式】：温和共情启发"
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
            postError("请先立定今日挑战题目")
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
        viewModelScope.launch {
            repository.createSession(session)
                .onSuccess { postBanner("已进入闭关态（LOCKED）：请先在草稿板独立推演") }
                .onFailure { postError(it.localizedMessage ?: "创建闭关失败") }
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
            ).onFailure { postError("推演草稿保存失败，请重试。") }
        }
    }

    fun saveFeynmanDraft(session: SocraticSession, feynmanText: String) {
        if (session.id.isBlank() || session.resolvedState() != SocraticState.FEYNMAN_POLISH) return
        viewModelScope.launch {
            repository.updateSession(session.id, mapOf("feynmanDraft" to feynmanText.take(4000)))
                .onFailure { postError("费曼草稿保存失败，请重试。") }
        }
    }

    fun requestNextSocraticHint(
        session: SocraticSession,
        draftText: String,
        stuckPoint: String,
        linkedClue: MultimodalClue?,
        overdraftPlankCompleted: Boolean = false
    ) {
        if (feedback.value.aiBusy) return
        val currentState = session.resolvedState()
        if (!SocraticStateEngine.canRequestHint(currentState)) {
            postBanner("当前状态已解锁全部提示，请整理思路进入「助发打磨」")
            return
        }
        val preCheck = SocraticStateEngine.preCheckDraftEffort(draftText, stuckPoint, session.resolvedTrack())
        if (preCheck is EffortGateResult.RejectedLocally) {
            postError(preCheck.gentleFeedback)
            return
        }

        val targetHintLevel = SocraticStateEngine.nextHintState(currentState)
        val profile = currentProfileOrNull()
        val mentorStyle = profile?.resolvedMentorStyle() ?: session.resolvedMentorStyle()

        // Firestore publishes local writes immediately but can wait for server acknowledgement while offline.
        suspend fun writeAssessment(fields: Map<String, Any>): Result<Unit> =
            withTimeoutOrNull(10_000L) { repository.updateSession(session.id, fields) }
                ?: Result.failure(IOException("闭关进度同步超时，请检查网络后重试。"))

        viewModelScope.launch {
            _feedback.update { it.copy(aiBusy = true, busyMessage = "正在评估思考诚意并构造 ${targetHintLevel.name} 最小启发…") }
            var restoreState = true
            try {
                writeAssessment(
                    mapOf(
                        "state" to SocraticState.ASSESSING_EFFORT.name,
                        "draftText" to draftText.take(4000),
                        "stuckPoint" to stuckPoint.take(1000)
                    )
                ).getOrThrow()
                val res = aiService.assessEffortAndGenerateHint(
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
                                circuitBreakerDialog = "检测到同阶反复受挫或情绪焦躁（${res.feedback}）。建议深呼吸暂歇 3 分钟，或点击「平滑降级为保底轨」先保住火种。"
                            )
                        }
                    } else {
                        postError("诚意度未通过：${res.feedback}")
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
                        "（${plank}已标记为未熟之果，$days 天后变式重炼）"
                    } else ""
                    postBanner("已解锁 ${targetHintLevel.name}！${res.feedback}$extraNote")

                    if (res.frustrationDetected) {
                        _feedback.update {
                            it.copy(circuitBreakerDialog = "感受到你有些焦躁了，先喝口水放松 2 分钟，需要的话可以平滑降级到保底轨。")
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.e(TAG, "AI effort assessment timed out", e)
                postError("启发引擎响应超时，请稍后重试。")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI effort assessment failed", e)
                postError(e.localizedMessage ?: "启发评估失败，请检查网络连接。")
            } finally {
                if (restoreState) {
                    withContext(NonCancellable) {
                        writeAssessment(mapOf("state" to currentState.name))
                            .onFailure { postError("评估已中断，原进度未收到同步确认，请检查网络后重试。") }
                    }
                }
                _feedback.update { it.copy(aiBusy = false, busyMessage = "") }
            }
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
                postBanner("已平滑降级为「保底轨」（3–5 分钟微思考），稳住心态继续！")
            }.onFailure { postError(it.localizedMessage ?: "降级失败") }
        }
    }

    fun enterFeynmanPolish(session: SocraticSession, draftText: String, stuckPoint: String) {
        if (feedback.value.aiBusy || session.resolvedState() !in setOf(
                SocraticState.LOCKED, SocraticState.HINT_L1, SocraticState.HINT_L2, SocraticState.HINT_L3
            )) return
        if (draftText.trim().length < 8 || SocraticStateEngine.effortDraftProgress(
                draftText, stuckPoint, session.resolvedTrack()).isPerfunctory) {
            postError("进入助发区前，请先在草稿板留下你的推演痕迹。")
            return
        }
        viewModelScope.launch {
            repository.updateSession(
                session.id,
                mapOf(
                    "draftText" to draftText.take(4000),
                    "stuckPoint" to stuckPoint.take(1000),
                    "state" to SocraticState.FEYNMAN_POLISH.name
                )
            ).onSuccess {
                postBanner("已进入「破悱而发 · 助发区」，请用自己的话（文字或录音）复述收获。")
            }.onFailure { postError(it.localizedMessage ?: "切换助发区失败") }
        }
    }

    fun abandonSocraticSession(session: SocraticSession, elapsedFocusSeconds: Int = 0) {
        if (session.resolvedState() == SocraticState.COMPLETED || feedback.value.aiBusy) return
        val profile = currentProfileOrNull() ?: return postError("书院档案还未加载，请稍后再退堂。")
        val minutes = focusMinutes(elapsedFocusSeconds)
        viewModelScope.launch {
            repository.updateSession(
                session.id,
                mapOf(
                    "state" to SocraticState.COMPLETED.name,
                    "unripeFruit" to true,
                    "durationMinutes" to minutes
                )
            ).getOrElse {
                postError("退堂未能保存，本次未扣分。")
                return@launch
            }
            repository.applyRuleScoreChange(
                currentProfile = profile,
                delta = -3,
                reason = "主动退堂：${session.promptTitle.take(40)}",
                evidenceSummary = "本题专注 $minutes 分钟，未生成结晶卡。",
                sourceModule = LedgerSourceModule.SOCRATIC,
                addedThinkMinutes = minutes
            ).onSuccess {
                postBanner("已退堂，规则分 −3。本题记为未熟之果。")
            }.onFailure {
                postError("本题已退堂，但规则分与思考时长未能入账。")
            }
        }
    }

    fun submitFeynmanArticulation(
        session: SocraticSession,
        feynmanText: String,
        audioBytes: ByteArray? = null,
        elapsedFocusSeconds: Int = 0
    ) {
        if (feedback.value.aiBusy || session.resolvedState() != SocraticState.FEYNMAN_POLISH) return
        if (feynmanText.trim().length < 10 && audioBytes == null) {
            postError("请至少输入 10 字费曼复述，或录制一段口述思考。")
            return
        }
        val profile = currentProfileOrNull() ?: return
        viewModelScope.launch {
            _feedback.update { it.copy(aiBusy = true, busyMessage = "正在捕捉表述中的含糊与跳跃并打磨结晶…") }
            try {
                val res = aiService.evaluateFeynmanArticulation(
                    promptTitle = session.promptTitle,
                    originalStuckPoint = session.stuckPoint.ifBlank { session.draftText.take(200) },
                    feynmanDraft = feynmanText.ifBlank { "（已提交语音口述复述）" },
                    mentorStyle = profile.resolvedMentorStyle(),
                    audioBytes = audioBytes
                )
                if (!res.clearEnough) {
                    repository.updateSession(
                        session.id,
                        mapOf(
                            "feynmanDraft" to feynmanText.take(4000),
                            "feynmanProbe" to res.probeQuestion.take(1500)
                        )
                    )
                    postBanner("AI 捕捉到一处含糊点，请补充回应后即可凝结结晶卡！")
                } else {
                    val thinkMins = focusMinutes(elapsedFocusSeconds, session.resolvedTrack())
                    val card = CrystallizationCard(
                        domain = session.domain,
                        title = session.promptTitle,
                        originalStuckPoint = session.stuckPoint.ifBlank { session.draftText.take(220) }.ifBlank { "初始盲区" },
                        ahaMoment = res.ahaMoment.ifBlank { "厘清关键逻辑链条" },
                        finalArticulation = res.polishedArticulation.ifBlank { feynmanText },
                        tomorrowTeaser = res.tomorrowTeaser.ifBlank { "明天试着用反例检验这个结论的边界条件。" },
                        unripeFruit = session.unripeFruit,
                        nextReforgeEpochMs = session.nextReforgeEpochMs
                    )
                    repository.updateSession(
                        session.id,
                        mapOf(
                            "state" to SocraticState.COMPLETED.name,
                            "feynmanDraft" to feynmanText.take(4000),
                            "feynmanProbe" to res.probeQuestion.take(1500),
                            "durationMinutes" to thinkMins
                        )
                    ).getOrThrow()
                    repository.createCard(card).getOrThrow()
                    session.reforgeId?.let { sourceId ->
                        val source = repository.observeCards().first().find { it.id == sourceId }
                        if (source != null) {
                            repository.updateCard(source.id, mapOf(
                                "unripeFruit" to false,
                                "nextReforgeEpochMs" to 0L,
                                "reforgedCount" to (source.reforgedCount + 1).coerceAtMost(50)
                            )).getOrThrow()
                        }
                    }
                    val scoreRes = repository.applyRuleScoreChange(
                        currentProfile = profile,
                        delta = 5,
                        reason = "完成「启悱」闭关结晶：${session.promptTitle.take(40)}",
                        evidenceSummary = "费曼复述通过，累计专注 +${thinkMins} 分钟",
                        sourceModule = LedgerSourceModule.SOCRATIC,
                        addedThinkMinutes = thinkMins,
                        addedEpiphanies = 1,
                        updateStreak = true,
                        succeededStreak = true
                    )
                    scoreRes.onFailure { postError("已生成结晶卡，但本次规则分与思考时长未能入账。") }
                    scoreRes.onSuccess { shouldDestroySnap ->
                        if (shouldDestroySnap) {
                            if (clearLocalSnap()) postBanner("规则分重回安全线！霉斑已驱散，本地抓拍已清除！")
                        } else {
                            postBanner("结晶蓄火成功！规则分 +5，已生成个人认知结晶卡与明日引子。")
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                postError("费曼打磨超时，请重试。")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Feynman polish failed", e)
                postError(e.localizedMessage ?: "费曼打磨失败")
            } finally {
                _feedback.update { it.copy(aiBusy = false, busyMessage = "") }
            }
        }
    }

    // ==================== 2. MULTIMODAL INGESTION PIPELINE ====================

    fun ingestMultimodal(
        sourceType: MultimodalSourceType,
        rawInput: String,
        anchorHint: String,
        audioBytes: ByteArray? = null
    ) {
        if (rawInput.isBlank() && audioBytes == null) {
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
        if (feedback.value.aiBusy) return
        viewModelScope.launch {
            _feedback.update { it.copy(aiBusy = true, busyMessage = "正在提炼问题与三阶线索…") }
            try {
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
                repository.createClue(clue)
                    .onSuccess { postBanner("已摄入私有线索库（闭关期锁定），点击即可发起闭关挑战！") }
                    .onFailure { postError(it.localizedMessage ?: "保存线索失败") }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                postError("多模态转化超时，请缩短片段重试。")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Multimodal ingestion failed: ${e.javaClass.simpleName}")
                postError(when (e) {
                    is IllegalArgumentException, is IllegalStateException, is IOException -> e.message ?: "摄入失败，请重试。"
                    else -> "素材转化失败，请检查网络或更换素材重试。"
                })
            } finally {
                _feedback.update { it.copy(aiBusy = false, busyMessage = "") }
            }
        }
    }

    fun deleteClue(clueId: String) {
        viewModelScope.launch {
            repository.deleteClue(clueId)
                .onFailure { postError(it.localizedMessage ?: "删除线索失败") }
        }
    }

    // ==================== 3. LAYER 1 RULES, VERIFIERS & CALIBRATION ====================

    fun createHabitRule(
        title: String,
        domain: String,
        moduleType: HabitModuleType,
        targetDesc: String,
        targetValue: Int,
        unit: String,
        penaltyPoints: Int,
        sleepCutoffHour: Int,
        sleepCutoffMinute: Int,
        forceBenchPool: Boolean = false
    ) {
        val rule = HabitRule(
            title = title.trim(),
            domain = domain.ifBlank { "自律契约" },
            moduleType = moduleType.name,
            targetDesc = targetDesc.ifBlank { "每日守约 $targetValue $unit" },
            targetValue = targetValue.coerceIn(1, 100000),
            unit = unit.ifBlank { "次" },
            penaltyPoints = penaltyPoints.coerceIn(1, 30),
            rewardPoints = penaltyPoints.coerceIn(1, 30),
            sleepCutoffHour = sleepCutoffHour.coerceIn(0, 23),
            sleepCutoffMinute = sleepCutoffMinute.coerceIn(0, 59)
        )
        viewModelScope.launch {
            val current = habitsState.first { it !is DataState.Loading }
            if (current !is DataState.Success) {
                postError("无法读取活跃习惯数量，请稍后再创建。")
                return@launch
            }
            val activeCount = current.data.count { it.resolvedStatus() == HabitStatus.ACTIVE }
            val status = if (forceBenchPool || activeCount >= 3) HabitStatus.BENCH_POOL else HabitStatus.ACTIVE
            repository.createHabit(rule.copy(status = status.name))
                .onSuccess {
                    if (status == HabitStatus.BENCH_POOL) {
                        postBanner("防暴走初筛生效：已有 $activeCount 个活跃习惯，新契约已放入「候补池」！")
                    } else {
                        postBanner("已签下新契约：${rule.title}")
                    }
                }
                .onFailure { postError(it.localizedMessage ?: "创建契约失败") }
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
        sleepCutoffMinute: Int
    ) {
        val name = title.trim()
        val description = targetDesc.trim()
        val measure = unit.trim()
        val error = when {
            name.length !in 1..80 -> "契约名称请填写 1 到 80 个字"
            description.length !in 1..120 -> "目标说明请填写 1 到 120 个字"
            targetValue !in 1..100000 -> "目标值应在 1 到 100000 之间"
            measure.length !in 1..20 -> "单位请填写 1 到 20 个字"
            penaltyPoints !in 1..50 -> "违约扣分应在 1 到 50 之间"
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
                    "sleepCutoffHour" to sleepCutoffHour,
                    "sleepCutoffMinute" to sleepCutoffMinute
                )
            ).onSuccess { postBanner("已更新契约「$name」") }
                .onFailure { postError(it.localizedMessage ?: "更新契约失败") }
        }
    }

    fun deleteHabitRule(habitId: String) {
        viewModelScope.launch {
            repository.deleteHabit(habitId)
                .onSuccess { postBanner("已删除契约，历史账本保留。") }
                .onFailure { postError(it.localizedMessage ?: "删除契约失败") }
        }
    }

    private fun habitDateKey(date: Date = Date()): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)

    fun recordHabitSuccess(habit: HabitRule) {
        if (habit.resolvedStatus() != HabitStatus.ACTIVE) {
            postError("请先启用契约「${habit.title}」再打卡。")
            return
        }
        viewModelScope.launch {
            // 快速连点与早睡回溯共用同一段结算，后一笔读取前一笔保存的日期。
            habitCheckInMutex.withLock {
                val today = habitDateKey()
                if (privacySandbox.getHabitSuccessDate(habit.id) == today) {
                    postBanner("今日已完成「${habit.title}」守约打卡，明天继续保持！")
                    return@launch
                }
                val profile = currentProfileOrNull() ?: return@launch
                val updated = habit.copy(recentSuccesses = (habit.recentSuccesses + 1).coerceAtMost(1000))
                val source = when (habit.resolvedModuleType()) {
                    HabitModuleType.EARLY_SLEEP -> LedgerSourceModule.EARLY_SLEEP
                    HabitModuleType.DELAYED_REVIEW -> LedgerSourceModule.DELAYED_REVIEW
                    HabitModuleType.PHYSICAL_DEBT -> LedgerSourceModule.PHYSICAL_DEBT
                    HabitModuleType.SPENDING_BUDGET -> LedgerSourceModule.SPENDING_BUDGET
                    HabitModuleType.DEEP_THINKING -> LedgerSourceModule.SOCRATIC
                }
                val recovered = repository.applyRuleScoreChange(
                    currentProfile = profile,
                    delta = habit.rewardPoints,
                    reason = "契约守约打卡：${habit.title}",
                    evidenceSummary = "$today 主动确认完成 ${habit.targetValue} ${habit.unit} · ${habit.targetDesc}",
                    sourceModule = source,
                    updateStreak = true,
                    succeededStreak = true,
                    successfulHabit = updated
                ).getOrElse {
                    postError(it.localizedMessage ?: "守约打卡失败，请重试。")
                    return@launch
                }
                privacySandbox.markHabitSuccessToday(habit.id, today)
                val cleared = !recovered || clearLocalSnap()
                checkHabitCalibration(updated)
                if (cleared) {
                    val message = if (recovered) "，已重回安全线并清除本地抓拍" else ""
                    postBanner("「${habit.title}」守约成功，规则分 +${habit.rewardPoints}$message！")
                }
            }
        }
    }

    fun runEarlySleepBacktrack(habit: HabitRule) {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                EarlySleepBacktrackVerifier.auditLastNightSleep(
                    context = appContext,
                    cutoffHour = habit.sleepCutoffHour,
                    cutoffMinute = habit.sleepCutoffMinute,
                    maxAllowedMinutes = habit.targetValue.coerceIn(1, 30)
                )
            }
            _feedback.update { it.copy(lastSleepAudit = report) }
            val windowEnd = report.windowEndMs
            if (windowEnd == null) {
                postError(report.summary)
                return@launch
            }

            // 06:30 前回溯的是昨天的窗口，窗口日期和今天领取守约奖励的日期分开记。
            val auditDate = habitDateKey(Date(windowEnd))
            habitCheckInMutex.withLock {
                val today = habitDateKey()
                if (privacySandbox.lastSleepAuditDate.first() == auditDate ||
                    (!report.violated && privacySandbox.getHabitSuccessDate(habit.id).orEmpty() >= auditDate)
                ) {
                    postBanner("${auditDate} 清晨的早睡回溯已结算，本次仅刷新报告，不重复计分、调整连胜或生成债务。")
                    return@launch
                }
                val profile = currentProfileOrNull() ?: return@launch
                val updated = if (report.violated) {
                    habit.copy(recentFailures = habit.recentFailures + 1)
                } else {
                    habit.copy(recentSuccesses = (habit.recentSuccesses + 1).coerceAtMost(1000))
                }
                val destroyed = repository.applyRuleScoreChange(
                    currentProfile = profile,
                    delta = if (report.violated) -habit.penaltyPoints else habit.rewardPoints,
                    reason = if (report.violated) "早睡回溯违约：${habit.title}" else "早睡回溯守约：${habit.title}",
                    evidenceSummary = report.summary,
                    sourceModule = LedgerSourceModule.EARLY_SLEEP,
                    updateStreak = true,
                    succeededStreak = !report.violated,
                    spawnPhysicalDebtOnViolation = report.violated,
                    successfulHabit = updated.takeUnless { report.violated }
                ).getOrElse {
                    postError(it.localizedMessage ?: "结算早睡记录失败")
                    return@launch
                }
                privacySandbox.setLastSleepAuditDate(auditDate)
                if (report.violated) {
                    repository.updateHabit(habit.id, mapOf("recentFailures" to updated.recentFailures))
                        .onFailure {
                            postError("早睡回溯已结算，习惯统计保存失败。")
                            return@launch
                        }
                } else {
                    privacySandbox.markHabitSuccessToday(habit.id, today)
                }
                checkHabitCalibration(updated)
                if (!destroyed || clearLocalSnap()) postBanner(report.summary)
            }
        }
    }

    fun recordHonestSlip(habit: HabitRule) {
        val profile = currentProfileOrNull() ?: return
        viewModelScope.launch {
            val nextFailures = habit.recentFailures + 1
            repository.updateHabit(habit.id, mapOf("recentFailures" to nextFailures))
            repository.applyRuleScoreChange(
                currentProfile = profile,
                delta = -habit.penaltyPoints,
                reason = "契约违约自报：${habit.title}",
                evidenceSummary = "主动诚实记录违约，扣除 ${habit.penaltyPoints} 分并生成 20 个深蹲赎罪债。",
                sourceModule = LedgerSourceModule.MANUAL_PLEDGE,
                updateStreak = true,
                succeededStreak = false,
                spawnPhysicalDebtOnViolation = true
            ).onSuccess {
                postBanner("已记账 -${habit.penaltyPoints} 分（含 48 小时体能赎罪窗口）")
                checkHabitCalibration(habit.copy(recentFailures = nextFailures))
            }.onFailure { postError(it.localizedMessage ?: "记账失败") }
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
                    "targetDesc" to "已动态校准为每日 $newValue ${habit.unit}",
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
                postBanner("已挪动基线至 %02d:%02d，循序渐进！".format(newHour, newMinute))
            }
        }
    }

    fun setHabitStatus(habit: HabitRule, status: HabitStatus) {
        viewModelScope.launch {
            if (status == HabitStatus.ACTIVE) {
                val current = habitsState.first { it !is DataState.Loading }
                if (current !is DataState.Success) {
                    postError("无法读取活跃习惯数量，请稍后再启用。")
                    return@launch
                }
                val activeCount = current.data.count {
                    it.id != habit.id && it.resolvedStatus() == HabitStatus.ACTIVE
                }
                if (activeCount >= 3) {
                    postError("防暴走初筛生效：同时最多保持 3 个活跃习惯，请先将其他习惯移入休眠态后再启用")
                    return@launch
                }
            }
            repository.updateHabit(habit.id, mapOf("status" to status.name))
                .onSuccess {
                    dismissCalibrationDialog()
                    postBanner("契约「${habit.title}」状态已更新为 ${status.name}")
                }.onFailure { postError(it.localizedMessage ?: "更新习惯状态失败") }
        }
    }

    fun auditSpendingReceiptUri(uri: Uri, budgetYuan: Int, isPenaltyTransferCheck: Boolean) {
        val profile = currentProfileOrNull() ?: return
        viewModelScope.launch {
            _feedback.update { it.copy(aiBusy = true, busyMessage = "正在通过多模态视觉核验账单/转账回执…") }
            try {
                val result = withPickedImage(uri) {
                    aiService.verifySpendingReceiptImage(it, budgetYuan, isPenaltyTransferCheck)
                }
                _feedback.update { it.copy(lastReceiptAudit = result) }

                val delta = when {
                    !result.verified -> 0
                    isPenaltyTransferCheck -> 4
                    result.withinBudget -> 3
                    else -> -6
                }
                if (delta != 0) {
                    val settle = repository.applyRuleScoreChange(
                        currentProfile = profile,
                        delta = delta,
                        reason = if (isPenaltyTransferCheck) "冷账户转账回执核验销账" else "消费预算截屏核验（¥${result.extractedAmountYuan}）",
                        evidenceSummary = result.verdictMessage,
                        sourceModule = LedgerSourceModule.SPENDING_BUDGET,
                        spawnPhysicalDebtOnViolation = delta < 0
                    )
                    settle.onSuccess { destroyed ->
                        if (destroyed && !clearLocalSnap()) return@launch
                    }
                }
                postBanner(result.verdictMessage)
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                postError("回执核验超时，请重试。")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Receipt audit failed", e)
                postError(e.localizedMessage ?: "截屏核验失败")
            } finally {
                _feedback.update { it.copy(aiBusy = false, busyMessage = "") }
            }
        }
    }

    fun createDelayedReviewCheckIn(
        topic: String,
        question: String,
        expectedConcept: String,
        fullPoints: Int = 6,
        delayHours: Int = 0
    ) {
        val profile = currentProfileOrNull() ?: return
        if (topic.isBlank() || question.isBlank()) {
            postError("请填写复查主题与抽查问题")
            return
        }
        val half = (fullPoints / 2).coerceIn(1, 50)
        viewModelScope.launch {
            val item = DelayedReviewItem(
                topic = topic.trim().take(160),
                promptQuestion = question.trim().take(800),
                expectedConcept = expectedConcept.trim().take(800),
                provisionalPoints = half,
                unlockEpochMs = System.currentTimeMillis() + delayHours.coerceAtLeast(0) * 3_600_000L,
                status = if (delayHours > 0) ReviewStatus.WAITING.name else ReviewStatus.READY.name
            )
            repository.createDelayedReview(item).onFailure {
                postError(it.localizedMessage ?: "保存复查题失败，未计入暂定分。")
                return@launch
            }
            repository.applyRuleScoreChange(
                currentProfile = profile,
                delta = half,
                reason = "延迟复查暂定 50% 分：$topic",
                evidenceSummary = "已入账 +$half 暂定分，完成 30 秒微抽查后转正剩余 +$half 分。",
                sourceModule = LedgerSourceModule.DELAYED_REVIEW,
                provisional = true
            ).onSuccess { recovered ->
                if (recovered && !clearLocalSnap()) return@launch
                val schedule = if (delayHours > 0) "$delayHours 小时后解锁" else "可立即自测"
                postBanner("已记 50% 暂定分（+$half），$schedule。")
            }.onFailure { postError("复查题已保存，暂定分入账失败。") }
        }
    }

    fun submitDelayedReviewResponse(item: DelayedReviewItem, userResponse: String, timedOut: Boolean = false) {
        val profile = currentProfileOrNull() ?: return
        if (userResponse.trim().length < 4) {
            postError("请认真作答后再提交核验")
            return
        }
        viewModelScope.launch {
            _feedback.update { it.copy(aiBusy = true, busyMessage = "正在批改 30 秒微抽查…") }
            try {
                val grade = aiService.gradeDelayedReview(
                    topic = item.topic,
                    promptQuestion = item.promptQuestion,
                    expectedConcept = item.expectedConcept,
                    userResponse = userResponse.trim()
                )
                val newStatus = if (grade.passed) ReviewStatus.PASSED else ReviewStatus.FAILED
                repository.updateDelayedReview(item.id, newStatus, userResponse.trim(), grade.feedback)
                    .onFailure {
                        postError(it.localizedMessage ?: "保存抽查结果失败，未结算规则分。")
                        return@launch
                    }
                val delta = if (grade.passed) item.provisionalPoints else -item.provisionalPoints
                val res = repository.applyRuleScoreChange(
                    currentProfile = profile,
                    delta = delta,
                    reason = if (grade.passed) "延迟微抽查通过转正：${item.topic}" else "延迟微抽查未通过撤回：${item.topic}",
                    evidenceSummary = if (timedOut) "超过 30 秒快答窗口后提交 · ${grade.feedback}" else grade.feedback,
                    sourceModule = LedgerSourceModule.DELAYED_REVIEW,
                    updateStreak = true,
                    succeededStreak = grade.passed
                )
                val recovered = res.getOrElse {
                    postError("抽查结果已保存，规则分结算失败。")
                    return@launch
                }
                if (recovered && !clearLocalSnap()) return@launch
                postBanner(if (grade.passed) "微抽查通过！剩余 +${item.provisionalPoints} 分已转正：${grade.feedback}" else "抽查未通过（-${item.provisionalPoints}）：${grade.feedback}")
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                postError("微抽查批改超时，请重试。")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                postError(e.localizedMessage ?: "微抽查批改失败")
            } finally {
                _feedback.update { it.copy(aiBusy = false, busyMessage = "") }
            }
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
        viewModelScope.launch {
            repository.createDebt(debt)
                .onSuccess { postBanner("体能债已记入，48 小时内免息。") }
                .onFailure { postError(it.localizedMessage ?: "体能债保存失败") }
        }
    }

    fun logPhysicalDebtProgress(debt: PhysicalDebt, increment: Int) {
        val profile = currentProfileOrNull() ?: return
        if (increment <= 0 || debt.resolvedStatus() != DebtStatus.PENDING) return
        viewModelScope.launch {
            val required = debt.totalRequired()
            val updated = (debt.completedAmount.toLong() + increment).coerceAtMost(required.toLong()).toInt()
            val redeemed = updated >= required
            repository.updateDebt(
                debtId = debt.id,
                completedAmount = updated,
                status = if (redeemed) DebtStatus.REDEEMED else DebtStatus.PENDING
            ).onSuccess {
                if (redeemed) {
                    val res = repository.applyRuleScoreChange(
                        currentProfile = profile,
                        delta = 5,
                        reason = "体能还债赎罪清零：${debt.reason.take(40)}",
                        evidenceSummary = "已完成 $required 单位 ${debt.exerciseType}，戴罪立功 +5 分！",
                        sourceModule = LedgerSourceModule.PHYSICAL_DEBT
                    )
                    res.onFailure { postError("还债已记录，规则分结算失败。") }
                    res.onSuccess { destroyed ->
                        if (destroyed) {
                            if (clearLocalSnap()) postBanner("体能还债完成且规则分恢复！阴暗潮湿态已驱散！")
                        } else {
                            postBanner("体能还债清零！戴罪立功规则分 +5！")
                        }
                    }
                } else {
                    postBanner("还债进度：$updated / $required")
                }
            }.onFailure { postError(it.localizedMessage ?: "更新体能还债失败") }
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
            isGuestMode: Boolean = false
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val app = appContext.applicationContext
                    val dataSource: QiFeiDataSource = if (isGuestMode) {
                        LocalGuestQiFeiRepository(app)
                    } else {
                        QiFeiRepository(app)
                    }
                    return QiFeiViewModel(
                        appContext = app,
                        displayName = displayName,
                        repository = dataSource
                    ) as T
                }
            }
    }
}
