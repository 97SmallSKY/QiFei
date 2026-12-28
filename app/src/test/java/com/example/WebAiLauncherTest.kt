package com.example

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.webkit.CookieManager
import androidx.test.core.app.ApplicationProvider
import com.example.ai.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

internal fun Context.installTestBrowser(pkg: String, label: String, tabs: Boolean = true) {
    val manager = shadowOf(packageManager)
    val activity = ComponentName(pkg, "$pkg.Browser")
    manager.addActivityIfNotPresent(activity).apply {
        exported = true
        nonLocalizedLabel = label
    }
    manager.addIntentFilterForActivity(activity, IntentFilter(Intent.ACTION_VIEW).apply {
        addCategory(Intent.CATEGORY_DEFAULT)
        addCategory(Intent.CATEGORY_BROWSABLE)
        addDataScheme("https")
        addDataScheme("http")
    })
    if (tabs) {
        val service = ComponentName(pkg, "$pkg.Tabs")
        manager.addServiceIfNotPresent(service).exported = true
        manager.addIntentFilterForService(service, IntentFilter("android.support.customtabs.action.CustomTabsService"))
    }
}

@RunWith(RobolectricTestRunner::class)
class WebAiLauncherTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val url = "https://chatgpt.com/"
    private val chrome = WebBrowser("com.android.chrome", "Chrome")

    @Test
    fun explicitBrowserWinsOverAutomaticChoiceAndMissingPackageFallsBack() {
        context.installTestBrowser(chrome.packageName, chrome.name)
        context.installTestBrowser("com.microsoft.emmx", "Edge")
        context.installTestBrowser("org.example.plain", "普通浏览器", tabs = false)
        val inspector = WebAiSessionInspector(context)
        assertEquals(listOf("Chrome", "Edge", "普通浏览器"), inspector.installedBrowsers().map { it.name })
        assertEquals("Edge", inspector.browser("com.microsoft.emmx")?.name)
        val intents = mutableListOf<Intent>()
        val launcher = WebAiLauncher(context, start = { intents += it })
        launcher.open(url)
        val automatic = intents.single().`package`
        val other = if (automatic == chrome.packageName) "com.microsoft.emmx" else chrome.packageName
        assertTrue("已沿用" in launcher.open(url, other))
        assertEquals(other, intents.last().`package`)
        assertTrue(intents.last().hasExtra("android.support.customtabs.extra.SESSION"))
        assertTrue("普通浏览器" in launcher.open(url, "org.example.plain"))
        assertEquals("org.example.plain", intents.last().`package`)
        assertEquals(Intent.ACTION_VIEW, intents.last().action)
        assertFalse(intents.last().hasExtra("android.support.customtabs.extra.SESSION"))
        launcher.open(url, "org.example.removed")
        assertEquals(automatic, intents.last().`package`)
    }

    @Test
    fun launcherRejectsInsecureUrlsBeforeSendingAnIntent() {
        val launcher = WebAiLauncher(context, { chrome }) { fail("不应启动浏览器") }
        for (unsafe in listOf("http://example.com", "https://user:pass@example.com")) {
            assertThrows(IllegalArgumentException::class.java) { launcher.open(unsafe) }
        }
    }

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
