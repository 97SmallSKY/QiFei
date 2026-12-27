package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import com.example.auth.GoogleLoginRoute
import com.example.auth.getCurrentAppSigningSha1
import com.example.auth.signInWithGoogle
import kotlinx.coroutines.launch

@Composable
internal fun GoogleLoginActions(
    onAuthSuccess: () -> Unit,
    onExit: () -> Unit,
    guest: Boolean,
    allowAutoSignIn: Boolean = false
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val manager = remember(context) { CredentialManager.create(context) }
    var checkAccount by rememberSaveable { mutableStateOf(allowAutoSignIn) }
    var activeRoute by remember { mutableStateOf<GoogleLoginRoute?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun startLogin(route: GoogleLoginRoute) {
        if (activity == null) {
            message = "无法打开登录窗口，请返回应用后重试。"
            return
        }
        activeRoute = route
        message = null
        scope.launch {
            val failure = signInWithGoogle(activity, manager, route) { activeRoute = GoogleLoginRoute.BROWSER }
            activeRoute = null
            if (failure == null) onAuthSuccess()
            else if (route != GoogleLoginRoute.AUTO || "ERROR_INVALID_CERT_HASH" in failure) message = failure
        }
    }

    LaunchedEffect(Unit) {
        if (checkAccount) {
            checkAccount = false
            startLogin(GoogleLoginRoute.AUTO)
        }
    }
    val idle = activeRoute == null && !checkAccount
    val action = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    message?.let {
        Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
            Text(it, Modifier.padding(12.dp).testTag("auth_error_banner").semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium)
        }
        if ("ERROR_INVALID_CERT_HASH" in it) {
            val fingerprint = remember(context) { getCurrentAppSigningSha1(context) }
            if (fingerprint == null) {
                Text("无法读取当前安装包的签名指纹。")
            } else {
                var copied by remember { mutableStateOf(false) }
                Text("当前 APK 的 SHA-1\n$fingerprint", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("SHA-1", fingerprint))
                    copied = true
                }) { Text(if (copied) "已复制 SHA-1" else "复制 SHA-1") }
            }
        }
    }
    Button(
        onClick = { startLogin(GoogleLoginRoute.NATIVE) },
        enabled = idle, shape = MaterialTheme.shapes.small,
        modifier = action.testTag(if (guest) "dialog_google_sign_in_button" else "google_sign_in_button")
    ) {
        Text(when (activeRoute) {
            GoogleLoginRoute.AUTO -> "正在检查已授权的账号…"
            GoogleLoginRoute.NATIVE -> "正在验证 Google 账号…"
            else -> "Google 账号登录"
        })
    }
    OutlinedButton(
        onClick = { startLogin(GoogleLoginRoute.BROWSER) },
        enabled = idle, shape = MaterialTheme.shapes.small,
        modifier = action.testTag(if (guest) "dialog_google_web_button" else "google_web_button")
    ) {
        Text(if (activeRoute == GoogleLoginRoute.BROWSER) "请在浏览器中完成登录…" else "通过浏览器登录 Google")
    }
    TextButton(
        onClick = onExit, enabled = idle,
        modifier = action.testTag(if (guest) "dialog_stay_guest_button" else "guest_mode_button")
    ) { Text(if (guest) "继续游客模式" else "先用游客模式体验") }
}

@Composable
fun GoogleSignInPromptDialog(featureTitle: String, onAuthSuccess: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(featureTitle) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("练习、素材、笔记和习惯会同步到你选择的 Google 账号。登录时会删除本机的游客抓拍照片，照片不会上传。")
                GoogleLoginActions(onAuthSuccess, onDismiss, guest = true)
            }
        },
        confirmButton = {}
    )
}
