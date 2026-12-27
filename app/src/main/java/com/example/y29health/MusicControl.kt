package com.example.y29health

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.KeyEvent

/** Phone music <-> watch. Watch 99 <key>: 1 play/pause, 2 play, 3 previous, 4 next, 5 volume up, 6 volume down (from vendor code, unverified). Track names go out as 99 02 <1 artist|2 title> frames. */
object MusicControl {
    private var msm: MediaSessionManager? = null
    private var started = false
    private var cur: MediaController? = null
    private var lastKey = ""
    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { publish(metadata) }
    }
    private val sessListener = MediaSessionManager.OnActiveSessionsChangedListener { attach(it) }

    /** Needs notification access (already used for notifications). Call from the main thread. */
    fun start(ctx: Context) {
        if (started) return
        try {
            val cn = ComponentName(ctx, Notifier::class.java)
            val m = ctx.getSystemService(MediaSessionManager::class.java); msm = m
            m.addOnActiveSessionsChangedListener(sessListener, cn)
            attach(m.getActiveSessions(cn)); started = true
        } catch (e: Exception) { AppBus.log("موسیقی: $e") }
    }

    private fun attach(list: List<MediaController>?) {
        try { cur?.unregisterCallback(cb) } catch (_: Exception) {}
        cur = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        cur?.registerCallback(cb)
        publish(cur?.metadata)
    }

    private fun publish(m: MediaMetadata?) {
        if (m == null || !Prefs.s.musicOn) return
        val t = m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return
        val a = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        val k = "$a|$t"; if (k == lastKey) return
        lastKey = k
        SyncService.instance?.sendMusicInfo(a, t)
    }

    /** Re-send the current track (after a reconnect). */
    fun resend() { lastKey = ""; publish(cur?.metadata) }

    private fun mediaKey(ctx: Context, code: Int) {
        val am = ctx.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    fun handle(ctx: Context, key: Int) {
        AppBus.log("کنترل موسیقی از ساعت: کلید $key")
        val am = ctx.getSystemService(AudioManager::class.java)
        val tc = cur?.transportControls
        when (key) {
            1 -> if (cur != null) { if (cur?.playbackState?.state == PlaybackState.STATE_PLAYING) tc?.pause() else tc?.play() } else mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            2 -> if (tc != null) tc.play() else mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY)
            0, 7 -> if (tc != null) tc.pause() else mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE)
            3 -> if (tc != null) tc.skipToPrevious() else mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            4 -> if (tc != null) tc.skipToNext() else mediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
            5 -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            6 -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        }
    }
}
