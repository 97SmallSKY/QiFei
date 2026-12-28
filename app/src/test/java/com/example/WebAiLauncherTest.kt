package com.example

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import androidx.test.core.app.ApplicationProvider
import com.example.ai.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebAiLauncherTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val url = "https://chatgpt.com/"
    private val chrome = WebBrowser("com.android.chrome", "Chrome")

    @Test
    fun customTabUsesBrowserPackageAndNewTaskForApplicationContext() {
        val intents = mutableListOf<Intent>()
        val launcher = WebAiLauncher(context, { chrome }) { intents += it }
        val result = launcher.open(url)
        val intent = intents.single()
        assertEquals(chrome.packageName, intent.`package`)
        assertEquals(url, intent.dataString)
        assertTrue(intent.hasExtra("android.support.customtabs.extra.SESSION"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue("Chrome" in result && "复用" in result)
    }

    @Test
    fun missingOrBlockedTabsFallBackToPlainViewAndReportFailures() {
        for (browser in listOf(null, chrome)) {
            val intents = mutableListOf<Intent>()
            val result = WebAiLauncher(context, { browser }) {
                if (it.`package` != null) throw SecurityException()
                intents += it
            }.open(url)
            assertEquals(Intent.ACTION_VIEW, intents.single().action)
            assertFalse(intents.single().hasCategory(Intent.CATEGORY_BROWSABLE))
            assertTrue("浏览器" in result)
        }
        val missing = WebAiLauncher(context, { null }) { throw ActivityNotFoundException() }
        assertTrue("找不到浏览器" in missing.open(url))
        val blocked = WebAiLauncher(context, { null }) { throw SecurityException() }
        assertTrue("阻止" in blocked.open(url))
    }

    @Test
    fun cookieIndicatorIsSiteSpecificAndClearingDoesNotTouchBrowser() {
        val inspector = WebAiSessionInspector(context)
        CookieManager.getInstance().setCookie(url, "session=sample")
        assertTrue(inspector.inspect(url).inAppCookiePresent)
        assertFalse(inspector.inspect("https://claude.ai/").inAppCookiePresent)
        inspector.clearCookies {}
        assertFalse(inspector.inspect(url).inAppCookiePresent)
    }
}
