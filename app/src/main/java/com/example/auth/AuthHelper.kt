package com.example.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

fun attemptAutoSignIn(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onUnauthenticated: () -> Unit,
    scope: CoroutineScope
) {
    if (Firebase.auth.currentUser != null) {
        onAuthSuccess()
        return
    }
    val activity = context.findActivity() ?: run {
        onUnauthenticated()
        return
    }
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (_: android.content.res.Resources.NotFoundException) {
        onUnauthenticated()
        return
    }
    if (clientId.isBlank()) {
        onUnauthenticated()
        return
    }
    val googleIdOption = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(true)
        .setServerClientId(clientId)
        .setAutoSelectEnabled(true)
        .build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(googleIdOption)
        .build()

    scope.launch {
        try {
            val cred = credentialManager.getCredential(activity, request).credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                Firebase.auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                onAuthSuccess()
            } else {
                onUnauthenticated()
            }
        } catch (_: GetCredentialException) {
            onUnauthenticated()
        } catch (_: GoogleIdTokenParsingException) {
            onUnauthenticated()
        } catch (_: FirebaseException) {
            onUnauthenticated()
        }
    }
}

fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope,
    onAuthCancelled: (String) -> Unit = {}
) {
    val activity = context.findActivity() ?: run {
        onAuthError("无法获取 Activity 上下文以启动 Google 登录。")
        return
    }
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (_: android.content.res.Resources.NotFoundException) {
        onAuthError("缺少 Google 登录配置（default_web_client_id），请先使用「游客模式」。")
        return
    }
    if (clientId.isBlank()) {
        onAuthError("Google 登录配置为空，请先使用「游客模式」。")
        return
    }
    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(signInOption)
        .build()

    scope.launch {
        try {
            val cred = credentialManager.getCredential(activity, request).credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                Firebase.auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                onAuthSuccess()
            } else {
                onAuthError("返回了未知的登录凭证类型，请重试或改用「游客模式」。")
            }
        } catch (_: GetCredentialProviderConfigurationException) {
            onAuthError(
                "当前手机未启用 Google Play 服务或系统凭据服务不可用（国行 OPPO 等机型默认可能关闭 GMS）。请先在系统设置开启 Google 基础服务，或直接使用「游客模式」立即体验。"
            )
        } catch (_: GetCredentialUnsupportedException) {
            onAuthError("当前设备系统不支持 Google 凭据登录，建议直接使用「游客模式」。")
        } catch (_: NoCredentialException) {
            onAuthError(
                "未检测到可用的 Google 账号，或当前网络无法连接 Google 服务。请检查网络与 Google 服务状态，或直接使用「游客模式」。"
            )
        } catch (_: GetCredentialCancellationException) {
            onAuthCancelled(
                "Google 登录未完成或被系统自动取消。若点击后未弹出登录窗，通常是因为手机未开启 Google 基础服务（GMS）、网络暂无法访问 Google，或安装包签名与云端不一致。你可以先使用「游客模式」免登录畅用全部本地功能。"
            )
        } catch (_: GetCredentialException) {
            onAuthError("无法读取 Google 登录凭据，请重试或改用「游客模式」。")
        } catch (_: GoogleIdTokenParsingException) {
            onAuthError("无法解析 Google 账号信息，请重新选择账号或改用「游客模式」。")
        } catch (_: FirebaseNetworkException) {
            onAuthError("登录服务连接失败，请检查网络或改用「游客模式」。")
        } catch (_: FirebaseException) {
            onAuthError("Google 登录失败，请重试或改用「游客模式」。")
        }
    }
}

fun signOut(
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onSignOutComplete: () -> Unit = {}
) {
    scope.launch {
        withContext(NonCancellable) {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (_: androidx.credentials.exceptions.ClearCredentialException) {
                Log.w("Auth", "Failed to clear credential state")
            } finally {
                Firebase.auth.signOut()
                onSignOutComplete()
            }
        }
    }
}
