package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import com.example.auth.*

@Composable
internal fun GoogleLoginActions(onAuthSuccess: () -> Unit, onExit: () -> Unit, guest: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember(context) { CredentialManager.create(context) }
    var busy by remember { mutableStateOf(!guest) }
    var message by remember { mutableStateOf<String?>(null) }
    val failure: (String) -> Unit = { message = it; busy = false }
    if (!guest) LaunchedEffect(Unit) {
        attemptAutoSignIn(context, manager, onAuthSuccess, { busy = false }, scope)
    }
    message?.let {
        Text(it, Modifier.testTag("auth_error_banner").semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
    val action = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    Button(
        onClick = {
            busy = true
            message = null
            onGoogleSignInClicked(context, manager, onAuthSuccess, failure, scope)
        },
        enabled = !busy, shape = MaterialTheme.shapes.small,
        modifier = action.testTag(if (guest) "dialog_google_sign_in_button" else "google_sign_in_button")
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Text("Google 账号登录")
    }
    OutlinedButton(
        onClick = {
            val activity = context.findActivity()
            if (activity == null) failure("无法打开登录窗口，请返回应用后重试。")
            else {
                busy = true
                message = null
                signInWithGoogleWebOAuth(activity, onAuthSuccess, failure, scope)
            }
        },
        enabled = !busy, shape = MaterialTheme.shapes.small,
        modifier = action.testTag(if (guest) "dialog_google_web_button" else "google_web_button")
    ) { Text("通过浏览器登录 Google") }
    TextButton(
        onClick = onExit, enabled = !busy,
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
                Text("登录后，本机的练习、素材、笔记和习惯会迁移到所选 Google 账号。游客的前置抓拍会被清除，照片不会上传。")
                GoogleLoginActions(onAuthSuccess, onDismiss, guest = true)
            }
        },
        confirmButton = {}
    )
}
