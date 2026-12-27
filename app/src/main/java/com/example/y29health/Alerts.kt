package com.example.y29health

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat

/** Phone-side alerts: find-my-phone ring (watch asks with 53 01), low battery / lost watch notifications. */
object Alerts {
    private const val CH = "y29_alerts"
    private const val NID_RING = 41
    private val h = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var oldVol = -1
    private var autoStop: Runnable? = null

    fun notify(ctx: Context, id: Int, title: String, text: String, stopAction: Boolean = false) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "هشدارهای ساعت", NotificationManager.IMPORTANCE_HIGH))
        val b = NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.ic_dialog_alert).setContentTitle(title).setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(!stopAction).setOngoing(stopAction)
        if (stopAction) {
            val pi = PendingIntent.getService(ctx, 1, Intent(ctx, SyncService::class.java).setAction(SyncService.A_STOP_RING), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(android.R.drawable.ic_media_pause, "توقف", pi)
        }
        try { nm.notify(id, b.build()) } catch (_: Exception) {}
    }

    fun cancel(ctx: Context, id: Int) { ctx.getSystemService(NotificationManager::class.java).cancel(id) }

    fun ring(ctx: Context) {
        stopRing(ctx)
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            oldVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val mp = MediaPlayer()
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            mp.setDataSource(ctx, uri); mp.isLooping = true; mp.prepare(); mp.start(); player = mp
            ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 400), 0))
        } catch (e: Exception) { AppBus.log("زنگ پیدا کردن گوشی: $e") }
        notify(ctx, NID_RING, "گوشی در حال زنگ‌خوردن است", "ساعت درخواست پیدا کردن گوشی داده", true)
        autoStop = Runnable { stopRing(ctx) }.also { h.postDelayed(it, 60_000) }
        AppBus.log("پیدا کردن گوشی: زنگ شروع شد")
    }

    fun stopRing(ctx: Context) {
        autoStop?.let { h.removeCallbacks(it) }; autoStop = null
        try { player?.stop(); player?.release() } catch (_: Exception) {}
        if (player != null) AppBus.log("پیدا کردن گوشی: زنگ متوقف شد")
        player = null
        try { ctx.getSystemService(Vibrator::class.java)?.cancel() } catch (_: Exception) {}
        if (oldVol >= 0) { try { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).setStreamVolume(AudioManager.STREAM_ALARM, oldVol, 0) } catch (_: Exception) {}; oldVol = -1 }
        cancel(ctx, NID_RING)
    }
}
