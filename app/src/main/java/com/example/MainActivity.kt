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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Input
import androidx.compose.material.icons.automirrored.outlined.Input
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.auth.signOut
import com.example.data.LocalPrivacySandbox
import com.example.data.configureAppCheck
import com.example.domain.DifficultyTrack
import com.example.domain.ThemeState
import com.example.ui.components.DampCleansingValveBanner
import com.example.ui.components.DampDarkBackgroundLayer
import com.example.ui.components.FrontCameraSnapCaptureDialog
import com.example.ui.components.GoogleSignInPromptDialog
import com.example.ui.components.GuestModeTopBar
import com.example.ui.components.MockeryDanmakuOverlay
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ContractsAndPetScreen
import com.example.ui.screens.CrystalArchiveScreen
import com.example.ui.screens.MultimodalVaultScreen
import com.example.ui.screens.SocraticStudioScreen
import com.example.ui.theme.QiFeiTheme
import com.example.viewmodel.DataState
import com.example.viewmodel.QiFeiViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class NavTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
)

private val QIFEI_TABS = listOf(
    NavTab("闭关", Icons.Filled.Psychology, Icons.Outlined.Psychology, "nav_tab_socratic"),
    NavTab("摄入", Icons.AutoMirrored.Filled.Input, Icons.AutoMirrored.Outlined.Input, "nav_tab_multimodal"),
    NavTab("契约", Icons.Filled.Gavel, Icons.Outlined.Gavel, "nav_tab_contracts"),
    NavTab("结晶", Icons.Filled.AutoStories, Icons.Outlined.AutoStories, "nav_tab_archive")
)

class MainActivity : ComponentActivity() {
    private var pendingShare by mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShare(intent)
    }

    private fun takeShare(incoming: Intent) {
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
        if (savedInstanceState == null) {
            takeShare(intent)
        } else {
            pendingShare = savedInstanceState.getString("pendingShare")
            if (intent.action == Intent.ACTION_SEND) setIntent(Intent(this, MainActivity::class.java))
        }
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        setContent {
            QiFeiRoot(pendingShare) { pendingShare = null }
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
private fun QiFeiRoot(sharedText: String?, consumeShare: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val privacySandbox = remember(context) { LocalPrivacySandbox(context.applicationContext) }
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    val guestModeFlow = remember(privacySandbox) {
        privacySandbox.observeGuestMode().map<Boolean, Boolean?> { it }
    }
    val isGuestMode by guestModeFlow.collectAsStateWithLifecycle(initialValue = null)

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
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
                    sessionStore = sessions,
                    ownerId = null,
                    displayName = "游客学子",
                    userEmail = null,
                    onGoogleAuthSuccess = {
                        currentUser = Firebase.auth.currentUser
                        scope.launch { privacySandbox.setGuestMode(false) }
                    },
                    onExitSession = {
                        scope.launch { privacySandbox.setGuestMode(false) }
                    }
                )
            }
        }
        else -> {
            QiFeiTheme(themeState = ThemeState.SCHOLAR_PAPER) {
                AuthScreen(
                    onAuthSuccess = {
                        currentUser = Firebase.auth.currentUser
                        scope.launch { privacySandbox.setGuestMode(false) }
                    },
                    onContinueAsGuest = {
                        scope.launch { privacySandbox.setGuestMode(true) }
                    }
                )
            }
        }
    }
}

@Composable
private fun QiFeiAuthenticatedShell(
    sharedText: String?,
    consumeShare: () -> Unit,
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
    val tabState = rememberSaveableStateHolder()
    val hasSnap = remember(vm, feedback.snapVersion, isDamp) { isDamp && vm.privacySandbox.hasSnap() }
    var requestedReviewId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(sharedText) {
        if (sharedText != null) selectedTab = 1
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
    var googlePromptFeature by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    // Return to primary Socratic tab on back press from secondary tabs
    BackHandler(enabled = selectedTab != 0) {
        selectedTab = 0
    }

    LaunchedEffect(feedback.bannerMessage, feedback.errorMessage) {
        val msg = feedback.errorMessage ?: feedback.bannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.clearMessages()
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
                val useNavRail = maxWidth >= 720.dp || maxWidth > maxHeight

                Scaffold(
                    containerColor = Color.Transparent,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        if (!useNavRail) {
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = if (isDamp) 0.92f else 0.98f)
                            ) {
                                QIFEI_TABS.forEachIndexed { index, tab ->
                                    NavigationBarItem(
                                        selected = selectedTab == index,
                                        onClick = { selectedTab = index },
                                        icon = {
                                            Icon(
                                                imageVector = if (selectedTab == index) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(tab.label) },
                                        modifier = Modifier.testTag(tab.tag)
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useNavRail) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = if (isDamp) 0.92f else 0.98f),
                                windowInsets = WindowInsets(0),
                                modifier = Modifier.fillMaxHeight().verticalScroll(rememberScrollState())
                            ) {
                                QIFEI_TABS.forEachIndexed { index, tab ->
                                    NavigationRailItem(
                                        selected = selectedTab == index,
                                        onClick = { selectedTab = index },
                                        icon = {
                                            Icon(
                                                imageVector = if (selectedTab == index) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = null
                                            )
                                        },
                                        label = { Text(tab.label) },
                                        modifier = Modifier.testTag(tab.tag)
                                    )
                                }
                            }
                        }

                        Box(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 760.dp)
                                    .fillMaxSize()
                            ) {
                                // Compact Guest Mode status strip with on-demand Google cloud sync prompt
                                if (isGuestMode && screenHeight >= 480.dp) {
                                    GuestModeTopBar(
                                        onRequestCloudSync = {
                                            googlePromptFeature = "开启 Google 云端多设备同步"
                                        },
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                    )
                                }

                                // Mandatory DAMP_DARK Danmaku + Cleansing Valve Header when ruleScore < threshold
                                if (isDamp && profile != null) {
                                    Column(Modifier.fillMaxWidth().heightIn(max = screenHeight * 0.4f)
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
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                        )
                                    }
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    val pageState = when (selectedTab) {
                                        0 -> sessionsState
                                        1 -> cluesState
                                        2 -> habitsState
                                        else -> cardsState
                                    }
                                    // 空列表会让闭关页把恢复中的题目当成已关闭，过早丢弃草稿。
                                    if (pageState is DataState.Loading) {
                                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                                    } else if (pageState is DataState.Error) {
                                        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                                            Text(pageState.message, color = MaterialTheme.colorScheme.error)
                                            TextButton(onClick = exitAccount) {
                                                Text(if (isGuestMode) "退出游客模式" else "退出登录")
                                            }
                                        }
                                    } else tabState.SaveableStateProvider(selectedTab) {
                                        when (selectedTab) {
                                            0 -> SocraticStudioScreen(
                                                reviews = reviews,
                                                onLaunchReforge = vm::launchReforgeFromCard,
                                                onOpenReview = {
                                                    requestedReviewId = it.id
                                                    selectedTab = 2
                                                },
                                                profile = profile,
                                                sessions = sessions,
                                                clues = clues,
                                                cards = cards,
                                                aiBusy = feedback.aiBusy,
                                                busyMessage = feedback.busyMessage,
                                                circuitBreakerDialog = feedback.circuitBreakerDialog,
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
                                                onResumeAssessment = vm::resumeAssessment
                                            )

                                            1 -> MultimodalVaultScreen(
                                                sharedText = sharedText,
                                                onShareConsumed = consumeShare,
                                                onIngestImage = vm::ingestMultimodalImageUri,
                                                clues = clues,
                                                aiBusy = feedback.aiBusy,
                                                busyMessage = feedback.busyMessage,
                                                onIngest = vm::ingestMultimodal,
                                                onLaunchChallengeFromClue = { clue ->
                                                    vm.startSocraticSession(
                                                        domain = "多模态精研",
                                                        promptTitle = clue.questionPrompt,
                                                        track = DifficultyTrack.REGULAR,
                                                        linkedClueId = clue.id
                                                    )
                                                    selectedTab = 0
                                                },
                                                onDeleteClue = vm::deleteClue
                                            )

                                            2 -> ContractsAndPetScreen(
                                                requestedReviewId = requestedReviewId,
                                                onReviewOpened = { requestedReviewId = null },
                                                profile = profile,
                                                habits = habits,
                                                debts = debts,
                                                reviews = reviews,
                                                ledger = ledger,
                                                lastSleepAudit = feedback.lastSleepAudit,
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
                                                onSubmitReviewAnswer = vm::submitDelayedReviewResponse,
                                                onApplyCutScale = vm::applyCalibrationCutScale,
                                                onApplyShiftBaseline = vm::applyCalibrationShiftBaseline,
                                                onDismissCalibration = vm::dismissCalibrationDialog
                                            )

                                            3 -> CrystalArchiveScreen(
                                                profile = profile,
                                                cards = cards,
                                                userEmail = userEmail,
                                                isGuestMode = isGuestMode,
                                                onPromptGoogleSignIn = {
                                                    googlePromptFeature = "绑定 Google 账号开启云端同步"
                                                },
                                                onLaunchReforge = { card ->
                                                    vm.launchReforgeFromCard(card)
                                                    selectedTab = 0
                                                },
                                                onStartFromTeaser = { domain, teaser ->
                                                    vm.startSocraticSession(domain, teaser, DifficultyTrack.REGULAR)
                                                    selectedTab = 0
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
        }
    }
}
