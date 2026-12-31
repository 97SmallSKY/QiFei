package com.example

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.core.content.FileProvider
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDiagnosticLogger
import com.example.data.DiagnosticLogUploader
import com.example.ui.screens.CrystalArchiveScreen
import com.example.ui.theme.QiFeiTheme
import com.example.update.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Pipe
import okio.buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalTestApi::class)
class AppUpdateTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val feedUrl = "https://updates.invalid/latest.json"
    private val githubUrl = "https://api.github.com/repos/97SmallSKY/QiFei/releases/latest"
    private val apkUrl = "https://updates.invalid/qifei.apk"
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val feed = """
        {"versionCode":3,"versionName":"1.3.0","tag":"v1.3.0","notes":"支持应用内更新",
         "apkUrl":"$apkUrl","sha256":"$hash"}
    """.trimIndent()
    private val github = """
        {"tag_name":"v1.3.0","body":"支持应用内更新","assets":[
          {"name":"changes.txt","browser_download_url":"https://github.com/changes.txt"},
          {"name":"unsafe.apk","browser_download_url":"http://github.com/unsafe.apk"},
          {"name":"qifei.apk","browser_download_url":"https://github.com/qifei.apk","digest":"sha256:$hash"}
        ]}
    """.trimIndent()
    private val settings = AppUpdateSettings(customFeedUrl = feedUrl, customToken = "fixture")
    private val requests = mutableListOf<Request>()
    private val redirects = mutableMapOf<String, String>()
    private var feedResponse = feed
    private var githubResponse = github
    private var offline = false
    private var apkBody = "abc".toResponseBody()
    private val client = UpdateClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        val url = request.url.toString()
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        redirects[url]?.let { destination ->
            return@addInterceptor response.code(302).message("Found").header("Location", destination)
                .body("".toResponseBody()).build()
        }
        val body = when (url) {
            feedUrl -> if (offline) throw IOException("服务不可达") else feedResponse
            githubUrl -> githubResponse
            apkUrl -> return@addInterceptor response.code(200).message("OK").body(apkBody).build()
            else -> "abc"
        }
        response.code(200).message("OK").body(body.toResponseBody()).build()
    }.build())

    @Before
    fun resetSettings() {
        shadowOf(context.packageManager).setCanRequestPackageInstalls(false)
        runBlocking { context.updatePreferences.edit { it.clear() } }
    }

    @Test
    fun versionSegmentsAreNumericAndMissingZeroesPrefixesAndPrereleaseLabelsAreIgnored() {
        assertTrue(compareSemanticVersions("1.3.0", "1.2.0") > 0)
        assertTrue(compareSemanticVersions("1.0", "v1.2.0") < 0)
        assertTrue(compareSemanticVersions("V1.10.0-rc.1", "1.3.0") > 0)
        assertEquals(0, compareSemanticVersions("v1.3.0-beta.2", "1.3"))
        assertEquals(0, compareSemanticVersions("1.0", "1.0.0"))
    }

    @Test
    fun positiveVersionCodeWinsAndEqualOrAbsentCodesUseVersionName() {
        val remote = requireNotNull(parseSelfHostedFeed(feed))
        assertTrue(isRemoteNewer("2.0", 2, remote))
        assertFalse(isRemoteNewer("1.0", 4, remote))
        assertTrue(isRemoteNewer("1.2.0", 3, remote))
        assertFalse(isRemoteNewer("1.3.0", 3, remote))
        assertTrue(isRemoteNewer("1.2.0", 4, remote.copy(versionCode = 0)))
        assertTrue(isRemoteNewer("1.2.0", 4, remote.copy(versionCode = null)))
        assertFalse(isRemoteNewer("1.3", 2, remote.copy(versionCode = null)))
    }

    @Test
    fun releaseTimestampsAcceptSecondsMillisecondsAndExplicitTimeZones() {
        val instant = 1_798_392_389_000L
        for (value in listOf(1798392389, 1798392389.0, instant, " 1798392389 ", "$instant",
            "2026-12-27T17:26:29Z", "2026-12-28T01:26:29+08:00", "2026-12-28T01:26:29+0800",
            "2026-12-27T12:26:29-05:00")) {
            assertEquals(value.toString(), instant, parseReleaseTimestamp(value))
        }
        assertEquals(instant + 123, parseReleaseTimestamp("2026-12-27T17:26:29.123Z"))
        assertEquals(instant + 100, parseReleaseTimestamp("2026-12-27T17:26:29.1Z"))
        assertEquals(instant + 456, parseReleaseTimestamp("2026-12-27T17:26:29.45678Z"))
        for (invalid in listOf(null, JSONObject.NULL, "", " ", 0, -1, "-1", false, "invalid",
            "2026-02-29T01:00:00Z", "2026-12-27T17:26:29+24:00", "2026-12-27T17:26:29-0560")) {
            assertNull(invalid.toString(), parseReleaseTimestamp(invalid))
        }
    }

    @Test
    fun feedsKeepLegacyReleasesAndPreferPublishedTimeOverFallbacks() {
        val published = "2026-12-27T17:26:29Z"
        assertNull(requireNotNull(parseSelfHostedFeed(feed)).publishedAtEpochMs)
        val custom = JSONObject(feed).put("published_at", 1700000000)
        assertEquals(1_700_000_000_000L, parseSelfHostedFeed(custom.toString())?.publishedAtEpochMs)
        custom.put("publishedAt", " ")
        assertEquals(1_700_000_000_000L, parseSelfHostedFeed(custom.toString())?.publishedAtEpochMs)
        custom.put("publishedAt", published)
        assertEquals(1_798_392_389_000L, parseSelfHostedFeed(custom.toString())?.publishedAtEpochMs)

        val release = JSONObject(github).put("created_at", "2026-12-27T17:26:28Z")
        assertEquals(1_798_392_388_000L, parseGitHubRelease(release.toString())?.publishedAtEpochMs)
        release.put("published_at", published)
        assertEquals(1_798_392_389_000L, parseGitHubRelease(release.toString())?.publishedAtEpochMs)
    }

    @Test
    fun selfHostedFeedRequiresAnHttpsApk() {
        assertEquals(
            RemoteReleaseInfo(3, "1.3.0", "v1.3.0", "支持应用内更新", apkUrl, hash, "自有服务器"),
            parseSelfHostedFeed(feed)
        )
        assertNull(parseSelfHostedFeed(feed.replace("https://", "http://")))
        assertNull(parseSelfHostedFeed(feed.replace(apkUrl, "https://")))
        assertNull(parseSelfHostedFeed("""{"versionName":"1.3.0"}"""))
        assertNull(parseSelfHostedFeed("invalid json"))
    }

    @Test
    fun githubSelectsOnlyAnHttpsApkAndReadsTheAssetDigest() {
        assertEquals(
            RemoteReleaseInfo(null, "1.3.0", "v1.3.0", "支持应用内更新", "https://github.com/qifei.apk", hash, "GitHub"),
            parseGitHubRelease(github)
        )
        assertNull(parseGitHubRelease(github.replace("https://", "http://")))
        assertNull(parseGitHubRelease(github.replace(".apk", ".zip")))
        assertNull(parseGitHubRelease("""{"tag_name":"v1.3.0","assets":[]}"""))
    }

    @Test
    fun verificationAcceptsUppercaseSha256AndDeletesTamperedAndEmptyFiles() {
        val file = File(context.cacheDir, "download.apk.part")
        file.writeText("abc")
        assertEquals(hash, sha256Hex(file))
        assertTrue(verifyDownloadedApk(file, hash.uppercase()))
        assertTrue(file.exists())
        file.appendText("!")
        assertFalse(verifyDownloadedApk(file, hash))
        assertFalse(file.exists())
        file.createNewFile()
        assertFalse(verifyDownloadedApk(file, null))
        assertFalse(file.exists())
    }

    @Test
    fun updateSettingsSurviveReopeningAndStartupHonorsTheSixHourCooldown() = runBlocking {
        val store = AppUpdateStore(context)
        val defaults = store.settings.first()
        val checkedAt = 1_800_000_000_000L
        val nextCheck = checkedAt + 6 * 60 * 60 * 1000L
        assertTrue(defaults.canCheckOnStartup(checkedAt))
        assertEquals("", defaults.lastRemoteVersionName)
        assertEquals(0L, defaults.lastRemotePublishedAtEpochMs)
        assertEquals(UpdateSourceMode.AUTO, defaults.sourceMode)
        assertTrue(defaults.customFeedUrl.isEmpty() && defaults.customToken.isEmpty())
        assertTrue(defaults.effectiveFeedUrl == BuildConfig.QIFEI_UPDATE_FEED_URL.trim())
        store.setServer(feedUrl, "fixture")
        store.setSourceMode(UpdateSourceMode.SELF_HOSTED)
        store.setLastCheck(checkedAt)
        store.setLastRemoteRelease("1.5.0", 1_798_392_389_000L)
        store.setSkippedVersion("1.4.0")
        val saved = AppUpdateStore(context).settings.first()
        assertEquals(UpdateSourceMode.SELF_HOSTED, saved.sourceMode)
        assertTrue(saved.effectiveFeedUrl == feedUrl && saved.customToken == "fixture")
        assertEquals("1.4.0", saved.skippedVersion)
        assertEquals(checkedAt, saved.lastCheckEpochMs)
        assertEquals("1.5.0", saved.lastRemoteVersionName)
        assertEquals(1_798_392_389_000L, saved.lastRemotePublishedAtEpochMs)
        store.setLastRemoteRelease("1.6.0", -1L)
        assertEquals(0L, store.settings.first().lastRemotePublishedAtEpochMs)
        assertFalse(saved.canCheckOnStartup(nextCheck - 1))
        assertTrue(saved.canCheckOnStartup(nextCheck))
        store.setAutoCheck(false)
        assertFalse(AppUpdateStore(context).settings.first().canCheckOnStartup(nextCheck))
    }

    @Test
    fun autoFallsBackToGitHubWithoutForwardingCredentialsToTheApiOrTheApk() {
        offline = true
        val release = client.check(settings)
        assertEquals("GitHub", release.sourceLabel)
        client.newApkCall(settings, release).execute().close()
        assertEquals(listOf(feedUrl, githubUrl, release.apkUrl), requests.map { it.url.toString() })
        assertEquals(listOf("Bearer fixture", null, null), requests.map { it.header("Authorization") })
    }

    @Test
    fun autoChecksBothSourcesAndChoosesTheNewerGitHubApkWithoutCredentials() {
        feedResponse = feed.replace("1.3.0", "1.4.0")
        githubResponse = github.replace("1.3.0", "1.7.0")
        val release = client.check(settings)
        assertEquals("1.7.0", release.versionName)
        assertEquals("GitHub", release.sourceLabel)
        client.newApkCall(settings, release).execute().close()
        assertEquals(listOf(feedUrl, githubUrl, release.apkUrl), requests.map { it.url.toString() })
        assertEquals(listOf("Bearer fixture", null, null), requests.map { it.header("Authorization") })
    }

    @Test
    fun autoKeepsNewerSelfHostedFeedAndToleratesOnlyOneFailedSource() {
        feedResponse = feed.replace("1.3.0", "1.10.0")
        githubResponse = github.replace("1.3.0", "1.9.0")
        assertEquals("1.10.0", client.check(settings).versionName)
        githubResponse = "{}"
        assertEquals("1.10.0", client.check(settings).versionName)
        offline = true
        assertThrows(IOException::class.java) { client.check(settings) }
        assertEquals(List(3) { listOf(feedUrl, githubUrl) }.flatten(), requests.map { it.url.toString() })
    }

    @Test
    fun equalVersionsPreferSelfHostedAndOnlyAuthenticateTheExactFeedOrigin() {
        val release = client.check(settings)
        assertEquals("自有服务器", release.sourceLabel)
        assertEquals(listOf(feedUrl, githubUrl), requests.map { it.url.toString() })
        for (url in listOf(apkUrl, "https://updates.invalid:8443/qifei.apk",
            "https://cdn.updates.invalid/qifei.apk", "https://github.com/qifei.apk")) {
            client.newApkCall(settings, release.copy(apkUrl = url)).execute().close()
        }
        assertEquals(listOf("Bearer fixture", null, "Bearer fixture", null, null, null),
            requests.map { it.header("Authorization") })
    }

    @Test
    fun explicitSourceNeverFallsBackAndPlaintextFeedIsNeverRequested() {
        offline = true
        val selfHosted = settings.copy(sourceMode = UpdateSourceMode.SELF_HOSTED)
        assertThrows(IOException::class.java) { client.check(selfHosted) }
        assertThrows(IOException::class.java) { client.check(selfHosted.copy(customFeedUrl = "http://updates.invalid")) }
        assertEquals(feedUrl, requests.single().url.toString())
        assertEquals("GitHub", client.check(settings.copy(sourceMode = UpdateSourceMode.GITHUB)).sourceLabel)
        assertEquals(githubUrl, requests.last().url.toString())
        assertNull(requests.last().header("Authorization"))
    }

    @Test
    fun crossOriginRedirectRemovesAuthorizationAndHttpDowngradeIsBlocked() {
        val release = requireNotNull(parseSelfHostedFeed(feed))
        val destination = "https://cdn.invalid/release.apk"
        redirects[apkUrl] = destination
        client.newApkCall(settings, release).execute().use { assertEquals("abc", requireNotNull(it.body).string()) }
        assertEquals(listOf(apkUrl, destination), requests.map { it.url.toString() })
        assertEquals(listOf("Bearer fixture", null), requests.map { it.header("Authorization") })
        redirects[apkUrl] = "http://cdn.invalid/release.apk"
        assertThrows(IOException::class.java) { client.newApkCall(settings, release).execute().close() }
        assertEquals(listOf(apkUrl, destination, apkUrl), requests.map { it.url.toString() })
    }

    @Test
    fun evenAnExplicitGitHubFeedAndItsRedirectsCannotReceiveThePrivateToken() {
        val target = "https://api.github.com/private/latest.json"
        redirects[target] = feedUrl
        client.check(settings.copy(customFeedUrl = target))
        assertEquals(listOf(target, feedUrl, githubUrl), requests.map { it.url.toString() })
        assertTrue(requests.all { it.header("Authorization") == null })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun withNewRelease(test: suspend (AppUpdateManager) -> Unit) = runBlocking {
        feedResponse = feed.replace("1.3.0", "1.4.0")
            .replace("\"versionCode\":3", "\"versionCode\":${BuildConfig.VERSION_CODE + 1}")
        AppUpdateStore(context).setServer(feedUrl, "fixture")
        Dispatchers.setMain(Dispatchers.Unconfined)
        val manager = AppUpdateManager(context, client)
        try {
            withTimeout(10_000) { test(manager) }
        } finally {
            manager.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun successfulChecksSaveBothNewAndCurrentReleasesAndClearMissingTimes() = withNewRelease { manager ->
        val remote = JSONObject(feedResponse).put("versionName", "9.0.0").put("publishedAt", 1798392389)
        feedResponse = remote.toString()
        manager.checkOnStartup()
        manager.uiState.first { it.phase == UpdatePhase.AVAILABLE }
        val newer = manager.settings.first()
        assertEquals("9.0.0", newer.lastRemoteVersionName)
        assertEquals(1_798_392_389_000L, newer.lastRemotePublishedAtEpochMs)

        remote.put("versionName", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE)
        feedResponse = remote.put("publishedAt", 1700000000).toString()
        manager.checkNow()
        manager.uiState.first { it.phase == UpdatePhase.IDLE }
        val current = manager.settings.first()
        assertEquals(BuildConfig.VERSION_NAME, current.lastRemoteVersionName)
        assertEquals(1_700_000_000_000L, current.lastRemotePublishedAtEpochMs)

        remote.remove("publishedAt")
        feedResponse = remote.toString()
        manager.checkNow()
        manager.uiState.first { it.phase == UpdatePhase.IDLE }
        assertEquals(0L, manager.settings.first().lastRemotePublishedAtEpochMs)
    }

    @Test
    fun startupPromptsOnceAndSkippingStillAllowsAManualCheck() = withNewRelease { manager ->
        manager.checkOnStartup()
        assertTrue(manager.uiState.first { it.phase == UpdatePhase.AVAILABLE }.showDialog)
        manager.skipVersion()
        manager.settings.first { it.skippedVersion == "1.4.0" }
        assertFalse(manager.uiState.value.showDialog)
        val reopened = AppUpdateManager(context, client)
        try {
            reopened.checkOnStartup()
            reopened.uiState.first { it.phase == UpdatePhase.IDLE }
            assertEquals(2, requests.size)
            AppUpdateStore(context).setLastCheck(0)
            reopened.checkOnStartup()
            assertFalse(reopened.uiState.first { it.phase == UpdatePhase.AVAILABLE }.showDialog)
            reopened.checkNow()
            val manual = reopened.uiState.first { it.phase == UpdatePhase.AVAILABLE }
            assertEquals("1.4.0", manual.release?.versionName)
            assertEquals(6, requests.size)
        } finally {
            reopened.viewModelScope.cancel()
        }
    }

    @Test
    fun blankUpdateTokenUsesTheLogOverrideWithoutSavingOrSendingItToGitHub() = withNewRelease { manager ->
        val uploader = DiagnosticLogUploader(context)
        uploader.setServer("https://logs.invalid", "log-fixture")
        try {
            AppUpdateStore(context).setServer(feedUrl, "")
            offline = true
            manager.checkNow()
            manager.uiState.first { it.phase == UpdatePhase.IDLE }
            assertEquals(listOf("Bearer log-fixture", null), requests.map { it.header("Authorization") })
            assertTrue(manager.settings.first().customToken.isEmpty())
        } finally {
            uploader.setServer("", "")
        }
    }

    @Test
    fun cancellationRemovesThePartialFileAndNeverStartsAnInstaller() = withNewRelease { manager ->
        val pipe = Pipe(1024)
        apkBody = pipe.source.buffer().asResponseBody(contentLength = 6)
        manager.checkNow()
        manager.uiState.first { it.phase == UpdatePhase.AVAILABLE }
        pipe.sink.buffer().use { sink ->
            manager.downloadAndInstall()
            sink.writeUtf8("abc").flush()
            val progress = manager.uiState.first { it.downloadedBytes == 3L }
            assertEquals(50, progress.percent)
            assertTrue(File(context.cacheDir, "apk_updates/qifei-1.4.0.apk.part").isFile)
            manager.cancelDownload()
        }
        manager.uiState.first { it.phase == UpdatePhase.AVAILABLE }
        assertTrue(File(context.cacheDir, "apk_updates").listFiles()!!.isEmpty())
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun badDigestDeletesThePartialFileAndOffersRetryEvenWhenInstallationIsAllowed() = withNewRelease { manager ->
        shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
        apkBody = "tampered".toResponseBody()
        manager.checkNow()
        manager.uiState.first { it.phase == UpdatePhase.AVAILABLE }
        manager.downloadAndInstall()
        val failed = manager.uiState.first { it.phase == UpdatePhase.FAILED }
        assertTrue(failed.message.contains("SHA-256"))
        assertNotNull(failed.release)
        assertTrue(File(context.cacheDir, "apk_updates").listFiles()!!.isEmpty())
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun verifiedDownloadWaitsForPermissionThenOpensTheInstallerWithoutRedownloading() = withNewRelease { manager ->
        val permissions = shadowOf(context.packageManager)
        val logger = AppDiagnosticLogger.get(context)
        val directory = File(context.cacheDir, "apk_updates").apply { mkdirs() }
        File(directory, "qifei-1.0.apk").writeText("old")
        manager.checkNow()
        manager.uiState.first { it.phase == UpdatePhase.AVAILABLE }
        manager.downloadAndInstall()
        manager.uiState.first { it.phase == UpdatePhase.NEEDS_PERMISSION }
        assertNull(shadowOf(context).nextStartedActivity)
        val apk = directory.listFiles()!!.single()
        assertEquals("qifei-1.4.0.apk", apk.name)
        assertEquals("abc", apk.readText())
        permissions.setCanRequestPackageInstalls(true)
        manager.refreshInstallPermission()
        manager.uiState.first { it.phase == UpdatePhase.READY }
        manager.install()
        val installer = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, installer.action)
        assertEquals("application/vnd.android.package-archive", installer.type)
        assertEquals("content://${context.packageName}.fileprovider/apk_updates/${apk.name}", installer.dataString)
        val authority = "${context.packageName}.fileprovider"
        assertEquals(FileProvider.getUriForFile(context, authority, apk), installer.data)
        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(context, authority, File(context.cacheDir, "outside.apk"))
        }
        assertTrue(installer.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(installer.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(listOf(feedUrl, githubUrl, apkUrl), requests.map { it.url.toString() })
        val entries = logger.readRecent().filter { it.tag == "Update" }
        assertTrue(entries.isNotEmpty())
        assertFalse(entries.any { "updates.invalid" in it.toString() || "fixture" in it.toString() })
    }

    @Test
    fun notesSettingsExposeTheInstallPermissionAndUpdatePanel() = runComposeUiTest {
        setContent {
            QiFeiTheme {
                CrystalArchiveScreen(null, emptyList(), null, true, {}, {}, { _, _ -> }, {})
            }
        }
        onNodeWithTag("archive_settings").performClick()
        onNodeWithTag("perm_row_install_button").assertHasClickAction()
        onNodeWithTag("archive_updates").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5000) { onAllNodesWithText("立即检查更新").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})").assertExists()
        onNodeWithText("本机安装 · ", substring = true).assertExists()
        onNodeWithText("应用打包 · ${formatUpdateTimestamp(BuildConfig.APP_BUILD_TIME_MS)}").assertExists()
        onNodeWithText("上次检查 · 尚未检查").assertExists()
        for (option in listOf("自动优先自建", "自建服务器", "GitHub", "启动时自动检查更新", "立即检查更新")) {
            onNodeWithText(option).assertHasClickAction()
        }
    }

    @Test
    fun panelOnlyUsesOnlinePublicationTimeForTheInstalledVersion() = runComposeUiTest {
        val store = AppUpdateStore(context)
        val published = 1_798_392_389_000L
        runBlocking { store.setLastRemoteRelease("9.0.0", published) }
        setContent { QiFeiTheme { AppUpdatePanel(onDismiss = {}) } }
        waitUntil(timeoutMillis = 5000) {
            onAllNodesWithText("应用打包 · ", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("版本发布 · ", substring = true).assertDoesNotExist()
        runBlocking { store.setLastRemoteRelease("v${BuildConfig.VERSION_NAME}", published) }
        waitUntil(timeoutMillis = 5000) {
            onAllNodesWithText("版本发布 · ${formatUpdateTimestamp(published)}").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("应用打包 · ", substring = true).assertDoesNotExist()
    }

    @Test
    fun updateDialogShowsNotesAndActionsThenOffersCancellationDuringDownload() = runComposeUiTest {
        val published = 1_798_392_389_000L
        val release = requireNotNull(parseSelfHostedFeed(feed)).copy(publishedAtEpochMs = published)
        val state = mutableStateOf(UpdateUiState(phase = UpdatePhase.AVAILABLE, release = release, showDialog = true))
        setContent { QiFeiTheme { AppUpdateDialog(state = state.value) } }
        onNodeWithText("发现新版本").assertExists()
        onNodeWithText(release.sourceLabel).assertExists()
        onNodeWithText("发布时间 · ${formatUpdateTimestamp(published)}").assertExists()
        onNodeWithText(release.notes).assertExists()
        for (action in listOf("立即下载并安装", "稍后再说", "跳过此版本")) {
            onNodeWithText(action).assertHasClickAction()
        }
        runOnIdle {
            state.value = state.value.copy(phase = UpdatePhase.DOWNLOADING, downloadedBytes = 1_048_576, totalBytes = 2_097_152)
        }
        onNodeWithText("取消下载").assertHasClickAction()
        onNodeWithText("50%", substring = true).assertExists()
    }

    @Test
    fun unknownSourcesAuthorizationTargetsThisAppAndReturnsAnUpdatedPermission() {
        val permissions = shadowOf(context.packageManager)
        assertFalse(canRequestPackageInstalls(context))
        openInstallPermissionSettings(context)
        val opened = shadowOf(context).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, opened.action)
        assertEquals("package:${context.packageName}", opened.dataString)
        permissions.setCanRequestPackageInstalls(true)
        assertTrue(canRequestPackageInstalls(context))
    }

    @Test
    fun mergedManifestAllowsInstallationWithoutHighRiskPermissions() {
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
        val permissions = context.packageManager.getPackageInfo(context.packageName, flags).requestedPermissions.orEmpty()
        assertTrue("android.permission.REQUEST_INSTALL_PACKAGES" in permissions)
        for (name in listOf("BIND_ACCESSIBILITY_SERVICE", "BIND_NOTIFICATION_LISTENER_SERVICE",
            "READ_EXTERNAL_STORAGE", "READ_MEDIA_IMAGES", "QUERY_ALL_PACKAGES")) {
            assertFalse(name, "android.permission.$name" in permissions)
        }
    }
}
