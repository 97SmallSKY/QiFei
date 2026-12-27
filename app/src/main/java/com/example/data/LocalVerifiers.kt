package com.example.data

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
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
import android.util.Log
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Calendar
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.sin

private val Context.qifeiPrefs by preferencesDataStore(name = "qifei_local_prefs")
private val KEY_DRIP_MUTED = booleanPreferencesKey("damp_drip_sound_muted")
private val KEY_GUEST_MODE_ENABLED = booleanPreferencesKey("guest_mode_enabled")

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
    val summary: String
)

object EarlySleepBacktrackVerifier {

    private val IGNORED_PACKAGES = setOf(
        "com.android.systemui",
        "com.android.deskclock",
        "com.google.android.deskclock",
        "com.android.dialer",
        "com.google.android.dialer",
        "com.android.incallui",
        "android"
    )

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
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
        maxAllowedMinutes: Int = 3
    ): EarlySleepAuditReport {
        val windowLabel = "%02d:%02d – %02d:%02d".format(cutoffHour, cutoffMinute, endHour, endMinute)
        if (!hasUsageStatsPermission(context)) {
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

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return EarlySleepAuditReport(
                permissionGranted = true,
                checkedWindowLabel = windowLabel,
                totalActiveSeconds = 0L,
                briefWakeupsCount = 0,
                topOffenderPackage = null,
                violated = false,
                summary = "设备不支持 UsageStatsManager 查询。"
            )

        val now = Calendar.getInstance()
        val endCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, endHour)
            set(Calendar.MINUTE, endMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis > now.timeInMillis) {
                add(Calendar.DAY_OF_YEAR, -1)
            }
        }
        val startCal = (endCal.clone() as Calendar).apply {
            if (cutoffHour >= endHour) add(Calendar.DAY_OF_YEAR, -1)
            set(Calendar.HOUR_OF_DAY, cutoffHour)
            set(Calendar.MINUTE, cutoffMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val events = usm.queryEvents(startCal.timeInMillis, endCal.timeInMillis)
        val event = UsageEvents.Event()
        val activeStarts = mutableMapOf<String, Long>()
        val durationByPkg = mutableMapOf<String, Long>()
        var briefWakeups = 0

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName ?: continue
            if (pkg in IGNORED_PACKAGES || pkg == context.packageName) continue
            when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    activeStarts[pkg] = event.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED -> {
                    val started = activeStarts.remove(pkg) ?: continue
                    val deltaMs = (event.timeStamp - started).coerceAtLeast(0L)
                    if (deltaMs < 30_000L) {
                        briefWakeups++
                    } else {
                        durationByPkg[pkg] = (durationByPkg[pkg] ?: 0L) + deltaMs
                    }
                }
            }
        }

        val totalSeconds = durationByPkg.values.sum() / 1000L
        val topOffender = durationByPkg.maxByOrNull { it.value }?.key
        val violated = totalSeconds > maxAllowedMinutes * 60L

        val summary = if (violated) {
            "昨晚 $windowLabel 检测到主动亮屏沉迷 ${totalSeconds / 60} 分 ${totalSeconds % 60} 秒" +
                (topOffender?.let { "（主要应用：${it.substringAfterLast('.')}）" } ?: "") +
                "，已超 $maxAllowedMinutes 分钟红线，判定违约。"
        } else {
            "昨晚 $windowLabel 有效亮屏 ${totalSeconds} 秒（过滤无意看时间 $briefWakeups 次），顺利守约早睡！"
        }

        return EarlySleepAuditReport(
            permissionGranted = true,
            checkedWindowLabel = windowLabel,
            totalActiveSeconds = totalSeconds,
            briefWakeupsCount = briefWakeups,
            topOffenderPackage = topOffender,
            violated = violated,
            summary = summary
        )
    }
}

/**
 * Strictly local-only privacy sandbox for DAMP_DARK front-camera snapshots.
 * Never uploaded to Firestore or any external server; physically destroyed when ruleScore recovers.
 */
class LocalPrivacySandbox(private val context: Context) {

    private val sandboxDir: File
        get() = File(context.filesDir, "qifei_private_sandbox").apply { if (!exists()) mkdirs() }

    fun snapFile(): File = File(sandboxDir, "damp_snap.jpg")

    fun hasSnap(): Boolean = snapFile().exists() && snapFile().length() > 0L

    fun saveSnapBitmap(bitmap: Bitmap): File {
        val target = snapFile()
        FileOutputStream(target).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
        }
        return target
    }

    fun destroyLocalSnap(): Boolean {
        val target = snapFile()
        return if (target.exists()) target.delete() else true
    }

    fun observeDripMuted(): Flow<Boolean> =
        context.qifeiPrefs.data.map { prefs -> prefs[KEY_DRIP_MUTED] ?: false }

    suspend fun setDripMuted(muted: Boolean) {
        context.qifeiPrefs.edit { it[KEY_DRIP_MUTED] = muted }
    }

    fun observeGuestMode(): Flow<Boolean> =
        context.qifeiPrefs.data.map { prefs -> prefs[KEY_GUEST_MODE_ENABLED] ?: false }

    suspend fun setGuestMode(enabled: Boolean) {
        context.qifeiPrefs.edit { it[KEY_GUEST_MODE_ENABLED] = enabled }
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
            } catch (e: Exception) {
                Log.w("DampAudio", "AudioTrack unavailable: ${e.message}")
                return@launch
            }

            try {
                track.play()
                while (isActive) {
                    track.write(pcm, 0, pcm.size)
                    delay(3400L)
                }
            } catch (_: Exception) {
                // Ignore playback interruption
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

object WebPageExtractor {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetchCleanedText(url: String): String = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            "请输入以 http:// 或 https:// 开头的完整网页链接"
        }
        val req = Request.Builder()
            .url(trimmed)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) QiFeiReader/1.0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("网页抓取失败（HTTP ${resp.code}）")
            val html = resp.body?.string().orEmpty()
            html.replace(Regex("(?is)<script.*?>.*?</script>"), " ")
                .replace(Regex("(?is)<style.*?>.*?</style>"), " ")
                .replace(Regex("(?is)<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(4000)
        }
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
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(64000)
            mr.setAudioSamplingRate(22050)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            currentFile = outFile
            true
        } catch (e: Exception) {
            Log.e("VoiceRecorder", "Failed to start recording", e)
            stopAndDiscard()
            false
        }
    }

    fun stopAndReadBytes(): ByteArray? {
        val file = currentFile
        try {
            recorder?.stop()
        } catch (e: Exception) {
            Log.w("VoiceRecorder", "Stop recording error: ${e.message}")
        } finally {
            runCatching { recorder?.release() }
            recorder = null
        }
        val bytes = if (file != null && file.exists() && file.length() > 512L) {
            file.readBytes()
        } else null
        runCatching { file?.delete() }
        currentFile = null
        return bytes
    }

    fun stopAndDiscard() {
        runCatching { recorder?.stop() }
        runCatching { recorder?.release() }
        recorder = null
        runCatching { currentFile?.delete() }
        currentFile = null
    }
}

fun decodeScaledBitmapFromUri(context: Context, uri: Uri, maxDim: Int = 1280): Bitmap? {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
    } catch (e: Exception) {
        Log.e("BitmapDecode", "Failed to decode bitmap", e)
        null
    }
}
