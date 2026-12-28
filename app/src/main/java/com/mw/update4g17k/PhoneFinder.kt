package com.mw.update4g17k

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** One request per watch search. A repeated START must not extend the 30-second limit. */
internal class PhoneFinderWindow {
    companion object { const val DURATION = 30_000L }
    private var deadline = 0L
    val active get() = deadline != 0L

    fun begin(now: Long): Boolean {
        if (active) return false
        deadline = now + DURATION
        return true
    }

    fun remaining(now: Long) = (deadline - now).coerceIn(0L, DURATION)
    fun end() { deadline = 0L }

    enum class Output { SILENT, VIBRATE, RING }
    fun output(unrestricted: Boolean, ringer: Int, mode: Int, volume: Int): Output = when {
        !unrestricted || ringer == AudioManager.RINGER_MODE_SILENT -> Output.SILENT
        ringer == AudioManager.RINGER_MODE_NORMAL && mode == AudioManager.MODE_NORMAL && volume > 0 -> Output.RING
        else -> Output.VIBRATE
    }
}

/** Called on the main thread by the existing connected-device service. */
@Suppress("DEPRECATION")
internal class PhoneFinder(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notices = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val vibrator = app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val window = PhoneFinderWindow()
    private var closed = false
    private var receiver: BroadcastReceiver? = null
    private var tone: ToneGenerator? = null
    private var focus: AudioManager.OnAudioFocusChangeListener? = null
    private var request: AudioFocusRequest? = null
    private var vibrating = false

    private companion object {
        const val CHANNEL = "g17k_find_phone"
        const val NOTICE = 13002 // Separate from the BLE service notification.
    }

    fun onRequest(start: Boolean) {
        if (!start) return stop()
        if (closed || !window.begin(SystemClock.elapsedRealtime())) return
        runCatching { showStopButton() }.onFailure { Log.w("PhoneFinder", "Stop notification unavailable", it) }
        val output = currentOutput()
        if (output != PhoneFinderWindow.Output.SILENT) {
            runCatching { vibrate() }.onFailure { Log.w("PhoneFinder", "Vibration unavailable", it) }
        }
        if (output == PhoneFinderWindow.Output.RING) {
            runCatching { ring() }.onFailure {
                stopSound()
                Log.w("PhoneFinder", "Ring tone unavailable", it)
            }
        }
        checkWindow.run()
    }

    private fun currentOutput() = runCatching {
        window.output(notices.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL,
            audio.ringerMode, audio.mode, audio.getStreamVolume(AudioManager.STREAM_RING))
    }.getOrDefault(PhoneFinderWindow.Output.SILENT)

    // Never resume after an incoming call, loss of focus or a switch to silent mode.
    private val checkWindow = object : Runnable {
        override fun run() {
            val left = window.remaining(SystemClock.elapsedRealtime())
            if (left == 0L) return stop()
            val output = currentOutput()
            if (output != PhoneFinderWindow.Output.RING) stopSound()
            if (output == PhoneFinderWindow.Output.SILENT) stopVibration()
            handler.postDelayed(this, minOf(left, 1000L))
        }
    }

    private fun ring() {
        val listener = object : AudioManager.OnAudioFocusChangeListener {
            override fun onAudioFocusChange(change: Int) {
                if (change < 0 && focus === this) stopSound()
            }
        }
        val gain = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        val granted = if (Build.VERSION.SDK_INT >= 26) {
            val req = AudioFocusRequest.Builder(gain).setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(listener, handler).build()
            request = req
            audio.requestAudioFocus(req)
        } else audio.requestAudioFocus(listener, AudioManager.STREAM_RING, gain)
        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        focus = listener
        val player = ToneGenerator(AudioManager.STREAM_RING, 90)
        tone = player
        val left = window.remaining(SystemClock.elapsedRealtime()).toInt()
        if (left == 0 || !player.startTone(ToneGenerator.TONE_SUP_RINGTONE, left)) stopSound()
    }

    private fun stopSound() {
        tone?.let {
            runCatching { it.stopTone() }
            runCatching { it.release() }
        }
        tone = null
        val held = focus
        focus = null
        if (held != null) runCatching {
            if (Build.VERSION.SDK_INT >= 26) request?.let { audio.abandonAudioFocusRequest(it) }
            else audio.abandonAudioFocus(held)
        }
        request = null
    }

    private fun vibrate() {
        val device = vibrator ?: return
        if (!device.hasVibrator()) return
        // Bound the hardware pattern too, even if the main thread is delayed or asleep.
        val loops = (window.remaining(SystemClock.elapsedRealtime()) / 2000L).toInt()
        if (loops == 0) return
        val pattern = LongArray(loops * 2) { if (it == 0) 0L else if (it % 2 == 1) 500L else 1500L }
        if (Build.VERSION.SDK_INT >= 26) {
            device.vibrate(VibrationEffect.createWaveform(pattern, -1), attributes)
        } else device.vibrate(pattern, -1, attributes)
        vibrating = true
    }

    private fun stopVibration() {
        if (vibrating) runCatching { vibrator?.cancel() }
        vibrating = false
    }

    private fun showStopButton() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= 26) {
            notices.createNotificationChannel(NotificationChannel(
                CHANNEL, "휴대폰 찾기", NotificationManager.IMPORTANCE_LOW
            ).apply { setSound(null, null); enableVibration(false) })
        }
        val action = "${app.packageName}.STOP_FIND_PHONE.${SystemClock.elapsedRealtimeNanos()}"
        val stopReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (receiver === this && intent.action == action) stop()
            }
        }
        ContextCompat.registerReceiver(app, stopReceiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = stopReceiver
        val pending = PendingIntent.getBroadcast(app, 0, Intent(action).setPackage(app.packageName),
            PendingIntent.FLAG_IMMUTABLE)
        notices.notify(NOTICE, NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("G17K 휴대폰 찾기")
            .setContentText("탭하면 휴대폰 찾기를 중지합니다.")
            .setContentIntent(pending).setDeleteIntent(pending)
            .addAction(android.R.drawable.ic_media_pause, "찾기 중지", pending)
            .setOngoing(true).setSilent(true).setTimeoutAfter(PhoneFinderWindow.DURATION).build())
    }

    fun stop() {
        if (!window.active) return
        window.end()
        handler.removeCallbacks(checkWindow)
        stopSound()
        stopVibration()
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
        runCatching { notices.cancel(NOTICE) }
    }

    fun close() {
        closed = true
        stop()
    }
}

