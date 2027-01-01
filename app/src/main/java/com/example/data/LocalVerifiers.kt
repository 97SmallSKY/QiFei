package com.example.data

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ai.AiInsightHistoryEntry
import com.example.ai.AiTask
import com.example.ai.recentInsights
import com.example.ai.PendingWebReply
import com.example.ai.WEB_REPLY_TTL_MS
import com.example.data.DiagnosticEvent.SLEEP_MISSED
import com.example.data.DiagnosticEvent.SLEEP_NO_ACCESS
import com.example.data.DiagnosticEvent.SLEEP_PASS
import com.example.data.DiagnosticEvent.SLEEP_UNAVAILABLE
import com.example.domain.PetUpdateSnapshot
import com.example.domain.SharedContentParser
import com.example.domain.SocraticState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.Security
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject

private val Context.qifeiPrefs by preferencesDataStore(name = "qifei_local_prefs")
private val KEY_DRIP_MUTED = booleanPreferencesKey("damp_drip_sound_muted")
private val KEY_GUEST_MODE_ENABLED = booleanPreferencesKey("guest_mode_enabled")
internal const val SLEEP_NOTE_LIMIT = 200

class AppLabelResolver(private val context: Context) {
    @Suppress("DEPRECATION")
    fun resolve(pkg: String): String {
        val pm = context.packageManager
        val label = try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
        return label?.takeUnless { it.isBlank() || it == pkg } ?: fallback(pkg)
    }

    companion object {
        private val labels = mapOf(
            "com.tencent.mm" to "微信", "com.tencent.mobileqq" to "QQ", "com.ss.android.ugc.aweme" to "抖音",
            "com.smile.gifmaker" to "快手", "com.kuaishou.nebula" to "快手极速版", "tv.danmaku.bili" to "哔哩哔哩",
            "com.xingin.xhs" to "小红书", "com.sina.weibo" to "微博", "com.zhihu.android" to "知乎",
            "com.taobao.taobao" to "淘宝", "com.jingdong.app.mall" to "京东", "com.xunmeng.pinduoduo" to "拼多多",
            "com.sankuai.meituan" to "美团", "com.eg.android.AlipayGphone" to "支付宝",
            "com.netease.cloudmusic" to "网易云音乐", "com.tencent.qqmusic" to "QQ音乐",
            "com.dragon.read" to "番茄小说", "com.qidian.QDReader" to "起点读书", "com.douban.frodo" to "豆瓣",
            "com.ss.android.article.news" to "今日头条", "com.tencent.qqlive" to "腾讯视频",
            "com.qiyi.video" to "爱奇艺", "com.youku.phone" to "优酷", "com.hunantv.imgo.activity" to "芒果TV",
            "com.tencent.tmgp.sgame" to "王者荣耀", "com.tencent.tmgp.pubgmhd" to "和平精英",
            "com.miHoYo.Yuanshen" to "原神", "com.miHoYo.GenshinImpact" to "原神",
            "com.miHoYo.hkrpg" to "崩坏：星穹铁道", "com.HoYoverse.hkrpgoversea" to "崩坏：星穹铁道",
            "com.android.chrome" to "Chrome 浏览器", "com.microsoft.emmx" to "Edge 浏览器",
            "com.apple.mobilesafari" to "Safari 浏览器", "com.android.browser" to "系统浏览器",
            "com.heytap.browser" to "系统浏览器", "com.huawei.browser" to "系统浏览器",
            "com.openai.chatgpt" to "ChatGPT", "com.anthropic.claude" to "Claude",
            "com.google.android.apps.bard" to "Gemini", "com.deepseek.chat" to "DeepSeek",
            "com.google.android.youtube" to "YouTube", "com.twitter.android" to "X (Twitter)",
            "com.reddit.frontpage" to "Reddit", "org.telegram.messenger" to "Telegram", "com.discord" to "Discord",
            "com.tencent.weread" to "微信读书", "com.baidu.searchbox" to "百度", "com.ss.android.ugc.aweme.lite" to "抖音极速版",
            "com.ss.android.lark" to "飞书", "com.alibaba.android.rimet" to "钉钉", "com.tencent.wework" to "企业微信"
        )

        fun fallback(pkg: String): String = labels[pkg] ?: pkg.substringAfterLast('.')
            .replace('_', ' ').replace('-', ' ').replaceFirstChar { it.titlecase() }
    }
}

data class AppUsageSummary(val packageName: String, val appName: String, val minutes: Int, val seconds: Int) {
    val description get() = "$appName（" + (if (minutes > 0) "${minutes}分钟" else "") +
        (if (seconds > 0) "${seconds}秒" else "") + "）"
}

data class DailySleepInsight(
    val dateKey: String, val cutoffLabel: String, val lastActiveTimeLabel: String?, val delayMinutes: Int,
    val violated: Boolean, val lateActiveSeconds: Long, val lateApps: List<AppUsageSummary>,
    val preSleepWindowLabel: String, val preSleepApps: List<AppUsageSummary>, val briefSummary: String,
    val capturedAtMs: Long
) {
    fun json(): JSONObject {
        fun apps(items: List<AppUsageSummary>) = JSONArray().apply {
            items.forEach { put(JSONObject().put("packageName", it.packageName).put("appName", it.appName)
                .put("minutes", it.minutes).put("seconds", it.seconds)) }
        }
        return JSONObject().put("dateKey", dateKey).put("cutoffLabel", cutoffLabel)
            .put("lastActiveTimeLabel", lastActiveTimeLabel).put("delayMinutes", delayMinutes)
            .put("violated", violated).put("lateActiveSeconds", lateActiveSeconds).put("lateApps", apps(lateApps))
            .put("preSleepWindowLabel", preSleepWindowLabel).put("preSleepApps", apps(preSleepApps))
            .put("briefSummary", briefSummary).put("capturedAtMs", capturedAtMs)
    }

    companion object {
        fun read(json: JSONObject): DailySleepInsight = with(json) {
            fun apps(key: String): List<AppUsageSummary> {
                val items = getJSONArray(key)
                return List(items.length()) { i -> with(items.getJSONObject(i)) {
                    AppUsageSummary(getString("packageName"), getString("appName"), getInt("minutes"), getInt("seconds"))
                } }
            }
            DailySleepInsight(getString("dateKey"), getString("cutoffLabel"), opt("lastActiveTimeLabel") as? String,
                getInt("delayMinutes"), getBoolean("violated"), getLong("lateActiveSeconds"), apps("lateApps"),
                getString("preSleepWindowLabel"), apps("preSleepApps"), getString("briefSummary"), getLong("capturedAtMs"))
        }
    }
}

data class UsageEventSample(
    val packageName: String, val eventType: Int, val timeStamp: Long, val className: String? = null
)

/**
 * Early sleep backtracking verifier using Android UsageStatsManager.queryEvents().
 * Distinguishes brief accidental wakeups (< 30s) from active late-night app immersion (> 3 min).
 */
data class EarlySleepAuditReport(
    val permissionGranted: Boolean,
    val checkedWindowLabel: String,
    val totalActiveSeconds: Long,
    val briefWakeupsCount: Int,
    val topOffenderPackage: String?,
    val violated: Boolean,
    val summary: String,
    val windowEndMs: Long? = null,
    val lastActiveEpochMs: Long? = null,
    val insight: DailySleepInsight? = null
) {
    val lastActiveTimeLabel get() = insight?.lastActiveTimeLabel
    val delayMinutes get() = insight?.delayMinutes ?: 0
    val lateApps get() = insight?.lateApps.orEmpty()
    val preSleepApps get() = insight?.preSleepApps.orEmpty()
    val preSleepWindowLabel get() = insight?.preSleepWindowLabel.orEmpty()
    val insightSummary get() = insight?.briefSummary.orEmpty()
}

object EarlySleepBacktrackVerifier {

    private val IGNORED_PACKAGES = setOf(
        "com.android.systemui", "com.android.launcher", "com.android.launcher3", "com.miui.home",
        "com.google.android.apps.nexuslauncher", "com.oppo.launcher", "com.huawei.android.launcher",
        "com.sec.android.app.launcher", "com.android.phone", "com.android.keyguard", "com.android.contacts",
        "com.coloros.alarmclock", "com.sec.android.app.clockpackage",
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.incallui",
        "android"
    )

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val mode = appOps?.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun buildUsageAccessSettingsIntent(): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun auditLastNightSleep(
        context: Context,
        cutoffHour: Int = 23,
        cutoffMinute: Int = 30,
        endHour: Int = 6,
        endMinute: Int = 30,
        maxAllowedMinutes: Int = 3,
        nowMs: Long = System.currentTimeMillis()
    ): EarlySleepAuditReport {
        val windowLabel = "%02d:%02d – %02d:%02d".format(cutoffHour, cutoffMinute, endHour, endMinute)
        if (!hasUsageStatsPermission(context)) {
            AppDiagnosticLogger.warn(SLEEP_NO_ACCESS)
            return EarlySleepAuditReport(
                permissionGranted = false,
                checkedWindowLabel = windowLabel,
                totalActiveSeconds = 0L,
                briefWakeupsCount = 0,
                topOffenderPackage = null,
                violated = false,
                summary = "尚未授予「使用情况访问权限」，请前往系统设置开启以启用次日清晨无作弊早睡回溯。"
            )
        }

        val endCal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, endHour)
            set(Calendar.MINUTE, endMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis > nowMs) {
                add(Calendar.DAY_OF_YEAR, -1)
            }
        }
        val startCal = (endCal.clone() as Calendar).apply {
            if (cutoffHour * 60 + cutoffMinute >= endHour * 60 + endMinute) add(Calendar.DAY_OF_YEAR, -1)
            set(Calendar.HOUR_OF_DAY, cutoffHour)
            set(Calendar.MINUTE, cutoffMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val usm = context.getSystemService(UsageStatsManager::class.java)
        val events = usm?.queryEvents(startCal.timeInMillis - TimeUnit.HOURS.toMillis(6), endCal.timeInMillis)
        if (events == null) {
            AppDiagnosticLogger.warn(SLEEP_UNAVAILABLE)
            return EarlySleepAuditReport(
                permissionGranted = true,
                checkedWindowLabel = windowLabel,
                totalActiveSeconds = 0L,
                briefWakeupsCount = 0,
                topOffenderPackage = null,
                violated = false,
                summary = "暂时无法读取应用使用记录，本次未结算。"
            )
        }
        val event = UsageEvents.Event()
        val samples = buildList {
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val pkg = event.packageName.orEmpty()
                add(UsageEventSample(pkg, event.eventType, event.timeStamp, event.className))
            }
        }
        val report = computeSleepAuditFromSamples(
            samples, startCal.timeInMillis, endCal.timeInMillis, context.packageName, maxAllowedMinutes, windowLabel,
            AppLabelResolver(context)::resolve
        )
        AppDiagnosticLogger.info(if (report.violated) SLEEP_MISSED else SLEEP_PASS)
        return report
    }

    fun computeSleepAuditFromSamples(
        samples: List<UsageEventSample>,
        windowStartMs: Long,
        windowEndMs: Long,
        selfPackage: String,
        maxAllowedMinutes: Int,
        windowLabel: String,
        label: (String) -> String = AppLabelResolver.Companion::fallback
    ): EarlySleepAuditReport {
        val events = samples.filter { it.timeStamp in (windowStartMs - 6 * 3_600_000L) until windowEndMs }
            .sortedBy { it.timeStamp }
        fun String.isUserApp() = isNotEmpty() && this !in IGNORED_PACKAGES && this != selfPackage

        // 只上报应用和关机的系统仍按前台退出时间推算。
        val hasScreenEvents = events.any {
            it.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE ||
                it.eventType == UsageEvents.Event.KEYGUARD_SHOWN || it.eventType == UsageEvents.Event.KEYGUARD_HIDDEN
        }
        // 只在解锁或实际进入应用时结束锁屏。亮屏看时间和重复上报锁屏都不改变起点。
        val rests = mutableListOf<LongRange>()
        val briefUnlocks = BooleanArray(events.size)
        var lockedAt: Long? = null
        var wakeIndex = 0
        if (hasScreenEvents) for ((index, event) in events.withIndex()) {
            val time = event.timeStamp
            when (event.eventType) {
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.KEYGUARD_SHOWN,
                UsageEvents.Event.DEVICE_SHUTDOWN -> if (lockedAt == null) {
                    val previous = rests.lastOrNull()
                    // 已连续休息至少 15 分钟，且 3 分钟内重新锁屏，合并两段并排除短暂用机。
                    lockedAt = if (previous != null && previous.last - previous.first >= 15 * 60_000L &&
                        time - previous.last <= 180_000L) {
                        briefUnlocks.fill(true, wakeIndex, index)
                        rests.removeAt(rests.lastIndex).first
                    } else time
                }
                UsageEvents.Event.KEYGUARD_HIDDEN, UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && !event.packageName.isUserApp()) continue
                    val from = lockedAt ?: continue
                    if (time > from) rests.add(from..time)
                    lockedAt = null
                    wakeIndex = index
                }
            }
        }
        lockedAt?.let { rests.add(it..windowEndMs) }
        val estimatedBedtimeMs = rests.maxWithOrNull(compareBy<LongRange> { it.last > windowStartMs }
            .thenBy { it.last - it.first })?.first

        val preStart = windowStartMs - 90 * 60_000L
        val before = mutableMapOf<String, Long>()
        val after = mutableMapOf<String, Long>()
        var briefWakeups = 0
        var lastPre: Long? = null
        var lastLate: Long? = null
        // Android 公开接口只提供页面类名。同类页面连续打开时，先把停止事件配给已暂停的页面。
        val paused = mutableMapOf<Pair<String, String?>, Int>()
        var active: Pair<String, String?>? = null
        var start = 0L

        // 先按应用累计连续页面的前台时间，暂停到下一页恢复之间的空隙不算亮屏。
        var sessionPackage: String? = null
        var sessionEnd = 0L
        var pre = 0L
        var late = 0L

        fun endPage(time: Long) {
            if (active == null) return
            active = null
            pre += (minOf(time, windowStartMs) - maxOf(start, preStart)).coerceAtLeast(0L)
            // 同一应用在熄灯后短暂恢复时，不能把睡前结束时间推迟到熄灯之后。
            if (start < windowStartMs && pre >= 30_000) lastPre = minOf(time, windowStartMs)
            late += (time - maxOf(start, windowStartMs)).coerceAtLeast(0L)
            sessionEnd = time
        }

        fun finish() {
            val pkg = sessionPackage ?: return
            if (pre >= 30_000) before[pkg] = (before[pkg] ?: 0L) + pre
            if (late in 1..29_999L) briefWakeups++
            if (late >= 30_000) {
                after[pkg] = (after[pkg] ?: 0L) + late
                lastLate = sessionEnd
            }
            sessionPackage = null
            pre = 0L
            late = 0L
        }

        for ((index, event) in events.withIndex()) {
            if (briefUnlocks[index]) continue
            val (pkg, type, time, className) = event
            val page = pkg to className
            when (type) {
                UsageEvents.Event.ACTIVITY_RESUMED -> if (page != active) {
                    endPage(time)
                    if (sessionPackage != pkg) finish()
                    if (pkg.isUserApp()) {
                        sessionPackage = pkg
                        start = time
                        active = page
                    }
                }
                UsageEvents.Event.ACTIVITY_PAUSED -> {
                    paused[page] = (paused[page] ?: 0) + 1
                    if (page == active) endPage(time)
                }
                UsageEvents.Event.ACTIVITY_STOPPED -> {
                    val count = paused[page] ?: 0
                    if (count > 0) paused[page] = count - 1
                    else if (page == active) endPage(time)
                }
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.KEYGUARD_SHOWN,
                UsageEvents.Event.DEVICE_SHUTDOWN -> {
                    endPage(time)
                    finish()
                }
            }
        }
        endPage(windowEndMs)
        finish()

        fun topApps(durations: Map<String, Long>) = durations.entries.sortedByDescending { it.value }.take(3)
            .map { (pkg, ms) -> AppUsageSummary(pkg, label(pkg), (ms / 60_000).toInt(), (ms / 1000 % 60).toInt()) }
        val preApps = topApps(before)
        val lateApps = topApps(after)
        val total = after.values.sum()
        val violated = total > maxAllowedMinutes * 60_000L
        val clock = SimpleDateFormat("HH:mm", Locale.US)
        val cutoff = clock.format(Date(windowStartMs))
        val preLabel = "${clock.format(Date(preStart))}–$cutoff"
        val last = estimatedBedtimeMs ?: lastLate ?: lastPre
        val lastLabel = last?.let { clock.format(Date(it)) }
        val delay = if (violated && last != null) ((last - windowStartMs).coerceAtLeast(0L) / 60_000L).toInt() else 0
        val duration = when {
            delay < 60 -> "$delay 分钟"
            delay % 60 == 0 -> "${delay / 60} 小时"
            else -> "${delay / 60} 小时 ${delay % 60} 分钟"
        }
        val preUsage = if (preApps.isEmpty()) null else "睡前 $preLabel 主要使用了" +
            preApps.joinToString("、") { it.description }
        val summary = when {
            violated -> "预计入睡 $lastLabel · 晚睡 $duration。熄灯后使用了" +
                lateApps.joinToString("、") { it.description } + preUsage?.let { "；$it" }.orEmpty()
            lastLabel != null -> "预计入睡 $lastLabel · 按时达标。" + (preUsage ?: "睡前无持续使用记录")
            else -> "按时达标（$cutoff 前无持续使用手机）"
        }
        val insight = DailySleepInsight(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(windowEndMs)),
            cutoff, lastLabel, delay, violated, total / 1000, lateApps, preLabel, preApps, summary, System.currentTimeMillis())
        return EarlySleepAuditReport(true, windowLabel, total / 1000, briefWakeups, lateApps.firstOrNull()?.packageName,
            violated, summary, windowEndMs, last, insight)
    }
}

// 抓拍和 AI 配置使用不同别名，清理抓拍时只销毁抓拍密钥。
internal fun generateSandboxKey(alias: String): SecretKey {
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .build()
    return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(spec) }.generateKey()
}

/**
 * Strictly local-only privacy sandbox for DAMP_DARK front-camera snapshots.
 * Never uploaded to Firestore or any external server; physically destroyed when ruleScore recovers.
 */
open class LocalPrivacySandbox internal constructor(
    private val context: Context,
    ownerId: String?,
    private val preferences: DataStore<Preferences>
) {
    constructor(context: Context, ownerId: String? = null) : this(context, ownerId, context.qifeiPrefs)

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }

    private val owner = ownerId?.let { "account_${Uri.encode(it)}" }
    private val prefix = owner?.let { "$it:" }.orEmpty()
    private val keyAlias = "${prefix}qifei_damp_snap"
    private val sleepAuditKey = stringPreferencesKey("${prefix}last_sleep_audit_date")
    private val debtPenaltyKey = stringPreferencesKey("${prefix}last_debt_overdue_penalty_date")
    private fun settledPeriodKey(id: String) = longPreferencesKey("${prefix}habit_settled_period_$id")
    private val activeSessionKey = stringPreferencesKey("${prefix}last_active_session_id")
    private val pendingWebKey = stringPreferencesKey("${prefix}pending_web_reply")
    private val insightPromptKey = stringPreferencesKey("${prefix}ai_insight_prompt")
    private val insightHistoryKey = stringPreferencesKey("${prefix}ai_insight_history")
    private fun focusKey(id: String) = intPreferencesKey("${prefix}session_focus_sec_$id")

    fun sessionFocusSeconds(sessionId: String, fallbackSeconds: Int = 0): Flow<Int> =
        preferences.data.map { it[focusKey(sessionId)] ?: fallbackSeconds }.distinctUntilChanged()

    suspend fun getSessionFocusSeconds(sessionId: String): Int = sessionFocusSeconds(sessionId).first()

    internal suspend fun sessionFocusSeconds(ids: List<String>): Map<String, Int> {
        val prefs = preferences.data.first()
        return ids.mapNotNull { id -> prefs[focusKey(id)]?.let { id to it } }.toMap()
    }

    suspend fun saveSessionFocusSeconds(sessionId: String, seconds: Int) {
        preferences.edit { it[focusKey(sessionId)] = seconds }
    }

    fun lastActiveSessionId(): Flow<String?> = preferences.data.map { it[activeSessionKey] }.distinctUntilChanged()

    suspend fun saveLastActiveSessionId(sessionId: String?) {
        preferences.edit {
            if (sessionId == null) it.remove(activeSessionKey) else it[activeSessionKey] = sessionId
        }
    }

    suspend fun clearSessionFocus(sessionId: String) {
        preferences.edit {
            it.remove(focusKey(sessionId))
            if (it[activeSessionKey] == sessionId) it.remove(activeSessionKey)
        }
    }

    internal suspend fun savePendingWebReply(reply: PendingWebReply?) {
        preferences.edit { prefs ->
            if (reply == null) prefs.remove(pendingWebKey)
            else prefs[pendingWebKey] = JSONObject()
                .put("sessionId", reply.sessionId).put("task", reply.task.name)
                .put("targetHintLevel", reply.targetHintLevel?.name ?: JSONObject.NULL)
                .put("prompt", reply.prompt).put("profileId", reply.profileId)
                .put("savedAtMs", reply.savedAtMs).toString()
        }
    }

    internal suspend fun pendingWebReply(nowMs: Long = System.currentTimeMillis()): PendingWebReply? {
        val raw = preferences.data.first()[pendingWebKey] ?: return null
        val json = JSONObject(raw)
        val savedAt = json.getLong("savedAtMs")
        if (nowMs - savedAt >= WEB_REPLY_TTL_MS) {
            savePendingWebReply(null)
            return null
        }
        return PendingWebReply(
            json.getString("sessionId"), AiTask.valueOf(json.getString("task")),
            (json.opt("targetHintLevel") as? String)?.let(SocraticState::valueOf),
            json.getString("prompt"), json.getString("profileId"), savedAt
        )
    }

    private val sandboxDir = File(context.filesDir, "qifei_private_sandbox").let { root ->
        if (owner == null) root else File(root, owner)
    }
    private val encryptedSnap = File(sandboxDir, "damp_snap.enc")
    private val legacySnap = File(sandboxDir, "damp_snap.jpg")
    private val testKeyFile = File(sandboxDir, "damp_snap.key")
    private val keyStore by lazy {
        // Only host JVM tests may use a file key. A device keystore failure must not downgrade storage.
        if (Security.getProvider(KEYSTORE) == null && System.getProperty("java.vm.name") != "Dalvik") {
            null
        } else {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }
        }
    }

    private fun existingKey(): SecretKey? {
        val store = keyStore
        if (store != null) return store.getKey(keyAlias, null) as SecretKey?
        return if (testKeyFile.exists()) SecretKeySpec(testKeyFile.readBytes(), "AES") else null
    }

    fun hasSnap(): Boolean = encryptedSnap.isFile && encryptedSnap.length() > 0L

    // Account changes can overlap an in-flight capture from the previous ViewModel.
    fun saveSnapBitmap(bitmap: Bitmap): File = synchronized(Companion) {
        sandboxDir.mkdirs()
        val key = existingKey() ?: if (keyStore != null) {
            generateSandboxKey(keyAlias)
        } else {
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { testKeyFile.writeBytes(it.encoded) }
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
        val jpeg = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 82, jpeg)) throw IOException("抓拍图片编码失败")
        val ciphertext = cipher.doFinal(jpeg.toByteArray())
        FileOutputStream(encryptedSnap).use { out ->
            out.write(cipher.iv)
            out.write(ciphertext)
        }
        if (!wipeAndDelete(legacySnap)) throw IOException("旧版抓拍文件清理失败")
        encryptedSnap
    }

    fun loadSnapBitmap(): Bitmap? = synchronized(Companion) {
        if (!hasSnap()) return null
        try {
            val bytes = encryptedSnap.readBytes()
            if (bytes.size <= IV_BYTES + TAG_BITS / 8) return null
            val key = existingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            val jpeg = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun wipeAndDelete(file: File): Boolean {
        if (!file.exists()) return true
        val overwritten = try {
            RandomAccessFile(file, "rw").use { output ->
                val zeros = ByteArray(DEFAULT_BUFFER_SIZE)
                var remaining = output.length()
                while (remaining > 0) {
                    val size = minOf(remaining, zeros.size.toLong()).toInt()
                    output.write(zeros, 0, size)
                    remaining -= size
                }
                output.fd.sync()
            }
            true
        } catch (_: IOException) {
            Log.w("LocalPrivacySandbox", "无法覆盖抓拍文件，继续尝试删除")
            false
        }
        return file.delete() && overwritten
    }

    fun destroyLocalSnap(): Boolean = synchronized(Companion) {
        val files = listOf(encryptedSnap, legacySnap, testKeyFile)
        if (!sandboxDir.exists()) return true
        val deleted = files.map(::wipeAndDelete)
        try {
            keyStore?.deleteEntry(keyAlias)
            deleted.all { it }
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: IOException) {
            false
        }
    }

    fun observeDripMuted(): Flow<Boolean> =
        preferences.data.map { prefs -> prefs[KEY_DRIP_MUTED] ?: false }

    suspend fun setDripMuted(muted: Boolean) {
        preferences.edit { it[KEY_DRIP_MUTED] = muted }
    }

    fun observeGuestMode(): Flow<Boolean> =
        preferences.data.map { prefs -> prefs[KEY_GUEST_MODE_ENABLED] ?: false }

    suspend fun setGuestMode(enabled: Boolean) {
        preferences.edit { it[KEY_GUEST_MODE_ENABLED] = enabled }
    }

    private fun insightKey(date: String) = stringPreferencesKey("${prefix}sleep_insight_$date")

    fun observeSleepInsights(): Flow<Map<String, DailySleepInsight>> = habitPreferences.map { prefs ->
        val start = "${prefix}sleep_insight_"
        buildMap {
            for ((key, raw) in prefs.asMap()) {
                if (!key.name.startsWith(start) || raw !is String) continue
                val insight = try {
                    DailySleepInsight.read(JSONObject(raw))
                } catch (_: org.json.JSONException) {
                    continue
                }
                if (key.name == start + insight.dateKey) put(insight.dateKey, insight)
            }
        }
    }.distinctUntilChanged()

    fun sleepInsight(date: String): Flow<DailySleepInsight?> = preferences.data
        .map { it[insightKey(date)] }.distinctUntilChanged().map { raw -> raw?.let { DailySleepInsight.read(JSONObject(it)) } }

    suspend fun saveSleepInsight(insight: DailySleepInsight) {
        preferences.edit { it[insightKey(insight.dateKey)] = insight.json().toString() }
    }

    private val sleepNotePrefix = "${prefix}sleep_note_"

    fun observeSleepNotes(): Flow<Map<String, String>> = habitPreferences.map { prefs ->
        buildMap {
            for ((key, note) in prefs.asMap()) {
                if (key.name.startsWith(sleepNotePrefix) && note is String) put(key.name.removePrefix(sleepNotePrefix), note)
            }
        }
    }.distinctUntilChanged()

    suspend fun saveSleepNote(dateKey: String, note: String) {
        val key = stringPreferencesKey(sleepNotePrefix + dateKey)
        val text = note.trim().take(SLEEP_NOTE_LIMIT)
        preferences.edit { prefs ->
            if (text.isEmpty()) prefs.remove(key) else prefs[key] = text
        }
    }

    val lastSleepAuditDate: Flow<String?> = preferences.data.map { it[sleepAuditKey] }

    suspend fun setLastSleepAuditDate(date: String) {
        preferences.edit { it[sleepAuditKey] = date }
    }

    val lastDebtOverduePenaltyDate = preferences.data.map { it[debtPenaltyKey] }.distinctUntilChanged()

    internal suspend fun saveDebtPenaltyDate(date: String) {
        preferences.edit { it[debtPenaltyKey] = date }
    }

    internal suspend fun habitSettledPeriod(habitId: String): Long? =
        preferences.data.first()[settledPeriodKey(habitId)]

    internal suspend fun saveHabitSettledPeriods(starts: Map<String, Long>) {
        preferences.edit { prefs -> starts.forEach { (id, start) -> prefs[settledPeriodKey(id)] = start } }
    }

    private fun habitSuccessKey(habitId: String) = stringPreferencesKey("${prefix}habit_success_date_$habitId")

    private fun historyKey(id: String) = stringPreferencesKey("${prefix}habit_checkins_$id")
    private val pendingKey = stringPreferencesKey("${prefix}pending_habit_write")
    private val undoKey = stringPreferencesKey("${prefix}habit_undo")

    private fun history(prefs: Preferences, id: String): List<Long> {
        val saved = prefs[historyKey(id)]
        if (saved != null) return saved.split(',').mapNotNull(String::toLongOrNull)
        val date = prefs[habitSuccessKey(id)] ?: return emptyList()
        return listOfNotNull(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date, ParsePosition(0))?.time)
    }

    // DataStore 1.1.7 先递增版本，再替换文件。此时新订阅会把旧值当成新版本，漏掉提交。
    // 首次收到数据后排到正在进行的写入之后读取。原样返回不会重写文件，后续直接接收变更。
    private val habitPreferences = flow {
        var initial = true
        preferences.data.collect { snapshot ->
            val current = if (initial) preferences.updateData { it } else snapshot
            initial = false
            emit(current)
        }
    }

    val aiInsightPrompt: Flow<String?> = habitPreferences.map { it[insightPromptKey] }.distinctUntilChanged()
    val aiInsightHistory = habitPreferences.map { it[insightHistoryKey] }.distinctUntilChanged()
        .map { AiInsightHistoryEntry.readAll(JSONArray(it ?: "[]")) }

    suspend fun saveAiInsightPrompt(text: String?) {
        preferences.edit { prefs ->
            if (text == null) prefs.remove(insightPromptKey) else prefs[insightPromptKey] = text
        }
    }

    suspend fun saveAiInsightEntry(entry: AiInsightHistoryEntry) {
        preferences.edit { prefs ->
            val list = AiInsightHistoryEntry.readAll(JSONArray(prefs[insightHistoryKey] ?: "[]"))
            prefs[insightHistoryKey] = JSONArray((listOf(entry) + list).recentInsights().map { it.json() }).toString()
        }
    }

    suspend fun deleteAiInsightHistory(id: String) {
        preferences.edit { prefs ->
            val list = JSONArray(prefs[insightHistoryKey] ?: "[]")
            val index = (0 until list.length()).firstOrNull { list.getJSONObject(it).getString("id") == id }
                ?: return@edit
            list.remove(index)
            prefs[insightHistoryKey] = list.toString()
        }
    }

    fun observeHabitCheckInHistory(habitId: String): Flow<List<Long>> =
        habitPreferences.map { history(it, habitId) }.distinctUntilChanged()

    fun observeHabitCheckInHistory(ids: List<String>): Flow<Map<String, List<Long>>> =
        habitPreferences.map { prefs -> ids.associateWith { history(prefs, it) } }.distinctUntilChanged()

    internal suspend fun restoreCheckIns(
        checkIns: Map<String, List<Long>>, mode: BackupRestoreMode, sleepNotes: Map<String, String> = emptyMap(),
        aiInsightPrompt: String? = null, aiInsightHistory: List<AiInsightHistoryEntry> = emptyList()
    ) {
        preferences.edit { prefs ->
            if (mode == BackupRestoreMode.REPLACE) {
                prefs.asMap().keys.filter {
                    it.name.startsWith("${prefix}habit_checkins_") || it.name.startsWith("${prefix}habit_success_date_") ||
                        it.name.startsWith(sleepNotePrefix)
                }.forEach { prefs.remove(it) }
                prefs.remove(undoKey)
                prefs.remove(pendingKey)
                prefs.remove(sleepAuditKey)
                prefs.remove(insightPromptKey)
                prefs.remove(insightHistoryKey)
            }
            checkIns.forEach { (id, times) -> saveHistory(prefs, id, times) }
            sleepNotes.forEach { (date, note) -> prefs[stringPreferencesKey(sleepNotePrefix + date)] = note }
            if (aiInsightPrompt != null) prefs[insightPromptKey] = aiInsightPrompt
            if (aiInsightHistory.isNotEmpty()) prefs[insightHistoryKey] = JSONArray(aiInsightHistory.map { it.json() }).toString()
        }
    }

    private fun saveHistory(prefs: MutablePreferences, id: String, times: List<Long>) {
        prefs[historyKey(id)] = times.joinToString(",")
        if (times.isEmpty()) prefs.remove(habitSuccessKey(id))
        else prefs[habitSuccessKey(id)] = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(times.last()))
    }

    // 只在本机保存撤销所需的原始值，云端账本和习惯文档不增加字段。
    private fun actions(prefs: Preferences) = actions(prefs[undoKey])

    private fun actions(raw: String?): List<LastHabitActionUndo> {
        val records = JSONArray(raw ?: "[]")
        return List(records.length()) { index ->
            val item = records.getJSONObject(index)
            LastHabitActionUndo(
                item.getString("habit"), item.getString("title"), item.getBoolean("success"),
                item.getInt("delta"), item.getInt("score"), item.getInt("streak"), item.getInt("embers"),
                PetUpdateSnapshot(item.getInt("health"), item.getInt("level"), item.getInt("lazy"),
                    item.getInt("recovery"), item.getBoolean("away"), item.getString("note")),
                item.getLong("time"), item.opt("debt") as? String, item.getInt("successes"),
                item.getInt("failures"), item.getString("entry"), item.opt("audit") as? String, item.opt("dayEntry") as? String
            )
        }
    }

    private fun encodeActions(actions: List<LastHabitActionUndo>): String = JSONArray().apply {
        actions.forEach { action ->
            val pet = action.previousPetState
            put(JSONObject().put("habit", action.habitId).put("title", action.habitTitle)
                .put("success", action.wasSuccess).put("delta", action.deltaApplied)
                .put("score", action.previousScore).put("streak", action.previousStreak).put("embers", action.previousEmbers)
                .put("health", pet.petHealth).put("level", pet.petLevel).put("lazy", pet.petLazyStreak)
                .put("recovery", pet.petRecoveryStreak).put("away", pet.petRunaway).put("note", pet.petNote)
                .put("time", action.checkinTimestampMs).put("debt", action.spawnedDebtId)
                .put("successes", action.previousRecentSuccesses).put("failures", action.previousRecentFailures)
                .put("entry", action.entryId).put("audit", action.auditDate).put("dayEntry", action.streakEntryId))
        }
    }.toString()

    val habitActions = habitPreferences.map { it[undoKey] }.distinctUntilChanged()
        .map { raw -> actions(raw).filter { it.auditDate == null } }

    // 同一账号一次只结算一笔。独立保存待核对的凭据，保留原始历史直到确认冲正。
    internal suspend fun savePendingHabitWrite(action: LastHabitActionUndo, reversing: Boolean) {
        preferences.edit { prefs ->
            prefs[pendingKey] = JSONObject().put("reversing", reversing)
                .put("receipts", encodeActions(listOfNotNull(action, action.nextSameDay))).toString()
        }
    }

    internal suspend fun pendingHabitWrite(): Pair<LastHabitActionUndo, Boolean>? {
        val raw = habitPreferences.first()[pendingKey] ?: return null
        val pending = JSONObject(raw)
        val records = actions(pending.getString("receipts"))
        return records.first().copy(nextSameDay = records.getOrNull(1)) to pending.getBoolean("reversing")
    }

    internal suspend fun discardPendingHabitWrite() {
        preferences.edit { it.remove(pendingKey) }
    }

    open suspend fun appendHabitCheckIn(habitId: String, epochMs: Long, action: LastHabitActionUndo? = null) {
        preferences.edit { prefs ->
            if (action?.wasSuccess != false) saveHistory(prefs, habitId, history(prefs, habitId) + epochMs)
            if (action != null) {
                prefs.remove(pendingKey)
                if (action.auditDate != null) {
                    prefs[sleepAuditKey] = action.auditDate
                } else {
                    val recent = actions(prefs).filter { ledgerDay(epochMs) - ledgerDay(it.checkinTimestampMs) < 365 }
                    prefs[undoKey] = encodeActions(recent + action)
                }
            }
        }
    }

    suspend fun removeLastHabitCheckIn(habitId: String, action: LastHabitActionUndo? = null) {
        preferences.edit { prefs ->
            if (action?.wasSuccess != false) saveHistory(prefs, habitId, history(prefs, habitId).dropLast(1))
            if (action != null) {
                prefs.remove(pendingKey)
                val remaining = actions(prefs).filterNot { it.entryId == action.entryId }
                prefs[undoKey] = encodeActions(remaining.map { record ->
                    if (record.entryId != action.nextSameDay?.entryId) record else record.copy(
                        previousScore = action.previousScore, previousStreak = action.previousStreak,
                        previousEmbers = action.previousEmbers, previousPetState = action.previousPetState,
                        streakEntryId = action.streakEntryId
                    )
                })
                if (action.auditDate != null && action.auditDate == prefs[sleepAuditKey]) prefs.remove(sleepAuditKey)
            }
        }
    }

    fun completedHabitIds(ids: List<String>, day: String): Flow<Set<String>> =
        habitPreferences.map { prefs ->
            ids.filterTo(mutableSetOf()) { prefs[habitSuccessKey(it)] == day }
        }

    suspend fun getHabitSuccessDate(habitId: String): String? =
        habitPreferences.first()[habitSuccessKey(habitId)]

    suspend fun markHabitSuccessToday(habitId: String, dateKey: String) {
        preferences.edit { it[habitSuccessKey(habitId)] = dateKey }
    }

    suspend fun importGuestCheckIns(habitIds: Map<String, String>) {
        val guest = LocalPrivacySandbox(context)
        preferences.edit { prefs ->
            // Dates use yyyy-MM-dd. Several equivalent guest habits can share one cloud ID.
            fun moveDate(source: Preferences.Key<String>, target: Preferences.Key<String>) {
                val date = prefs[source] ?: return
                prefs.remove(source)
                if (date > prefs[target].orEmpty()) prefs[target] = date
            }
            moveDate(guest.sleepAuditKey, sleepAuditKey)
            habitIds.forEach { (source, target) ->
                val times = guest.history(prefs, source)
                if (times.isNotEmpty()) saveHistory(prefs, target, (history(prefs, target) + times).sorted())
                prefs.remove(guest.historyKey(source))
                prefs.remove(guest.habitSuccessKey(source))
            }
            val imported = guest.actions(prefs).mapNotNull { action ->
                habitIds[action.habitId]?.let { action.copy(habitId = it) }
            }
            prefs[undoKey] = encodeActions(actions(prefs) + imported)
            prefs.remove(guest.undoKey)
        }
    }
}

/**
 * Subtle synthesized damp water-drip ambient audio loop using Android AudioTrack.
 */
class DampAmbientAudioPlayer {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.Default) {
            val sampleRate = 22050
            val durationSamples = sampleRate / 5 // 200ms soft droplet
            val pcm = ShortArray(durationSamples)
            for (i in pcm.indices) {
                val t = i.toDouble() / sampleRate
                // Rising frequency chirp typical of a cave water droplet
                val freq = 620.0 + 950.0 * t
                val envelope = exp(-t * 22.0) * (1.0 - exp(-t * 180.0))
                pcm[i] = (sin(2.0 * Math.PI * freq * t) * envelope * 4200.0).toInt().toShort()
            }
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(pcm.size * 2)

            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (e: UnsupportedOperationException) {
                Log.w("DampAudio", "AudioTrack unavailable: ${e.javaClass.simpleName}")
                return@launch
            }

            try {
                track.play()
                while (isActive) {
                    if (track.write(pcm, 0, pcm.size) < 0) break
                    delay(3400L)
                }
            } catch (e: IllegalStateException) {
                currentCoroutineContext().ensureActive()
                Log.w("DampAudio", "水滴声播放中断 ${e.javaClass.simpleName}")
            } finally {
                track.release()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

internal val qifeiHttpClient by lazy {
    OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
}

object WebPageExtractor {
    internal const val MAX_BYTES = 512 * 1024L

    suspend fun fetchCleanedText(url: String, callFactory: Call.Factory = qifeiHttpClient): String = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        require(SharedContentParser.isWebUrl(trimmed)) { "请输入以 http:// 或 https:// 开头的完整网页链接" }
        val req = Request.Builder().url(trimmed)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) QiFeiReader/1.0")
            .build()
        val call = callFactory.newCall(req)
        suspendCancellableCoroutine { pending ->
            // Keep cancellation attached until the body is consumed, not just until headers arrive.
            pending.invokeOnCancellation { call.cancel() }
            try {
                val text = call.execute().use { resp ->
                    check(resp.isSuccessful) { "网页读取失败（HTTP ${resp.code}），请确认链接可访问。" }
                    cleanedText(checkNotNull(resp.body) { "网页没有正文，请改为粘贴文字。" })
                }
                pending.resume(text)
            } catch (e: IOException) {
                pending.resumeWithException(IOException("网页连接失败，请检查网络或直接粘贴正文。", e))
            }
        }
    }

    internal fun cleanedText(body: ResponseBody): String {
        val type = body.contentType()
        require(type?.type == "text" || type?.subtype == "xhtml+xml") {
            "链接没有返回文本网页，请复制正文或从相册选图。"
        }
        val source = body.source()
        require(body.contentLength() <= MAX_BYTES && !source.request(MAX_BYTES + 1)) {
            "网页超过 512 KiB，请直接粘贴关键段落。"
        }
        val html = source.readString(type.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
        val text = html.replace(Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>"), " ")
            .replace(Regex("<[^<>]+>"), " ")
            .replace(Regex("\\s+"), " ").trim().take(4000)
        require(text.isNotEmpty()) { "未提取到正文，请直接粘贴文字。" }
        return text
    }
}

class VoiceRecorderHelper(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null

    fun startRecording(): Boolean {
        stopAndDiscard()
        return try {
            val outFile = File(context.cacheDir, "qifei_voice_${System.currentTimeMillis()}.m4a")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder = mr
            currentFile = outFile
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(64000)
            mr.setAudioSamplingRate(22050)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            true
        } catch (e: IOException) {
            Log.w("VoiceRecorder", "录音文件创建失败 ${e.javaClass.simpleName}")
            stopAndDiscard()
            false
        } catch (e: RuntimeException) {
            Log.w("VoiceRecorder", "无法启动录音 ${e.javaClass.simpleName}")
            stopAndDiscard()
            false
        }
    }

    fun stopAndReadBytes(): ByteArray? {
        val file = currentFile
        try {
            recorder?.stop()
            return if (file != null && file.length() > 512L) file.readBytes() else null
        } catch (e: RuntimeException) {
            Log.w("VoiceRecorder", "录音中断 ${e.javaClass.simpleName}")
            return null
        } catch (e: IOException) {
            Log.w("VoiceRecorder", "录音读取失败 ${e.javaClass.simpleName}")
            return null
        } finally {
            recorder?.release()
            recorder = null
            file?.delete()
            currentFile = null
        }
    }

    fun stopAndDiscard() {
        recorder?.release()
        recorder = null
        currentFile?.delete()
        currentFile = null
    }
}

fun decodeScaledBitmapFromUri(context: Context, uri: Uri, maxDim: Int = 1280): Bitmap? {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
