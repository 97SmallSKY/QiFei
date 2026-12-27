package com.example

import android.content.ActivityNotFoundException
import androidx.credentials.exceptions.*
import com.example.auth.googleLoginError
import com.example.auth.shouldUseBrowser
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AuthHelperTest {
    @Test
    fun providerFailuresAndAmbiguousCancellationStartWebSignIn() {
        for (failure in listOf(
            GetCredentialProviderConfigurationException(), GetCredentialUnsupportedException(),
            NoCredentialException(), GetCredentialUnknownException("invalid credential"),
            GetCredentialCancellationException(), GetCredentialCancellationException("DEVELOPER_ERROR"),
            GetCredentialCancellationException("User cancelled: invalid SHA-1 signature"),
            GetCredentialCancellationException("用户取消，凭据异常")
        )) assertTrue(failure.toString(), shouldUseBrowser(failure))
    }

    @Test
    fun explicitDismissalStopsWithoutOpeningAnotherWindow() {
        for (message in listOf("User canceled", "User cancelled the sign-in", "Cancelled by the user", "用户主动关闭")) {
            assertFalse(message, shouldUseBrowser(GetCredentialCancellationException(message)))
        }
    }

    @Test
    fun webFailuresNameTheCauseWithoutEchoingSensitiveDetails() {
        val failures = listOf(
            FirebaseNetworkException("offline") to "网络",
            ActivityNotFoundException("no handler") to "浏览器",
            FirebaseAuthException("ERROR_WEB_CONTEXT_CANCELED", "closed") to "已关闭",
            FirebaseAuthException("ERROR_APP_NOT_AUTHORIZED", "unauthorized") to "签名指纹",
            FirebaseAuthException("ERROR_OPERATION_NOT_ALLOWED", "disabled") to "未开启",
            FirebaseAuthException("ERROR_INVALID_CREDENTIAL", "private-token") to "ERROR_INVALID_CREDENTIAL"
        )
        for ((error, reason) in failures) {
            val message = googleLoginError(error)
            assertTrue(message, reason in message)
            assertFalse("private-token" in message)
        }
    }
}
