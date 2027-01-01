package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.AiSettingsPanel
import com.example.ai.WebAiBridgeSheet
import com.example.auth.signOut
import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticEvent
import com.example.data.DiagnosticLogUploader
import com.example.data.EarlySleepBacktrackVerifier
import com.example.data.LocalPrivacySandbox
import com.example.data.configureAppCheck
import com.example.domain.CalibrationAction
import com.example.domain.CrystallizationCard
import com.example.domain.DifficultyTrack
import com.example.domain.GoalCalibrationEngine
import com.example.domain.HabitCompletionMode
import com.example.domain.completionMode
import com.example.domain.HabitCadence
import com.example.domain.SocraticState
import com.example.domain.ThemeState
import com.example.domain.reforgeId
import com.example.notify.QiFeiNotificationManager
import com.example.notify.Reminder
import com.example.notify.ReminderKind
import com.example.notify.ReminderPermissions
import com.example.notify.ReminderScheduler
import com.example.notify.reminderPermissions
import com.example.ui.components.DampCleansingValveBanner
import com.example.ui.components.DampDarkBackgroundLayer
import com.example.ui.components.FrontCameraSnapCaptureDialog
import com.example.ui.components.GoogleSignInPromptDialog
import com.example.ui.components.MockeryDanmakuOverlay
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ContractsAndPetScreen
import com.example.ui.screens.AiInsightPlanDialog
import com.example.ui.screens.CrystalArchiveScreen
import com.example.ui.screens.HabitTool
import com.example.ui.screens.MultimodalVaultScreen
import com.example.ui.screens.SocraticStudioScreen
import com.example.ui.screens.TodayDashboardScreen
import com.example.ui.screens.displayText
import com.example.ui.theme.QiFeiTheme
import com.example.update.AppUpdateDialog
import com.example.update.AppUpdateManager
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import java.util.Calendar
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class NavTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String,
    val event: DiagnosticEvent
)

private val QIFEI_TABS = listOf(
    NavTab("今日", Icons.Filled.Today, Icons.Outlined.Today, "nav_tab_today", DiagnosticEvent.TODAY),
    NavTab("思考", Icons.Filled.Psychology, Icons.Outlined.Psychology, "nav_tab_socratic", DiagnosticEvent.THINKING),
    NavTab("习惯", Icons.Filled.CheckCircle, Icons.Outlined.CheckCircle, "nav_tab_contracts", DiagnosticEvent.HABITS),
    NavTab("笔记", Icons.Filled.AutoStories, Icons.Outlined.AutoStories, "nav_tab_archive", DiagnosticEvent.NOTES)
)

@Composable
internal fun QiFeiNavigation(selected: Int, onSelect: (Int) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        QIFEI_TABS.forEachIndexed { index, tab ->
            NavigationBarItem(
                selected = selected == index,
                onClick = { onSelect(index) },
                icon = { Icon(if (selected == index) tab.selectedIcon else tab.unselectedIcon, null) },
                label = { Text(tab.label) },
                colors = NavigationBarItemDefaults.colors(selectedTextColor = MaterialTheme.colorScheme.primary),
                modifier = Modifier.testTag(tab.tag)
            )
        }
    }
}

@Composable
internal fun ThinkingSegments(materials: Boolean, onSelect: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.padding(top = 8.dp)) {
        listOf("练习", "素材").forEachIndexed { index, label ->
            SegmentedButton(
                selected = materials == (index == 1), onClick = { onSelect(index == 1) },
                shape = SegmentedButtonDefaults.itemShape(index, 2)
            ) { Text(label) }
        }
    }
}

class MainActivity : ComponentActivity() {
    private var pendingShare by mutableStateOf<String?>(null)

    private var pendingReminder by mutableStateOf<Intent?>(null)
    private var permissions: ReminderPermissions? = null

    override fun onResume() {
        super.onResume()
        val current = reminderPermissions(this)
        val old = permissions
        if (old?.notifications != current.notifications) {
            AppDiagnosticLogger.info(if (current.notifications) DiagnosticEvent.NOTIFICATIONS_ON else DiagnosticEvent.NOTIFICATIONS_OFF)
        }
        if (old?.exact != current.exact) {
            AppDiagnosticLogger.info(if (current.exact) DiagnosticEvent.EXACT_ON else DiagnosticEvent.EXACT_OFF)
            if (old != null) lifecycleScope.launch { ReminderScheduler(applicationContext).restore() }
        }
        if (old?.fullScreen != current.fullScreen) {
            AppDiagnosticLogger.info(if (current.fullScreen) DiagnosticEvent.FULL_SCREEN_ON else DiagnosticEvent.FULL_SCREEN_OFF)
        }
        permissions = current
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeIncoming(intent)
    }

    private fun takeIncoming(incoming: Intent) {
        if (incoming.action == Reminder.OPEN) {
            pendingReminder = incoming
            setIntent(Intent(this, MainActivity::class.java))
            return
        }
        if (incoming.action != Intent.ACTION_SEND || incoming.type != "text/plain") return
        pendingShare = incoming.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }?.take(16000)
        setIntent(Intent(this, MainActivity::class.java))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingShare", pendingShare)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppDiagnosticLogger.installCrashHandler(applicationContext)
        QiFeiNotificationManager.createChannels(this)
        lifecycleScope.launch { DiagnosticLogUploader(applicationContext).monitor() }
        if (savedInstanceState == null) {
            takeIncoming(intent)
        } else {
            pendingShare = savedInstanceState.getString("pendingShare")
            if (intent.action == Intent.ACTION_SEND) setIntent(Intent(this, MainActivity::class.java))
        }
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        setContent {
            QiFeiRoot(pendingShare, { pendingShare = null }, pendingReminder) { pendingReminder = null }
            val updates = viewModel<AppUpdateManager>()
            LaunchedEffect(updates) { updates.checkOnStartup() }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { updates.refreshInstallPermission() }
            val update by updates.uiState.collectAsStateWithLifecycle()
            if (update.showDialog) {
                QiFeiTheme { AppUpdateDialog(update, updates) }
            }
        }
    }
}

// 旋转保留当前账号的任务；切换账号或退出时立即取消旧任务，避免游客文件被重新写回。
internal class SessionStore : ViewModel(), ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    private var currentKey: String? = null

    fun select(key: String?) {
        if (key != currentKey) {
            viewModelStore.clear()
            currentKey = key
        }
    }

    override fun onCleared() = viewModelStore.clear()
}

@Composable
private fun QiFeiRoot(
    sharedText: String?, consumeShare: () -> Unit, reminder: Intent?, consumeReminder: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val privacySandbox = remember(context) { LocalPrivacySandbox(context.applicationContext) }
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    val guestModeFlow = remember(privacySandbox) {
        privacySandbox.observeGuestMode().map<Boolean, Boolean?> { it }
    }
    val isGuestMode by guestModeFlow.collectAsStateWithLifecycle(initialValue = null)
    var allowAutoSignIn by rememberSaveable { mutableStateOf(true) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    LaunchedEffect(user, isGuestMode) {
        // 主动退出后留在登录页。Firebase 的账号监听可能比登录回调更早切换页面。
        if (user != null || isGuestMode == true) allowAutoSignIn = false
        if (user != null && isGuestMode == true) privacySandbox.setGuestMode(false)
        if (user == null && isGuestMode == false) {
            ReminderScheduler(context).updateReminders(null, null, emptySet(), null)
        }
    }
    val sessions = viewModel<SessionStore>()
    if (user != null || isGuestMode != null) {
        sessions.select(user?.uid ?: "guest_local".takeIf { isGuestMode == true })
    }
    when {
        user != null -> {
            key(user.uid) {
                QiFeiAuthenticatedShell(
                    sharedText = sharedText,
                    consumeShare = consumeShare,
                    reminder = reminder,
                    consumeReminder = consumeReminder,
                    sessionStore = sessions,
                    ownerId = user.uid,
                    displayName = user.displayName,
                    userEmail = user.email,
                    onGoogleAuthSuccess = { currentUser = Firebase.auth.currentUser },
                    onExitSession = { currentUser = Firebase.auth.currentUser }
                )
            }
        }
        isGuestMode == null -> {
            // 等本机游客设置加载完成后再显示登录入口。
            QiFeiTheme(themeState = ThemeState.SCHOLAR_PAPER) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator() }
            }
        }
        isGuestMode == true -> {
            key("guest_local") {
                QiFeiAuthenticatedShell(
                    sharedText = sharedText,
                    consumeShare = consumeShare,
                    reminder = reminder,
                    consumeReminder = consumeReminder,
                    sessionStore = sessions,
                    ownerId = null,
                    displayName = "游客",
                    userEmail = null,
                    onGoogleAuthSuccess = { currentUser = Firebase.auth.currentUser },
                    onExitSession = {
                        scope.launch { privacySandbox.setGuestMode(false) }
                    }
                )
            }
        }
        else -> {
            QiFeiTheme(themeState = ThemeState.SCHOLAR_PAPER) {
                AuthScreen(
                    allowAutoSignIn = allowAutoSignIn,
                    onAuthSuccess = { currentUser = Firebase.auth.currentUser },
                    onContinueAsGuest = {
                        scope.launch { privacySandbox.setGuestMode(true) }
                    }
                )
            }
        }
    }
}

internal fun nextDashboardRefresh(nowMs: Long, deadlines: List<Long>): Pair<Long, Boolean> {
    val clock = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 6)
        set(Calendar.MINUTE, 30)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    val morning = clock.timeInMillis
    if (morning <= nowMs) {
        clock.add(Calendar.DATE, 1)
        clock.set(Calendar.HOUR_OF_DAY, 0)
        clock.set(Calendar.MINUTE, 0)
    }
    val next = deadlines.fold(clock.timeInMillis) { at, task -> if (task > nowMs) minOf(task, at) else at }
    return next to (next == morning)
}

@Composable
private fun QiFeiAuthenticatedShell(
    sharedText: String?,
    consumeShare: () -> Unit,
    reminder: Intent?,
    consumeReminder: () -> Unit,
    sessionStore: SessionStore,
    ownerId: String?,
    displayName: String?,
    userEmail: String?,
    onGoogleAuthSuccess: () -> Unit,
    onExitSession: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val isGuestMode = ownerId == null
    val exitAccount: () -> Unit = {
        if (isGuestMode) onExitSession()
        else signOut(credentialManager, scope, onSignOutComplete = onExitSession)
    }
    val vm: QiFeiViewModel = viewModel(
        viewModelStoreOwner = sessionStore,
        factory = QiFeiViewModel.factory(
            appContext = context.applicationContext,
            displayName = displayName,
            ownerId = ownerId
        )
    )

    val activeAi by vm.aiStore.active.collectAsStateWithLifecycle()
    val bridgeRequest by vm.aiService.webBridge.request.collectAsStateWithLifecycle()
    var showAiSettings by rememberSaveable { mutableStateOf(false) }
    var showAiInsight by rememberSaveable { mutableStateOf(false) }
    val profileState by vm.profileState.collectAsStateWithLifecycle()
    val habitsState by vm.habitsState.collectAsStateWithLifecycle()
    val ledgerState by vm.ledgerState.collectAsStateWithLifecycle()
    val sessionsState by vm.sessionsState.collectAsStateWithLifecycle()
    val cardsState by vm.cardsState.collectAsStateWithLifecycle()
    val cluesState by vm.cluesState.collectAsStateWithLifecycle()
    val debtsState by vm.debtsState.collectAsStateWithLifecycle()
    val reviewsState by vm.reviewsState.collectAsStateWithLifecycle()
    val feedback by vm.feedback.collectAsStateWithLifecycle()
    val dripMuted by vm.dripSoundMuted.collectAsStateWithLifecycle()

    val profile = (profileState as? DataState.Success)?.data
    val habits = (habitsState as? DataState.Success)?.data.orEmpty()
    val ledger = (ledgerState as? DataState.Success)?.data.orEmpty()
    val sessions = (sessionsState as? DataState.Success)?.data.orEmpty()
    val cards = (cardsState as? DataState.Success)?.data.orEmpty()
    val clues = (cluesState as? DataState.Success)?.data.orEmpty()
    val debts = (debtsState as? DataState.Success)?.data.orEmpty()
    val reviews = (reviewsState as? DataState.Success)?.data.orEmpty()

    val themeState = profile?.resolvedThemeState() ?: ThemeState.SCHOLAR_PAPER
    val isDamp = themeState == ThemeState.DAMP_DARK

    LifecycleStartEffect(vm, isDamp, dripMuted) {
        if (isDamp && !dripMuted) vm.startAmbientAudio()
        onStopOrDispose { vm.stopAmbientAudio() }
    }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(selectedTab) { AppDiagnosticLogger.info(QIFEI_TABS[selectedTab].event) }
    val tabState = rememberSaveableStateHolder()
    val hasSnap = remember(vm, feedback.snapVersion, isDamp) { isDamp && vm.privacySandbox.hasSnap() }
    var requestedReviewId by rememberSaveable { mutableStateOf<String?>(null) }
    var materials by rememberSaveable { mutableStateOf(false) }
    var openGoals by rememberSaveable { mutableStateOf(false) }
    var requestedTool by rememberSaveable { mutableStateOf<HabitTool?>(null) }
    var requestedSession by rememberSaveable { mutableStateOf<String?>(null) }
    val lastSessionState by vm.lastActiveSessionId.collectAsStateWithLifecycle()
    val lastSession = (lastSessionState as? DataState.Success)?.data
    var resumedAt by remember { mutableStateOf(System.currentTimeMillis()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumedAt = System.currentTimeMillis()
    }
    val habitsReady = profile != null && habitsState is DataState.Success
    LaunchedEffect(vm, resumedAt, habitsReady, habits.isEmpty()) {
        if (habitsReady) {
            vm.refreshSleepInsight(resumedAt)
            vm.refreshAutomaticPenalties(resumedAt)
        }
    }
    val now by produceState(resumedAt, reviews, cards, debts, selectedTab, resumedAt) {
        val deadlines = reviews.map { it.unlockEpochMs } + cards.map { it.nextReforgeEpochMs }
        while (true) {
            value = System.currentTimeMillis()
            val (next, refreshSleep) = nextDashboardRefresh(value, deadlines)
            delay(next - value)
            if (refreshSleep) vm.refreshSleepInsight()
        }
    }
    val times by vm.history.collectAsStateWithLifecycle()
    val pending by vm.pendingHabitOps.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        try {
            vm.journal.load()
        } catch (_: java.io.IOException) {
            snackbarHostState.showSnackbar("便签和长期目标读取失败，原文件已保留。")
            return@LaunchedEffect
        }
        vm.backup.monitor(snapshotFlow {
            // 等待首批数据和周期打卡历史就绪，首次加载不当作用户修改。
            val states = listOf(profileState, habitsState, ledgerState, sessionsState, cardsState, cluesState, debtsState, reviewsState)
            val current = (habitsState as? DataState.Success)?.data
            if (pending.isEmpty() && states.all { it is DataState.Success } && current?.all { it.id in times } == true) states to times else null
        }.filterNotNull())
    }
    val actions by vm.habitActions.collectAsStateWithLifecycle()
    val progress = remember(habits, times, now, pending) {
        val current = System.currentTimeMillis()
        habits.associate { habit ->
            habit.id to HabitCadence.fromHabit(habit).progressInCurrentPeriod(pending[habit.id] ?: times[habit.id].orEmpty(), current)
        }
    }
    val completed = remember(progress) { progress.filterValues { it.completed }.keys }
    LaunchedEffect(vm, habitsState, completed, reviewsState, pending) {
        if (pending.isNotEmpty()) return@LaunchedEffect
        ReminderScheduler(context).updateReminders(
            ownerId ?: "guest_local", (habitsState as? DataState.Success)?.data,
            completed, (reviewsState as? DataState.Success)?.data
        )
    }
    LaunchedEffect(reminder) {
        if (reminder != null) {
            val kind = reminder.getStringExtra("kind")
            selectedTab = 2
            requestedTool = when (kind) {
                ReminderKind.BEDTIME.name -> HabitTool.SLEEP
                else -> null
            }
            requestedReviewId = if (kind == ReminderKind.REVIEW.name) reminder.getStringExtra("id") else null
            consumeReminder()
        }
    }
    val undoable = remember(habits, actions, progress, now, pending) {
        val last = actions.associateBy { it.habitId }
        habits.filter { habit ->
            if (habit.id in pending) return@filter false
            if (habit.completionMode() == HabitCompletionMode.MANUAL &&
                (progress[habit.id]?.doneCount ?: 0) > 0) return@filter true
            val action = last[habit.id] ?: return@filter false
            if (action.wasSuccess && habit.completionMode() != HabitCompletionMode.MANUAL) return@filter false
            action.checkinTimestampMs >= HabitCadence.fromHabit(habit).currentWindowBounds(now).first
        }.mapTo(mutableSetOf()) { it.id }
    }
    fun practice(id: String? = null) {
        requestedSession = id
        materials = false
        selectedTab = 1
    }
    val reforge: (CrystallizationCard) -> Unit = { card ->
        val existing = sessions.firstOrNull { it.reforgeId == card.id && it.resolvedState() != SocraticState.COMPLETED }
        if (existing == null) vm.launchReforgeFromCard(card)
        practice(existing?.id)
    }
    LaunchedEffect(sharedText) {
        if (sharedText != null) {
            materials = true
            selectedTab = 1
        }
    }
    val window = requireNotNull(LocalActivity.current).window
    val view = LocalView.current
    DisposableEffect(isDamp, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !isDamp
        controller.isAppearanceLightNavigationBars = !isDamp
        onDispose {
            controller.isAppearanceLightStatusBars = true
            controller.isAppearanceLightNavigationBars = true
        }
    }
    var showSelfieCaptureDialog by remember(isDamp) { mutableStateOf(false) }
    var googlePromptFeature by rememberSaveable { mutableStateOf<String?>(null) }

    // Return to Today on back press from secondary tabs
    BackHandler(enabled = selectedTab != 0) {
        selectedTab = 0
    }

    LaunchedEffect(feedback.bannerMessage, feedback.errorMessage, feedback.bannerUndo) {
        val msg = feedback.errorMessage ?: feedback.bannerMessage
        if (!msg.isNullOrBlank()) {
            val undo = feedback.bannerUndo
            val result = if (undo == null) snackbarHostState.showSnackbar(msg.displayText())
                else snackbarHostState.showSnackbar(msg.displayText(), actionLabel = "撤销", duration = SnackbarDuration.Long)
            vm.clearMessages()
            if (result == SnackbarResult.ActionPerformed && undo != null) vm.undoLastHabitAction(undo.habitId)
        }
    }

    QiFeiTheme(themeState = themeState) {
        if (showSelfieCaptureDialog && isDamp) {
            FrontCameraSnapCaptureDialog(
                onCaptured = { bmp ->
                    showSelfieCaptureDialog = false
                    vm.onLocalSelfieCaptured(bmp)
                },
                onDismiss = { showSelfieCaptureDialog = false }
            )
        }

        val promptTitle = googlePromptFeature
        if (promptTitle != null) {
            GoogleSignInPromptDialog(
                featureTitle = promptTitle,
                onAuthSuccess = {
                    googlePromptFeature = null
                    onGoogleAuthSuccess()
                },
                onDismiss = { googlePromptFeature = null }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            // Layer 2 Ultimate Fallback Visual Punishment: Mold + Local Front Camera Snap/Live
            if (isDamp && profile != null && !showSelfieCaptureDialog) {
                DampDarkBackgroundLayer(
                    backgroundPolicy = profile.resolvedBackgroundPolicy(),
                    privacySandbox = vm.privacySandbox,
                    snapVersion = feedback.snapVersion
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val screenHeight = maxHeight
                Scaffold(
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = { QiFeiNavigation(selectedTab) { selectedTab = it } }
                ) { innerPadding ->
                    Column(
                        Modifier.padding(innerPadding).fillMaxWidth().imePadding(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Mandatory DAMP_DARK Danmaku + Cleansing Valve Header when ruleScore < threshold
                        if (isDamp && profile != null) {
                            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().heightIn(max = screenHeight * 0.4f)
                                .verticalScroll(rememberScrollState())) {
                                if (screenHeight >= 480.dp) MockeryDanmakuOverlay(profile.resolvedDanmakuLevel())
                                DampCleansingValveBanner(
                                    ruleScore = profile.ruleScore,
                                    threshold = profile.punishmentThreshold,
                                    backgroundPolicy = profile.resolvedBackgroundPolicy(),
                                    dripMuted = dripMuted,
                                    hasSnap = hasSnap,
                                    onToggleMute = vm::toggleDripSoundMuted,
                                    onToggleBackgroundPolicy = vm::toggleBackgroundPolicy,
                                    onRequestCaptureSelfie = { showSelfieCaptureDialog = true },
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                            }
                        }

                        Box(modifier = Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth()) {
                            val sources = when (selectedTab) {
                                0 -> listOf(profileState, sessionsState, lastSessionState, habitsState, cardsState, debtsState, reviewsState)
                                1 -> if (materials) listOf(cluesState) else listOf(sessionsState, lastSessionState, cluesState, cardsState)
                                2 -> listOf(habitsState, reviewsState, debtsState, ledgerState)
                                else -> listOf(cardsState)
                            }
                            val pageState = sources.firstOrNull { it is DataState.Error || it is DataState.Loading }
                            if (selectedTab != 3 && pageState is DataState.Loading) {
                                CircularProgressIndicator(Modifier.align(Alignment.Center))
                            } else if (selectedTab != 3 && pageState is DataState.Error) {
                                Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                                    Text(pageState.message.displayText(), color = MaterialTheme.colorScheme.error)
                                    TextButton(onClick = exitAccount) {
                                        Text(if (isGuestMode) "退出游客模式" else "退出登录")
                                    }
                                }
                            } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (selectedTab == 1) Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(Modifier.weight(1f)) { ThinkingSegments(materials) { materials = it } }
                                    com.example.ai.ThinkingAiSwitch(
                                        profiles = vm.aiStore.profiles.collectAsStateWithLifecycle().value,
                                        active = activeAi, enabled = !feedback.aiBusy,
                                        activate = { vm.aiStore.activate(it) },
                                        onSettings = { showAiSettings = true },
                                        onError = { snackbarHostState.showSnackbar(it) }
                                    )
                                }
                                val page = if (selectedTab == 1 && materials) 4 else selectedTab
                                if (page == 1) {
                                    LaunchedEffect(vm, resumedAt, feedback.aiBusy, sessions.map { it.id to it.state }) {
                                        vm.recoverSocraticSessions(sessions)
                                    }
                                }
                                tabState.SaveableStateProvider(page) {
                                    when (page) {
                                        0 -> TodayDashboardScreen(
                                            profile, sessions, habits, cards, reviews, debts, completed, now, isGuestMode,
                                            onAiInsight = { showAiInsight = true },
                                            journal = vm.journal,
                                            habitHistory = times,
                                            ledger = (vm.fullLedger.collectAsStateWithLifecycle().value as? DataState.Success)?.data ?: ledger,
                                            sleepInsights = vm.sleepInsights.collectAsStateWithLifecycle().value,
                                            sleepNotes = vm.sleepNotes.collectAsStateWithLifecycle().value,
                                            onSaveSleepNote = vm::saveSleepNote,
                                            onStartFromTeaser = { domain, teaser ->
                                                vm.startSocraticSession(domain, teaser, DifficultyTrack.REGULAR)
                                                practice()
                                            },
                                            onOpenGoals = { openGoals = true; selectedTab = 2 },
                                            onSync = {
                                                if (isGuestMode) googlePromptFeature = "开启云同步"
                                                else scope.launch { snackbarHostState.showSnackbar(userEmail ?: "已登录 Google 账号") }
                                            },
                                            onThink = ::practice,
                                            onTool = { requestedTool = it; selectedTab = 2 },
                                            pendingIds = pending.keys, periodProgress = progress, undoableIds = undoable, onUndo = vm::undoLastHabitAction,
                                            onSuccess = vm::recordHabitSuccess,
                                            onSleep = {
                                                if (EarlySleepBacktrackVerifier.hasUsageStatsPermission(context)) vm.runEarlySleepBacktrack(it)
                                                else {
                                                    AppDiagnosticLogger.warn(DiagnosticEvent.SLEEP_NO_ACCESS)
                                                    requestedTool = HabitTool.SLEEP
                                                    selectedTab = 2
                                                }
                                            },
                                            onSlip = vm::recordHonestSlip,
                                            onCalibrate = {
                                                if (GoalCalibrationEngine.evaluateHabit(it).action == CalibrationAction.NONE) {
                                                    scope.launch { snackbarHostState.showSnackbar("暂时无需调整，继续保持当前目标。") }
                                                } else {
                                                    vm.checkHabitCalibration(it)
                                                    selectedTab = 2
                                                }
                                            },
                                            onLaunchReforge = reforge,
                                            onOpenReview = { requestedReviewId = it.id; selectedTab = 2 },
                                            onExercise = { requestedTool = HabitTool.EXERCISE; selectedTab = 2 },
                                            lastSessionId = lastSession, observeFocus = vm::sessionFocusSeconds
                                        )

                                        1 -> SocraticStudioScreen(
                                            requestedSession = requestedSession,
                                            onSessionOpened = { requestedSession = null },
                                            lastSessionId = lastSession,
                                            onSessionSelected = vm::saveLastActiveSessionId,
                                            loadFocusSeconds = { vm.sessionFocusSeconds(it).first() },
                                            onFocusSaved = vm::saveSessionFocusSeconds,
                                            profile = profile,
                                            sessions = sessions,
                                            clues = clues,
                                            cards = cards,
                                            aiBusy = feedback.aiBusy,
                                            busyMessage = feedback.busyMessage.displayText(),
                                            circuitBreakerDialog = feedback.circuitBreakerDialog?.displayText(),
                                            onToggleMentorStyle = vm::toggleMentorStyle,
                                            onStartSession = vm::startSocraticSession,
                                            onSaveDraft = vm::saveSessionDraft,
                                            onSaveFeynmanDraft = vm::saveFeynmanDraft,
                                            onRequestHint = vm::requestNextSocraticHint,
                                            onDowngradeBaseline = vm::downgradeSessionToBaseline,
                                            onDismissCircuitBreaker = vm::dismissCircuitBreaker,
                                            onEnterFeynman = vm::enterFeynmanPolish,
                                            onSubmitFeynman = vm::submitFeynmanArticulation,
                                            onSubmitFeynmanWithFocus = vm::submitFeynmanArticulation,
                                            onAbandonSession = vm::abandonSocraticSession,
                                            pendingWebSessionId = vm.pendingWebSessionId.collectAsStateWithLifecycle().value,
                                            onResumeWebReply = vm::resumeWebReply,
                                            onResumeAssessment = vm::resumeAssessment
                                        )

                                        4 -> MultimodalVaultScreen(
                                            sharedText = sharedText,
                                            onShareConsumed = consumeShare,
                                            onIngestImage = vm::ingestMultimodalImageUri,
                                            clues = clues,
                                            aiBusy = feedback.aiBusy,
                                            busyMessage = feedback.busyMessage.displayText(),
                                            onIngest = vm::ingestMultimodal,
                                            onLaunchChallengeFromClue = { clue ->
                                                vm.startSocraticSession(
                                                    domain = "多模态精研",
                                                    promptTitle = clue.questionPrompt,
                                                    track = DifficultyTrack.REGULAR,
                                                    linkedClueId = clue.id
                                                )
                                                practice()
                                            },
                                            onDeleteClue = vm::deleteClue
                                        )

                                        2 -> ContractsAndPetScreen(
                                            onAiInsight = { showAiInsight = true },
                                            onThink = { practice() },
                                            journal = vm.journal,
                                            goalClock = now, requestedGoals = openGoals, onGoalsOpened = { openGoals = false },
                                            requestedTool = requestedTool,
                                            onToolOpened = { requestedTool = null },
                                            completedIds = completed,
                                            pendingIds = pending.keys, periodProgress = progress, undoableIds = undoable, onUndo = vm::undoLastHabitAction,
                                            requestedReviewId = requestedReviewId,
                                            onReviewOpened = { requestedReviewId = null },
                                            profile = profile,
                                            habits = habits,
                                            debts = debts,
                                            reviews = reviews,
                                            ledger = ledger,
                                            fullLedger = vm.fullLedger,
                                            lastSleepAudit = feedback.lastSleepAudit,
                                            sleepSandbox = vm.privacySandbox,
                                            reminderOwner = ownerId ?: "guest_local",
                                            lastReceiptAudit = feedback.lastReceiptAudit,
                                            calibrationDialog = feedback.calibrationDialog,
                                            aiBusy = feedback.aiBusy,
                                            onRunEarlySleepAudit = vm::runEarlySleepBacktrack,
                                            onRecordHabitSuccess = vm::recordHabitSuccess,
                                            onRecordHonestSlip = vm::recordHonestSlip,
                                            onCreateHabit = vm::createHabitRule,
                                            onEditHabit = vm::editHabitRule,
                                            onDeleteHabit = vm::deleteHabitRule,
                                            onCheckHabitCalibration = vm::checkHabitCalibration,
                                            onSetHabitStatus = vm::setHabitStatus,
                                            onAuditSpendingUri = vm::auditSpendingReceiptUri,
                                            onCreateDebt = vm::createPhysicalDebt,
                                            onLogDebtProgress = vm::logPhysicalDebtProgress,
                                            onCreateDelayedReview = { topic, question, concept, delayHours ->
                                                vm.createDelayedReviewCheckIn(topic, question, concept, delayHours = delayHours)
                                            },
                                            onCreateReviewWithAlarm = { topic, question, concept, delayHours ->
                                                vm.createDelayedReviewCheckIn(topic, question, concept, delayHours = delayHours, writeAlarm = true)
                                            },
                                            onSubmitReviewAnswer = vm::submitDelayedReviewResponse,
                                            onApplyCutScale = vm::applyCalibrationCutScale,
                                            onApplyShiftBaseline = vm::applyCalibrationShiftBaseline,
                                            onDismissCalibration = vm::dismissCalibrationDialog
                                        )

                                        3 -> CrystalArchiveScreen(
                                            backup = vm.backup,
                                            onAiSettings = if (feedback.aiBusy) null else { { showAiSettings = true } },
                                            loadMessage = when (pageState) {
                                                is DataState.Loading -> "正在加载笔记…"
                                                is DataState.Error -> "笔记加载失败，请检查网络或在设置中查看排错日志。"
                                                else -> null
                                            },
                                            profile = profile,
                                            cards = cards,
                                            userEmail = userEmail,
                                            isGuestMode = isGuestMode,
                                            onPromptGoogleSignIn = {
                                                googlePromptFeature = "开启云同步"
                                            },
                                            onLaunchReforge = reforge,
                                            onStartFromTeaser = { domain, teaser ->
                                                vm.startSocraticSession(domain, teaser, DifficultyTrack.REGULAR)
                                                practice()
                                            },
                                            onSignOut = exitAccount
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showAiSettings) AiSettingsPanel(vm.aiStore, vm.aiService) { showAiSettings = false }
        if (showAiInsight) AiInsightPlanDialog(vm) { showAiInsight = false }
        bridgeRequest?.let { WebAiBridgeSheet(it) }
    }
}
