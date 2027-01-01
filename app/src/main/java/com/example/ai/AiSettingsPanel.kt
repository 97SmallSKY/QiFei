package com.example.ai

import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.SocraticAiService
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun ThinkingAiSwitch(
    profiles: List<AiProfileConfig>,
    active: AiProfileConfig,
    enabled: Boolean,
    activate: suspend (String) -> Unit,
    onSettings: () -> Unit,
    onError: suspend (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({
            if (profiles.size > 1) expanded = true else onSettings()
        }, enabled = enabled, modifier = Modifier.widthIn(max = 136.dp).testTag("thinking_ai_switch")) {
            Text(active.displayName, style = MaterialTheme.typography.labelSmall,
                maxLines = if (active.accountTag.isBlank()) 1 else 2, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded, { expanded = false }) {
            profiles.forEach { profile ->
                DropdownMenuItem(
                    text = { Text(profile.displayName) },
                    trailingIcon = {
                        if (profile.id == active.id) Icon(Icons.Filled.Check, "使用中")
                    },
                    onClick = {
                        expanded = false
                        scope.launch {
                            try {
                                activate(profile.id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: IllegalStateException) {
                                onError(e.message.orEmpty())
                            }
                        }
                    }
                )
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("管理 AI 与账号设置…") }, onClick = {
                expanded = false
                onSettings()
            })
        }
    }
}

@Composable
internal fun AiSettingsPanel(store: AiProviderStore, service: SocraticAiService, onDismiss: () -> Unit) {
    val profiles by store.profiles.collectAsStateWithLifecycle()
    val active by store.active.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val browsers = remember(context) { WebAiSessionInspector(context).installedBrowsers() }
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<AiProfileConfig?>(null) }
    var deleting by remember { mutableStateOf<AiProfileConfig?>(null) }
    var templates by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    // 离开编辑页即丢弃密钥草稿，不进 SavedState，也不把已保存的密钥回填到界面。
    var secret by remember(draft?.id) { mutableStateOf("") }
    val form = draft
    val savedProfile = profiles.firstOrNull { it.id == form?.id }
    val editing = savedProfile != null
    fun perform(action: suspend () -> String) {
        message = ""
        busy = true
        scope.launch {
            try {
                message = action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                message = e.message.orEmpty()
            } catch (e: IllegalStateException) {
                message = e.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }

    fun saveForm(config: AiProfileConfig) = perform {
        store.save(config, secret)
        draft = null
        if (config.id == active.id) "已更新当前引擎" else "已保存，点击引擎名称切换使用"
    }

    val close: () -> Unit = {
        if (!busy) {
            if (form == null) onDismiss() else {
                draft = null
                message = ""
            }
        }
    }
    AlertDialog(
        onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (form == null) "AI 引擎设置" else if (editing) "编辑 AI 引擎" else "添加自定义 AI") },
        text = {
            Column(Modifier.verticalScroll(key(form?.id) { rememberScrollState() }).testTag("ai_settings"),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                    Text("使用中 · ${active.displayName}", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
                if (form == null) {
                    @Composable
                    fun ProfileRow(profile: AiProfileConfig) {
                        Row(Modifier.fillMaxWidth().clickable(enabled = !busy) {
                            perform { store.activate(profile.id); "已切换到${profile.displayName}" }
                        }.testTag("ai_select_${profile.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(profile.name, style = MaterialTheme.typography.titleSmall)
                                val detail = if (profile.type == AiProviderType.WEB_BRIDGE) {
                                    val browser = browsers.find { it.packageName == profile.preferredBrowserPackage }
                                    val binding = browser?.name ?: if (profile.preferredBrowserPackage.isBlank())
                                        "自动检测" else "浏览器已卸载，自动检测"
                                    "${profile.accountTag.ifBlank { profile.webUrl }} · $binding"
                                } else profile.model
                                if (detail.isNotEmpty()) Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            if (profile == active) Icon(Icons.Filled.Check, "使用中", tint = MaterialTheme.colorScheme.primary)
                            if (profile.type != AiProviderType.FIREBASE_DEFAULT && profile.id != AWS_CODEX_PROFILE_ID) {
                                IconButton({ draft = profile; message = "" }, enabled = !busy) {
                                    Icon(Icons.Filled.Edit, "编辑${profile.name}")
                                }
                                IconButton({ deleting = profile }, enabled = !busy) {
                                    Icon(Icons.Filled.DeleteOutline, "删除${profile.name}")
                                }
                            }
                        }
                    }
                    Text("网页订阅复用", style = MaterialTheme.typography.titleMedium)
                    val (webProfiles, apiProfiles) = profiles.partition { it.type == AiProviderType.WEB_BRIDGE }
                    webProfiles.forEach { ProfileRow(it) }
                    Text("免 API Key，使用已有网页会员或免费额度。手动复制提示词和回复。",
                        style = MaterialTheme.typography.bodySmall)
                    val sites = AiProviderStore.templates.filter { it.type == AiProviderType.WEB_BRIDGE }
                    sites.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { site ->
                                val host = site.webUrl.toHttpUrlOrNull()?.host
                                val saved = active.takeIf { it.webUrl.toHttpUrlOrNull()?.host == host }
                                    ?: webProfiles.firstOrNull { it.webUrl.toHttpUrlOrNull()?.host == host }
                                FilterChip(selected = saved == active, enabled = !busy, modifier = Modifier.weight(1f),
                                    label = { Text(site.name.removeSuffix(" 网页版")) },
                                    onClick = {
                                        perform {
                                            val choice = saved ?: site.copy(id = UUID.randomUUID().toString())
                                            if (saved == null) store.save(choice)
                                            store.activate(choice.id)
                                            "已启用 ${choice.displayName}"
                                        }
                                    })
                            }
                        }
                    }
                    if (active.type == AiProviderType.WEB_BRIDGE) {
                        TextButton({
                            draft = active.copy(id = UUID.randomUUID().toString(), webAccountHint = "",
                                webAccountLabel = "", preferredBrowserPackage = "")
                            message = ""
                        }, enabled = !busy) { Text("+ 添加同站点新账号") }
                        key(active.id) {
                            WebAiChecks(active, service, browsers, busy, ::perform, save = { updated ->
                                perform {
                                    store.save(updated)
                                    "已保存网页账号设置"
                                }
                            })
                        }
                    }
                    TextButton({
                        draft = AiProfileConfig(UUID.randomUUID().toString(), "", AiProviderType.WEB_BRIDGE)
                        message = ""
                    }, enabled = !busy) { Text("+ 自定义 HTTPS 网页（Kimi、豆包等）") }
                    HorizontalDivider()
                    Text("API 直连", style = MaterialTheme.typography.titleMedium)
                    Text("自动收发，无需粘贴。内置默认可直接用，外部接口需 API Key，费用与网页会员分开。",
                        style = MaterialTheme.typography.bodySmall)
                    apiProfiles.forEach { ProfileRow(it) }
                    OutlinedButton({
                        draft = AiProviderStore.templates[1].copy(id = UUID.randomUUID().toString())
                        message = ""
                    }, Modifier.fillMaxWidth(), enabled = !busy) { Text("+ 添加自定义 AI") }
                    TextButton({ perform { store.restoreDefault(); "已恢复内置默认引擎" } }, enabled = !busy) { Text("恢复默认") }
                } else {
                    val web = form.type == AiProviderType.WEB_BRIDGE
                    Box {
                        OutlinedButton({ templates = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("选择类型或套用预设")
                        }
                        DropdownMenu(templates, { templates = false }) {
                            AiProviderStore.templates.sortedBy { it.type != AiProviderType.WEB_BRIDGE }.forEach { preset ->
                                if (preset.id == "chatgpt-web" || preset.type == AiProviderType.FIREBASE_DEFAULT) {
                                    Text(if (preset.type == AiProviderType.WEB_BRIDGE) "网页订阅复用" else "API 直连",
                                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                }
                                DropdownMenuItem(text = { Text(preset.name) }, onClick = {
                                    templates = false
                                    secret = ""
                                    message = ""
                                    if (preset.type == AiProviderType.FIREBASE_DEFAULT) perform {
                                        store.restoreDefault()
                                        draft = null
                                        "已恢复内置默认引擎"
                                    } else draft = preset.copy(id = form.id)
                                })
                            }
                        }
                    }
                    Text(when (form.type) {
                        AiProviderType.WEB_BRIDGE -> "网页协同 · 手动复制和粘贴，无需密钥"
                        AiProviderType.GEMINI_API -> "Gemini API · 支持文字、图片和录音"
                        else -> "OpenAI 兼容 API · 支持文字和图片"
                    }, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(form.name, { draft = form.copy(name = it); message = "" },
                        Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("引擎名称") })
                    if (web) {
                        WebAiChecks(form, service, browsers, busy, ::perform, onDraft = {
                            draft = it
                            message = ""
                        }, save = ::saveForm, onBrowserSelected = { packageName ->
                            draft = form.copy(preferredBrowserPackage = packageName)
                            message = ""
                            if (savedProfile?.type == AiProviderType.WEB_BRIDGE) perform {
                                store.save(savedProfile.copy(preferredBrowserPackage = packageName))
                                "已保存浏览器选择"
                            }
                        })
                    } else {
                        OutlinedTextField(form.baseUrl, {
                            secret = ""
                            draft = form.copy(baseUrl = it)
                            message = ""
                        }, Modifier.fillMaxWidth().testTag("ai_address"), enabled = !busy, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            label = { Text("接口地址（Base URL）") })
                        OutlinedTextField(form.model, { draft = form.copy(model = it); message = "" },
                            Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("模型名称") })
                        OutlinedTextField(secret, { secret = it; message = "" },
                            Modifier.fillMaxWidth().testTag("ai_key"), enabled = !busy, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation(), label = { Text("API Key") })
                        Text(if (editing) "留空保留原密钥。更换类型或地址需重新输入。"
                            else "仅在本机加密保存。测试会向填写的地址发送密钥和一道测试题。",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton({ perform { service.testConnection(form, secret).second } }, enabled = !busy) {
                            Text("测试连接")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                if (busy) LinearProgressIndicator()
                if (message.isNotEmpty()) {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text(message, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row {
                    TextButton(close, enabled = !busy) { Text(if (form == null) "完成" else "取消") }
                    if (form != null) Button({ saveForm(form) }, enabled = !busy) { Text("保存") }
                }
            }
        }
    )
    deleting?.let { profile ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除${profile.name}？") },
            text = { Text("本机配置和密钥会一起删除。删除当前引擎后将使用内置默认引擎。") },
            confirmButton = { TextButton({
                deleting = null
                perform { store.delete(profile.id); "已删除引擎" }
            }) { Text("确认删除") } },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } }
        )
    }
}

private const val TEST_PROMPT = """请只回复 JSON：{"passed":true,"feedback":"连接测试通过"}"""

@Composable
private fun WebAiChecks(
    profile: AiProfileConfig,
    service: SocraticAiService,
    browsers: List<WebBrowser>,
    busy: Boolean,
    perform: (suspend () -> String) -> Unit,
    onDraft: ((AiProfileConfig) -> Unit)? = null,
    save: (AiProfileConfig) -> Unit,
    onBrowserSelected: (String) -> Unit = { save(profile.copy(preferredBrowserPackage = it)) }
) {
    val context = LocalContext.current
    val inspector = remember(context) { WebAiSessionInspector(context) }
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val google = isGoogleAiUrl(profile.webUrl)
    val change = onDraft ?: save
    // 输入中的数字可能是邮箱首字符，只有已保存或点选的槽位才隐藏在邮箱框外。
    var typedHint by remember(profile.webUrl, if (onDraft == null) profile.webAccountHint else null) {
        mutableStateOf<String?>(null)
    }
    var label by remember(profile.webAccountLabel) { mutableStateOf(profile.webAccountLabel) }
    var session by remember(profile.webUrl, profile.preferredBrowserPackage) {
        mutableStateOf(profile.webUrl.toHttpUrlOrNull()?.takeIf { it.isHttps }?.let {
            inspector.inspect(it.toString(), profile.preferredBrowserPackage)
        })
    }
    var confirmingClear by remember { mutableStateOf(false) }
    var workspace by remember { mutableStateOf<AiProfileConfig?>(null) }
    var testing by remember(profile) { mutableStateOf(false) }
    var passed by remember(profile) { mutableStateOf(false) }
    val inside = profile.webOpenMode == WebAiOpenMode.IN_APP_WORKSPACE

    fun open(testReply: Boolean) = perform {
        val site = profile.validated()
        testing = testReply
        passed = false
        if (testReply) clipboard.copyWebPrompt(TEST_PROMPT)
        if (inside) {
            workspace = site
            ""
        } else {
            val result = WebAiLauncher(context).open(site.resolvedWebLaunchUrl(), site.preferredBrowserPackage)
            if (testReply) "测试题已复制。$result" else result
        }
    }

    fun verify(raw: String) {
        require(raw.trim() != TEST_PROMPT) { "剪贴板中仍是提示词，请复制网页 AI 的回复。" }
        val json = WebAiResponseParser.parse(AiTask.REVIEW, raw)
        require(json.opt("passed") == true && json.opt("feedback") == "连接测试通过") {
            "回复与测试题不符，请复制完整 JSON 回复。"
        }
        testing = false
        passed = true
    }

    if (onDraft != null) {
        OutlinedTextField(profile.webUrl, { onDraft(profile.copy(webUrl = it)) }, Modifier.fillMaxWidth().testTag("ai_address"),
            enabled = !busy, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            trailingIcon = { TextButton({ open(false) }, enabled = !busy) { Text("打开测试") } },
            label = { Text("网页地址") })
    }
    Text("账号与浏览器记忆", style = MaterialTheme.typography.titleSmall)
    Text("指定浏览器（记住选择）", style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(profile.preferredBrowserPackage.isBlank(), { onBrowserSelected("") },
            { Text("自动检测") }, enabled = !busy)
        browsers.forEach { browser ->
            FilterChip(profile.preferredBrowserPackage == browser.packageName,
                { onBrowserSelected(browser.packageName) },
                { Text(browser.name) }, enabled = !busy)
        }
    }
    if (google) {
        Text("浏览器登了多个 Google 账号时，默认常进 0 号免费账号。可点选账号 1、2 或填订阅邮箱，启悱会永久记住。",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (slot in listOf("", "0", "1", "2", "3")) {
                FilterChip(if (slot.isEmpty()) profile.webAccountHint.isBlank() else profile.accountSlot == slot,
                    onClick = {
                        typedHint = null
                        change(profile.copy(webAccountHint = slot))
                    }, enabled = !busy, label = { Text(if (slot.isEmpty()) "默认" else "账号 $slot (u/$slot)") })
            }
        }
    } else {
        Text("账号备注仅用于区分配置。请在所选浏览器里登录对应账号。", style = MaterialTheme.typography.bodySmall)
    }
    val savedText = if (google && profile.accountSlot != null) "" else profile.webAccountHint
    OutlinedTextField(typedHint ?: savedText, {
        typedHint = it
        onDraft?.invoke(profile.copy(webAccountHint = it))
    }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (google) KeyboardType.Email else KeyboardType.Text),
        label = { Text(if (google) "或指定 Google 订阅邮箱" else "账号备注（如 Plus 主号 / 工作号）") })
    OutlinedTextField(label, {
        label = it
        onDraft?.invoke(profile.copy(webAccountLabel = it))
    }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text("账号别名（可选）") })
    Button({ save(profile.copy(webAccountHint = typedHint ?: profile.webAccountHint, webAccountLabel = label)) }, enabled = !busy) {
        Text("保存账号设置")
    }
    if (google) {
        OutlinedButton({ perform {
            WebAiLauncher(context).open(buildGoogleAccountChooserUrl(profile.webUrl), profile.preferredBrowserPackage)
        } }, enabled = !busy) { Text("打开账号选择页（核对订阅号）") }
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("测试与登录态验证", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!inside, { change(profile.copy(webOpenMode = WebAiOpenMode.CUSTOM_TABS)) },
                    { Text("浏览器（推荐）") }, enabled = !busy)
                FilterChip(inside, { change(profile.copy(webOpenMode = WebAiOpenMode.IN_APP_WORKSPACE)) },
                    { Text("内置工作台") }, enabled = !busy)
            }
            session?.let { status ->
                Text(status.customTabsBrowserName?.let { "✅ 已检测到 $it · 可复用浏览器登录态，请在网页核对账号。" }
                    ?: "未检测到内嵌标签页，将尝试复用浏览器登录态。", style = MaterialTheme.typography.bodySmall)
                Text(status.cookieLabel, style = MaterialTheme.typography.bodySmall)
            }
            if (inside) Text("与浏览器分开登录。遇到登录限制，请点「浏览器打开」。",
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton({ perform { service.testConnection(profile, "").second } },
                Modifier.fillMaxWidth(), enabled = !busy) { Text("测试连通性") }
            Button({ open(false) }, Modifier.fillMaxWidth(), enabled = !busy) {
                Text("打开并验证登录态")
            }
            OutlinedButton({ open(true) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("测试复制与回复解析") }
            if (testing) {
                Text("在网页发送已复制的测试题，再复制完整回复。", style = MaterialTheme.typography.bodySmall)
                Button({ perform { verify(clipboard.readWebReply()); "" } }, enabled = !busy) { Text("粘贴并校验") }
            }
            if (passed) Text("✅ 网页 AI 全流程测试通过", color = MaterialTheme.colorScheme.primary)
            TextButton({ confirmingClear = true }, enabled = !busy) { Text("清除内置工作台登录态") }
        }
    }
    workspace?.let { site ->
        WebAiWorkspaceDialog(site, if (testing) TEST_PROMPT else null, { verify(it) }) {
            session = inspector.inspect(site.webUrl, site.preferredBrowserPackage)
            workspace = null
        }
    }
    if (confirmingClear) {
        AlertDialog(onDismissRequest = { confirmingClear = false },
            title = { Text("清除工作台所有网站的 Cookie？") },
            text = { Text("所有启悱账号共享工作台。只清除 Cookie，保留网页本地存储。浏览器和 API 密钥不受影响。") },
            confirmButton = {
                TextButton({
                    inspector.clearCookies { session = session?.copy(inAppCookiePresent = false) }
                    confirmingClear = false
                }) { Text("确认清除") }
            },
            dismissButton = { TextButton({ confirmingClear = false }) { Text("取消") } })
    }
}
