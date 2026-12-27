package com.example

import android.app.Activity
import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.auth.GoogleLoginRoute
import com.example.auth.signInWithGoogle
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.QiFeiTheme
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GoogleLoginFlowTest {
    @Test
    fun cancellationAndTimeoutReturnControlWithoutLaunchingAnotherWindow() = runTest {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var requests = 0
        val manager = object : CredentialManager by CredentialManager.create(activity) {
            override suspend fun getCredential(context: Context, request: GetCredentialRequest): GetCredentialResponse {
                if (++requests == 1) throw GetCredentialCancellationException("User cancelled")
                awaitCancellation()
            }
        }
        val cancelled = signInWithGoogle(activity, manager, GoogleLoginRoute.NATIVE) { error("取消后打开了浏览器") }
        assertEquals("已取消 Google 登录。", cancelled)
        val timeout = signInWithGoogle(activity, manager, GoogleLoginRoute.NATIVE) { error("超时后打开了浏览器") }
        assertTrue(timeout.orEmpty().contains("超时"))
        assertEquals(2, requests)
    }

    @Test
    fun missingCredentialsFallBackOnlyOnceAndOnlyAfterManualSignIn() = runTest {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        FirebaseApp.initializeApp(activity)
        val manager = object : CredentialManager by CredentialManager.create(activity) {
            override suspend fun getCredential(context: Context, request: GetCredentialRequest): GetCredentialResponse {
                throw NoCredentialException()
            }
        }
        var fallbacks = 0
        signInWithGoogle(activity, manager, GoogleLoginRoute.AUTO) { fallbacks++ }
        assertEquals(0, fallbacks)
        val failure = signInWithGoogle(activity, manager, GoogleLoginRoute.NATIVE) { fallbacks++ }
        assertEquals(1, fallbacks)
        assertTrue(failure.orEmpty().contains("浏览器"))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun signingOutLeavesBothLoginOptionsAndGuestAccessReady() = runComposeUiTest {
        setContent { QiFeiTheme { AuthScreen({}, {}, allowAutoSignIn = false) } }
        onNodeWithTag("google_sign_in_button").assertIsEnabled()
        onNodeWithTag("google_web_button").assertIsEnabled()
        onNodeWithTag("guest_mode_button").assertIsEnabled()
    }
}
