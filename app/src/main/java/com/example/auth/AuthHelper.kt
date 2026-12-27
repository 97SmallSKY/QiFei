package com.example.auth

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.example.R
import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticEvent.*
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
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class GoogleLoginRoute { AUTO, NATIVE, BROWSER }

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

@Suppress("DEPRECATION")
fun getCurrentAppSigningSha1(context: Context): String? {
    val manager = context.packageManager
    val signature = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.firstOrNull()
        } else {
            manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } ?: return null
    return MessageDigest.getInstance("SHA-1").digest(signature.toByteArray())
        .joinToString(":") { "%02X".format(Locale.ROOT, it) }
}

internal fun googleLoginError(error: Exception): String {
    val code = (error as? FirebaseAuthException)?.errorCode.orEmpty()
    val detail = "$code ${error.message}".lowercase()
    return when {
        "invalid_cert_hash" in detail ->
            "当前安装包的签名指纹未在 Firebase 云端登记（ERROR_INVALID_CERT_HASH），导致原生和浏览器 Google 登录均被服务端拦截。请将本机 APK 的 SHA-1 补登至 Firebase 控制台，或先使用游客模式。"
        error is FirebaseNetworkException || "network" in detail ->
            "无法连接 Google 登录服务，请检查网络后重试。"
        code == "ERROR_WEB_CONTEXT_CANCELED" -> "浏览器登录已关闭，可以重新选择 Google 账号。"
        error is ActivityNotFoundException -> NO_BROWSER
        "web_storage_unsupported" in detail -> "浏览器禁止网站存储，请允许网站存储后重试。"
        code == "ERROR_WEB_CONTEXT_ALREADY_PRESENTED" -> "已有登录窗口，请先完成正在进行的登录。"
        code == "ERROR_OPERATION_NOT_ALLOWED" -> "项目未开启 Google 登录，请联系开发者启用。"
        code == "ERROR_USER_DISABLED" -> "账号已停用，请更换 Google 账号或联系管理员。"
        "not_authorized" in detail || "sha-1" in detail || "sha1" in detail || "certificate" in detail ||
            "signature" in detail || "developer_error" in detail ->
            "安装包未获授权，请开发者在 Firebase 核对包名和签名指纹。"
        "browser" in detail || "web_internal_error" in detail -> "登录网页无法打开，请检查默认浏览器和网络。"
        else -> "Google 验证失败（${code.ifBlank { error.javaClass.simpleName }}），请重试或联系开发者核对登录配置。"
    }
}

private suspend fun signInWithCredentialManager(
    activity: Activity,
    credentialManager: CredentialManager,
    automatic: Boolean
): Boolean {
    val clientId = activity.getString(R.string.default_web_client_id)
    if (clientId.isBlank()) {
        AppDiagnosticLogger.error(MISSING_CLIENT)
        return false
    }
    val option = if (automatic) {
        GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(true)
            .build()
    } else {
        GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    }
    val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
    val credential = credentialManager.getCredential(activity, request).credential
    if (credential !is CustomCredential || credential.type != TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
        AppDiagnosticLogger.warn(UNKNOWN_CREDENTIAL)
        return false
    }
    val token = GoogleIdTokenCredential.createFrom(credential.data).idToken
    Firebase.auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
    AppDiagnosticLogger.info(NATIVE_SUCCESS)
    return true
}

private suspend fun signInWithGoogleWebOAuth(activity: Activity) {
    val auth = Firebase.auth
    // Firebase 会缓存进程重建时恢复的结果。重试时不能反复读取已失败的任务。
    val pending = auth.pendingAuthResult
    if (pending != null && !pending.isComplete) {
        AppDiagnosticLogger.info(WEB_RESUME)
        pending.await()
    } else {
        val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://accounts.google.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        if (browser.resolveActivity(activity.packageManager) == null) throw ActivityNotFoundException()
        auth.startActivityForSignInWithProvider(
            activity, OAuthProvider.newBuilder("google.com")
                .addCustomParameter("prompt", "select_account").build()
        ).await()
    }
    AppDiagnosticLogger.info(WEB_SUCCESS)
}

// 只有用户主动选择原生登录后才允许自动打开一次浏览器。返回 null 表示登录成功。
internal suspend fun signInWithGoogle(
    activity: Activity,
    credentialManager: CredentialManager,
    route: GoogleLoginRoute,
    onBrowserFallback: () -> Unit
): String? {
    val automatic = route == GoogleLoginRoute.AUTO
    var browser = route == GoogleLoginRoute.BROWSER
    try {
        if (browser) {
            AppDiagnosticLogger.info(WEB_MANUAL)
        } else {
            if (automatic && Firebase.auth.currentUser != null) return null
            AppDiagnosticLogger.info(if (automatic) AUTO_CHECK else NATIVE_START)
            try {
                val signedIn = withTimeoutOrNull(if (automatic) 10_000L else 90_000L) {
                    signInWithCredentialManager(activity, credentialManager, automatic)
                }
                if (signedIn == true) return null
                if (signedIn == null) {
                    AppDiagnosticLogger.error(NATIVE_TIMEOUT)
                    return "登录超时，请重试或通过浏览器登录。"
                }
            } catch (error: GetCredentialException) {
                if (!shouldUseBrowser(error)) {
                    AppDiagnosticLogger.warn(CANCELLED, error)
                    return "已取消 Google 登录。"
                }
                if (automatic && error is NoCredentialException) {
                    AppDiagnosticLogger.warn(REQUEST_FAILED, error)
                } else {
                    AppDiagnosticLogger.error(REQUEST_FAILED, error)
                }
            } catch (error: GoogleIdTokenParsingException) {
                AppDiagnosticLogger.error(PARSING_FAILED, error)
            }
            if (automatic) return "请选择登录方式。"
            AppDiagnosticLogger.info(WEB_FALLBACK)
            browser = true
            onBrowserFallback()
        }
        if (withTimeoutOrNull(120_000L) { signInWithGoogleWebOAuth(activity) } == null) {
            AppDiagnosticLogger.error(WEB_TIMEOUT)
            return "浏览器登录超时，请返回后重试。"
        }
        return null
    } catch (error: FirebaseException) {
        AppDiagnosticLogger.error(if (browser) WEB_FAILED else NATIVE_FAILED, error)
        return googleLoginError(error)
    } catch (error: ActivityNotFoundException) {
        AppDiagnosticLogger.error(NO_BROWSER_FOUND, error)
        return NO_BROWSER
    } catch (error: CancellationException) {
        currentCoroutineContext().ensureActive()
        AppDiagnosticLogger.warn(CANCELLED, error)
        return "已取消 Google 登录。"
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
            } catch (error: androidx.credentials.exceptions.ClearCredentialException) {
                AppDiagnosticLogger.warn(CLEAR_FAILED, error)
            } finally {
                Firebase.auth.signOut()
                onSignOutComplete()
            }
        }
    }
}
