package com.example.auth

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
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
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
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

internal fun shouldUseBrowser(error: GetCredentialException): Boolean {
    if (error is GetCredentialProviderConfigurationException || error is GetCredentialUnsupportedException ||
        error is NoCredentialException) return true
    val detail = listOfNotNull(error.errorMessage, error.message).distinct().joinToString(" ").lowercase()
    // 部分凭据服务也会把签名不匹配报告为取消，只有明确的手动关闭才停止。
    if (listOf("developer", "config", "signature", "sha-1", "sha1", "invalid credential", "签名", "配置", "凭据异常")
            .any { it in detail }) return true
    return !Regex("user (?:has )?(?:cancel+ed|dismissed|closed)|cancel+ed by (?:the )?user|用户(?:主动|已)?(?:取消|关闭)")
        .containsMatchIn(detail)
}

private const val NO_BROWSER = "未找到可用浏览器，请安装或启用浏览器后重试。"

internal fun googleLoginError(error: Exception): String {
    val code = (error as? FirebaseAuthException)?.errorCode.orEmpty()
    val detail = "$code ${error.message}".lowercase()
    return when {
        error is FirebaseNetworkException || "network" in detail ->
            "无法连接 Google 登录服务，请检查网络后重试。"
        code == "ERROR_WEB_CONTEXT_CANCELED" -> "浏览器登录已关闭，可以重新选择 Google 账号。"
        error is ActivityNotFoundException -> NO_BROWSER
        "web_storage_unsupported" in detail -> "浏览器禁止网站存储，请允许网站存储后重试。"
        code == "ERROR_WEB_CONTEXT_ALREADY_PRESENTED" -> "已有登录窗口，请先完成正在进行的登录。"
        code == "ERROR_OPERATION_NOT_ALLOWED" -> "项目未开启 Google 登录，请联系开发者启用。"
        code == "ERROR_USER_DISABLED" -> "账号已停用，请更换 Google 账号或联系管理员。"
        "not_authorized" in detail || "sha-1" in detail || "sha1" in detail || "certificate" in detail ||
            "signature" in detail || "developer_error" in detail || "invalid_cert_hash" in detail ->
            "安装包未获授权，请开发者在 Firebase 核对包名和签名指纹。"
        "browser" in detail || "web_internal_error" in detail -> "登录网页无法打开，请检查默认浏览器和网络。"
        else -> "Google 验证失败（${code.ifBlank { error.javaClass.simpleName }}），请重试或联系开发者核对登录配置。"
    }
}

fun signInWithGoogleWebOAuth(
    activity: Activity,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope
) {
    scope.launch {
        try {
            val auth = Firebase.auth
            val pending = auth.pendingAuthResult
            if (pending != null) {
                pending.await()
            } else {
                val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://accounts.google.com"))
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                if (browser.resolveActivity(activity.packageManager) == null) {
                    return@launch onAuthError(NO_BROWSER)
                }
                auth.startActivityForSignInWithProvider(
                    activity, OAuthProvider.newBuilder("google.com")
                        .addCustomParameter("prompt", "select_account").build()
                ).await()
            }
        } catch (error: FirebaseException) {
            return@launch onAuthError(googleLoginError(error))
        } catch (error: ActivityNotFoundException) {
            return@launch onAuthError(googleLoginError(error))
        }
        onAuthSuccess()
    }
}

fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope,
    onAuthCancelled: (String) -> Unit = onAuthError
) {
    val activity = context.findActivity() ?: run {
        onAuthError("无法打开登录窗口，请返回应用后重试。")
        return
    }
    val browser = { signInWithGoogleWebOAuth(activity, onAuthSuccess, onAuthError, scope) }
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (_: android.content.res.Resources.NotFoundException) {
        return browser()
    }
    if (clientId.isBlank()) return browser()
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
                browser()
            }
        } catch (error: GetCredentialException) {
            if (shouldUseBrowser(error)) {
                Log.i("Auth", "Opening Google web sign-in after ${error.javaClass.simpleName}")
                browser()
            } else onAuthCancelled("已取消 Google 登录。")
        } catch (_: GoogleIdTokenParsingException) {
            browser()
        } catch (error: FirebaseException) {
            onAuthError(googleLoginError(error))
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
