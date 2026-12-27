package com.example.ui.components

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CameraFront
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.data.LocalPrivacySandbox
import com.example.domain.BackgroundPolicy
import com.example.domain.DanmakuLevel
import com.example.domain.RuleScoreEngine
import com.example.ui.screens.displayText
import com.example.ui.theme.LocalQiFeiColors
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withContext

@Composable
fun DampDarkBackgroundLayer(
    backgroundPolicy: BackgroundPolicy,
    privacySandbox: LocalPrivacySandbox,
    snapVersion: Int,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val qiFeiColors = LocalQiFeiColors.current
    val bgColor = MaterialTheme.colorScheme.background
    val moldTint = qiFeiColors.moldOverlayTint

    val hasCamPermission = rememberLifecyclePermissionState {
        hasRuntimePermission(context, Manifest.permission.CAMERA)
    }

    val coldFilter = remember {
        val sat = ColorMatrix().apply { setToSaturation(0.22f) }
        val tint = ColorMatrix(
            floatArrayOf(
                0.78f, 0f, 0f, 0f, -12f,
                0f, 0.90f, 0f, 0f, -4f,
                0f, 0f, 0.80f, 0f, -10f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        sat.timesAssign(tint)
        ColorFilter.colorMatrix(sat)
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (backgroundPolicy == BackgroundPolicy.FRONT_CAMERA_LIVE && hasCamPermission) {
            FrontCameraPreview(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.16f)
            )
        } else {
            val bitmap = produceState<Bitmap?>(null, privacySandbox, snapVersion) {
                value = withContext(Dispatchers.IO) { privacySandbox.loadSnapBitmap() }
            }.value
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "低迷状态本地前置定格",
                    contentScale = ContentScale.Crop,
                    colorFilter = coldFilter,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(0.16f)
                )
            }
        }

        // Procedural mold spores & damp water-stain vignette canvas
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color.Transparent, bgColor.copy(alpha = 0.85f)),
                    center = Offset(w * 0.5f, h * 0.45f),
                    radius = maxOf(w, h) * 0.72f
                )
            )
            // Organic damp stain blobs along screen edges
            val stains = listOf(
                Triple(Offset(w * 0.08f, h * 0.14f), w * 0.34f, 0.42f),
                Triple(Offset(w * 0.92f, h * 0.22f), w * 0.38f, 0.36f),
                Triple(Offset(w * 0.15f, h * 0.86f), w * 0.42f, 0.44f),
                Triple(Offset(w * 0.88f, h * 0.78f), w * 0.32f, 0.38f)
            )
            stains.forEach { (center, radius, alpha) ->
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(moldTint.copy(alpha = alpha * 0.45f), Color.Transparent),
                        center = center,
                        radius = radius
                    ),
                    radius = radius,
                    center = center
                )
            }
        }
    }
}

@Composable
private fun FrontCameraPreview(
    modifier: Modifier = Modifier,
    capture: ImageCapture? = null,
    onReady: () -> Unit = {},
    onError: () -> Unit = {}
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    AndroidView(factory = { view }, modifier = modifier)
    DisposableEffect(view, owner, capture) {
        val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
        val cases = listOfNotNull(preview, capture).toTypedArray()
        val future = ProcessCameraProvider.getInstance(context)
        var bound: ProcessCameraProvider? = null
        var disposed = false
        future.addListener({
            if (!disposed) {
                try {
                    val provider = future.get()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, *cases)
                    bound = provider
                    onReady()
                } catch (_: java.util.concurrent.ExecutionException) {
                    onError()
                } catch (_: SecurityException) {
                    onError()
                } catch (_: IllegalArgumentException) {
                    onError()
                } catch (_: IllegalStateException) {
                    onError()
                }
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            bound?.unbind(*cases)
        }
    }
}

internal fun ImageProxy.consumeFrontSnap(): Bitmap = use { image ->
    val original = image.toBitmap()
    try {
        val matrix = Matrix().apply {
            postRotate(image.imageInfo.rotationDegrees.toFloat())
            postScale(-1f, 1f)
        }
        Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
    } finally {
        // The mirror transform always allocates a separate output bitmap.
        original.recycle()
    }
}

@Composable
fun MockeryDanmakuOverlay(
    level: DanmakuLevel,
    modifier: Modifier = Modifier
) {
    val messages = remember(level) { RuleScoreEngine.danmakuMessagesFor(level).map { it.displayText() } }
    if (messages.isEmpty()) return

    val transition = rememberInfiniteTransition(label = "danmaku_scroll")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = messages.size.toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14000 * messages.size, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "danmaku_offset"
    )
    val textColor = LocalQiFeiColors.current.danmakuText
    BoxWithConstraints(modifier = modifier.fillMaxWidth().height(24.dp).clipToBounds().clearAndSetSemantics {}) {
        val widthPx = constraints.maxWidth
        messages.forEachIndexed { index, message ->
            Text(
                text = message, color = textColor, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, softWrap = false,
                modifier = Modifier.offset {
                    val phase = (progress - index + messages.size) % messages.size
                    IntOffset((widthPx * (1f - 2f * phase)).roundToInt(), 0)
                }
            )
        }
    }
}

@Composable
fun DampCleansingValveBanner(
    ruleScore: Int,
    threshold: Int,
    backgroundPolicy: BackgroundPolicy,
    dripMuted: Boolean,
    hasSnap: Boolean,
    onToggleMute: () -> Unit,
    onToggleBackgroundPolicy: () -> Unit,
    onRequestCaptureSelfie: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val deficit = (threshold - ruleScore).coerceAtLeast(1)
    val progress = (ruleScore.toFloat() / threshold.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val qiFeiColors = LocalQiFeiColors.current
    var showCamDeniedDialog by remember { mutableStateOf(false) }

    val liveCamPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onToggleBackgroundPolicy()
        } else {
            showCamDeniedDialog = true
        }
    }

    if (showCamDeniedDialog) {
        PermissionRationaleAndSettingsDialog(
            title = "需要前置相机权限以启用动态滤镜",
            purposeExplanation = "低迷状态的前置动态滤镜仅在本地屏幕叠加低帧冷色调画面，绝不录制或上传任何视频/图像，自律分恢复即立刻关闭。",
            settingsHint = "若系统未弹出授权窗，请前往系统「应用权限」中开启「相机」权限，返回后即可开启。",
            showRetryRequest = true,
            onRetryRequest = { liveCamPermLauncher.launch(Manifest.permission.CAMERA) },
            onOpenSettings = { openAppPermissionSettings(context) },
            onDismiss = { showCamDeniedDialog = false }
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth().testTag("damp_cleansing_banner")
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.5.dp, qiFeiColors.borderSubtle)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.WaterDrop,
                    contentDescription = "低迷状态警示",
                    tint = qiFeiColors.sealAccent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "状态低迷 · 还差 +$deficit 分恢复正常",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onToggleMute,
                    modifier = Modifier.testTag("damp_audio_mute_button")
                ) {
                    Icon(
                        imageVector = if (dripMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = if (dripMuted) "开启水滴环境音" else "静音水滴环境音",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("damp_expand")) {
                    Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        if (expanded) "收起背景设置" else "展开背景设置")
                }
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(4.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )

            if (!expanded) return@Column
            Text(
                text = "完成一次思考或运动补打卡，+5 分。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRequestCaptureSelfie,
                    contentPadding = PaddingValues(6.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("capture_damp_selfie_button")
                ) {
                    Icon(Icons.Filled.CameraFront, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (hasSnap) "重拍定格" else "前置定格背景", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButton(
                    onClick = {
                        if (backgroundPolicy == BackgroundPolicy.FRONT_CAMERA_LIVE) {
                            onToggleBackgroundPolicy()
                        } else if (hasRuntimePermission(context, Manifest.permission.CAMERA)) {
                            onToggleBackgroundPolicy()
                        } else {
                            liveCamPermLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    contentPadding = PaddingValues(6.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("toggle_damp_bg_mode_button")
                ) {
                    Icon(Icons.Filled.Videocam, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (backgroundPolicy == BackgroundPolicy.FRONT_CAMERA_LIVE) "切换定格" else "动态滤镜",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            // Mandatory Protection Valve #1: explicit privacy redline
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Shield,
                    contentDescription = "本地隐私沙盒保证",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "抓拍仅在本机加密保存，永不上传，达标即销毁。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun FrontCameraSnapCaptureDialog(
    onCaptured: (Bitmap) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hasPermission = rememberLifecyclePermissionState {
        hasRuntimePermission(context, Manifest.permission.CAMERA)
    }
    var permissionDeniedOnce by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionDeniedOnce = !granted
    }

    val imageCapture = remember {
        val resolution = ResolutionSelector.Builder().setResolutionStrategy(
            ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
        ).build()
        ImageCapture.Builder()
            .setResolutionSelector(resolution)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }
    var ready by remember(hasPermission) { mutableStateOf(false) }
    var captureError by remember { mutableStateOf<String?>(null) }
    var capturing by remember { mutableStateOf(false) }
    var disposed by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { disposed = true } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("本地前置定格抓拍") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "照片仅保存至本机应用私有沙盒并叠加暗绿冷滤镜，绝不上传云端，自律分达标后立即物理销毁。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!hasPermission) {
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text("授权前置相机权限")
                    }
                    if (permissionDeniedOnce) {
                        Text(
                            text = "未能获取相机权限。若系统未弹出授权窗口（OPPO/安卓连续拒绝后会被系统屏蔽），请点击下方按钮前往系统应用权限页手动开启「相机」，返回本页后会自动生效。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        OutlinedButton(
                            onClick = { openAppPermissionSettings(context) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            Text("前往系统设置开启相机")
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        FrontCameraPreview(Modifier.fillMaxSize(), imageCapture, onReady = { ready = true }) {
                            captureError = "前置摄像头不可用，请检查权限或稍后再试。"
                        }
                    }
                }
                captureError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            if (hasPermission) {
                Button(
                    onClick = {
                        capturing = true
                        captureError = null
                        val main = ContextCompat.getMainExecutor(context)
                        imageCapture.takePicture(
                            Dispatchers.Default.asExecutor(),
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureSuccess(image: ImageProxy) {
                                    val oriented = try {
                                        image.consumeFrontSnap()
                                    } catch (e: RuntimeException) {
                                        Log.e("FrontCameraSnap", "Bitmap convert failed", e)
                                        null
                                    }
                                    main.execute {
                                        capturing = false
                                        when {
                                            disposed -> oriented?.recycle()
                                            oriented == null -> captureError = "定格转换失败，请重新抓拍。"
                                            else -> onCaptured(oriented)
                                        }
                                    }
                                }

                                override fun onError(exception: ImageCaptureException) {
                                    main.execute {
                                        capturing = false
                                        captureError = "抓拍失败：${exception.localizedMessage}"
                                    }
                                }
                            }
                        )
                    },
                    enabled = ready && !capturing,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(if (capturing) "正在处理定格…" else "定格存入本地沙盒")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
        }
    )
}
