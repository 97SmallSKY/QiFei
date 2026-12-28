package com.example.ai

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.*
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class WebBrowser(val packageName: String, val name: String, val supportsCustomTabs: Boolean = true)

internal class WebAiSessionInspector(private val context: Context) {
    fun installedBrowsers(): List<WebBrowser> {
        val manager = context.packageManager
        val view = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        val handlers = manager.queryIntentActivities(view, PackageManager.MATCH_ALL).ifEmpty {
            manager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
        }
        val service = Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION)
        val tabs = manager.queryIntentServices(service, 0).map { it.serviceInfo.packageName }.toSet()
        return handlers.map { it.activityInfo }
            .filter { it.packageName != context.packageName && it.packageName != "android" &&
                it.packageName != "com.android.intentresolver" && !it.name.endsWith("ResolverActivity") }
            .distinctBy { it.packageName }
            .map { WebBrowser(it.packageName, it.loadLabel(manager).toString(), it.packageName in tabs) }
            .sortedWith(compareByDescending<WebBrowser> { it.supportsCustomTabs }
                .thenByDescending { it.packageName == "com.android.chrome" || it.packageName == "com.microsoft.emmx" }
                .thenBy { it.name })
    }

    fun browser(preferredPackage: String = ""): WebBrowser? {
        if (preferredPackage.isNotBlank()) {
            installedBrowsers().firstOrNull { it.packageName == preferredPackage }?.let { return it }
        }
        val manager = context.packageManager
        val preferred = CustomTabsClient.getPackageName(context, null)
        val pkg = preferred ?: run {
            val service = Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION)
            val packages = manager.queryIntentServices(service, 0).map { it.serviceInfo.packageName }
            CustomTabsClient.getPackageName(context, packages) ?: return null
        }
        val name = try {
            manager.getApplicationLabel(manager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            "系统浏览器"
        }
        return WebBrowser(pkg, name)
    }

    fun inspect(webUrl: String, preferredPackage: String = "") = WebAiSessionStatus(
        browser(preferredPackage)?.name,
        !CookieManager.getInstance().getCookie(webUrl).isNullOrBlank()
    )

    fun clearCookies(onCleared: () -> Unit) {
        val cookies = CookieManager.getInstance()
        cookies.removeAllCookies {
            cookies.flush()
            onCleared()
        }
    }
}

internal data class WebAiSessionStatus(val customTabsBrowserName: String?, val inAppCookiePresent: Boolean)

internal class WebAiLauncher(
    private val context: Context,
    private val browser: (String) -> WebBrowser? = WebAiSessionInspector(context)::browser,
    private val start: (Intent) -> Unit = context::startActivity
) {
    fun open(webUrl: String, preferredBrowserPackage: String = ""): String {
        val url = webUrl.toHttpUrlOrNull()
        require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()) {
            "请填写不含账号密码的 HTTPS 地址。"
        }
        val uri = Uri.parse(webUrl)
        val flags = if (context is Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
        val target = browser(preferredBrowserPackage)
        val selected = target?.packageName == preferredBrowserPackage
        val fallback = try {
            if (target != null) {
                if (!target.supportsCustomTabs) {
                    start(Intent(Intent.ACTION_VIEW, uri).setPackage(target.packageName).addFlags(flags))
                    return "已通过 ${target.name} 打开，请在网页核对账号。"
                }
                val colors = CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(0xFFF8F4EA.toInt()).build()
                val tab = CustomTabsIntent.Builder().setDefaultColorSchemeParams(colors)
                    .setShareState(CustomTabsIntent.SHARE_STATE_ON).build()
                start(tab.intent.setPackage(target.packageName).setData(uri).addFlags(flags))
                if (selected) return "已通过 ${target.name} 打开，已沿用所选浏览器登录态。"
                return "已通过 ${target.name} 打开，可复用浏览器登录态。"
            }
            "未检测到内嵌标签页，"
        } catch (_: ActivityNotFoundException) {
            if (selected) return "无法打开所选浏览器，请重新选择浏览器。"
            "内嵌标签页不可用，"
        } catch (_: SecurityException) {
            if (selected) return "系统阻止了打开所选浏览器，请检查浏览器设置。"
            "系统阻止了内嵌标签页，"
        }
        val view = Intent(Intent.ACTION_VIEW, uri).addFlags(flags)
        val manager = context.packageManager
        val resolved = view.resolveActivity(manager)
        val handlers = manager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
        // 系统选择器不属于可处理链接的应用。包不可见时仍尝试直接启动。
        val choose = handlers.isNotEmpty() && handlers.none { it.activityInfo.packageName == resolved?.packageName }
        return try {
            if (choose) {
                start(Intent.createChooser(view, "选择浏览器").addFlags(flags))
                "${fallback}请选择已登录的浏览器。"
            } else {
                start(view)
                "${fallback}已请求系统浏览器打开，请在网页核对账号。"
            }
        } catch (_: ActivityNotFoundException) {
            "找不到浏览器，请安装浏览器后重试。"
        } catch (_: SecurityException) {
            "系统阻止了打开网页，请检查浏览器设置。"
        }
    }
}

internal val WebAiSessionStatus.cookieLabel: String
    get() = if (inAppCookiePresent) "🟢 工作台已保存 Cookie · 请在网页确认登录"
    else "⚪ 工作台暂无 Cookie · 登录后可复用"

@Suppress("DEPRECATION")
@Composable
internal fun WebAiWorkspaceDialog(
    profile: AiProfileConfig,
    prompt: String?,
    submit: (suspend (String) -> Unit)?,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val cookies = remember { CookieManager.getInstance() }
    val inspector = remember(context) { WebAiSessionInspector(context) }
    var session by remember { mutableStateOf(inspector.inspect(profile.webUrl, profile.preferredBrowserPackage)) }
    var workspace by remember { mutableStateOf<WebView?>(null) }
    var host by remember { mutableStateOf(Uri.parse(profile.webUrl).host.orEmpty()) }
    var progress by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun refresh() {
        cookies.flush()
        session = inspector.inspect(profile.webUrl, profile.preferredBrowserPackage)
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn
    )) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFFF8F4EA), contentColor = Color(0xFF292F2D)) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(host, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(session.cookieLabel, style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(onClose) { Text("关闭") }
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    if (prompt != null && submit != null) {
                        TextButton({
                            clipboard.copyWebPrompt(prompt)
                            message = "已复制，请在网页粘贴。"
                        }) { Text("复制提示词") }
                        FilledTonalButton({
                            val reply = clipboard.readWebReply()
                            scope.launch {
                                val error = submitWebReply(reply, submit)
                                if (error == null) onClose() else message = error
                            }
                        }) { Text("粘贴并继续") }
                    } else {
                        TextButton({ refresh(); message = "已刷新工作台状态，请核对网页账号。" }) { Text("已完成登录，记住状态") }
                    }
                    if (isGoogleAiUrl(profile.webUrl)) {
                        TextButton({
                            workspace?.loadUrl(buildGoogleAccountChooserUrl(profile.webUrl))
                        }) { Text("切换 Google 账号") }
                    }
                    TextButton({
                        message = WebAiLauncher(context).open(profile.resolvedWebLaunchUrl(), profile.preferredBrowserPackage)
                    }) { Text("浏览器打开") }
                }
                if (message.isNotEmpty()) Text(message, Modifier.padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.bodySmall)
                if (progress < 100) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            cookies.setAcceptCookie(true)
                            cookies.setAcceptThirdPartyCookies(this, true)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    progress = newProgress
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    if (request.url.scheme == "https" && request.url.userInfo == null) return false
                                    message = "已拦截非 HTTPS 跳转。请在浏览器中完成验证。"
                                    return true
                                }

                                // 表单 POST 不经过导航回调，直接拦截非 HTTPS 请求。
                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    if (request.url.scheme == "https" && request.url.userInfo == null) return null
                                    if (request.isForMainFrame) view.post { message = "已拦截非 HTTPS 请求。" }
                                    return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
                                }

                                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                    host = Uri.parse(url).host.orEmpty()
                                }

                                override fun onPageFinished(view: WebView, url: String) {
                                    refresh()
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                    if (request.isForMainFrame) message = "网页加载失败，请检查网络或点「浏览器打开」。"
                                }
                            }
                            workspace = this
                            loadUrl(profile.resolvedWebLaunchUrl())
                        }
                    },
                    onRelease = { view ->
                        workspace = null
                        view.stopLoading()
                        cookies.flush()
                        view.destroy()
                    }
                )
            }
        }
    }
}
