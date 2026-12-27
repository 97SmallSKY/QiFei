package com.example.notify

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import com.example.data.DiagnosticEvent
import java.io.IOException

internal val alarmPattern = longArrayOf(0, 650, 220, 650, 220, 900, 900)
internal val alarmAttributes: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .build()

internal class UrgentAlarmPlayer(private val context: Context) {
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var player: MediaPlayer? = null
    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change < 0) releaseAudio()
    }
    private lateinit var abandonFocus: () -> Unit

    @Suppress("DEPRECATION") // Android 7 的音频焦点和 Android 12 及以下的震动兼容接口。
    fun start(vibrateOnly: Boolean) {
        if (Build.VERSION.SDK_INT >= 26) {
            val pulse = VibrationEffect.createWaveform(alarmPattern, intArrayOf(0, 255, 0, 255, 0, 255, 0), 0)
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator?.vibrate(pulse, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                vibrator?.vibrate(pulse, alarmAttributes)
            }
        } else {
            vibrator?.vibrate(alarmPattern, 0, alarmAttributes)
        }
        if (vibrateOnly) {
            notifyLog(context, DiagnosticEvent.URGENT_VIBRATING)
            return
        }

        val result = if (Build.VERSION.SDK_INT >= 26) {
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(alarmAttributes)
                .setOnAudioFocusChangeListener(listener)
                .build()
            abandonFocus = { audio.abandonAudioFocusRequest(focus) }
            audio.requestAudioFocus(focus)
        } else {
            abandonFocus = { audio.abandonAudioFocus(listener) }
            audio.requestAudioFocus(listener, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            notifyLog(context, DiagnosticEvent.URGENT_AUDIO_UNAVAILABLE)
            return
        }
        val alarm = MediaPlayer()
        player = alarm
        alarm.setAudioAttributes(alarmAttributes)
        alarm.setOnPreparedListener {
            it.isLooping = true
            it.start()
            notifyLog(context, DiagnosticEvent.URGENT_RINGING)
        }
        alarm.setOnErrorListener { _, _, _ ->
            audioUnavailable()
            true
        }
        try {
            alarm.setDataSource(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
            alarm.prepareAsync()
        } catch (_: IOException) {
            audioUnavailable()
        } catch (_: SecurityException) {
            audioUnavailable()
        } catch (_: IllegalArgumentException) {
            audioUnavailable()
        }
    }

    private fun audioUnavailable() {
        releaseAudio()
        notifyLog(context, DiagnosticEvent.URGENT_AUDIO_UNAVAILABLE)
    }

    private fun releaseAudio() {
        val current = player ?: return
        current.release()
        player = null
        abandonFocus()
    }

    fun stop() {
        releaseAudio()
        vibrator?.cancel()
    }
}
