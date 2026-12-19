package com.example.y29health

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Forwards chosen apps' notifications and incoming-call notifications (title = contact name) to the watch. */
class Notifier : NotificationListenerService() {
    companion object {
        val CALL_PKGS = setOf("com.android.incallui", "com.samsung.android.incallui", "com.google.android.dialer", "com.android.server.telecom", "com.samsung.android.dialer")
    }
    override fun onListenerConnected() { AppBus.log("دسترسی اعلان‌ها فعال است") }
    private var lastKey = ""
    private var lastAt = 0L

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            Prefs.init(applicationContext)
            val s = Prefs.s; val n = sbn.notification ?: return; val pkg = sbn.packageName
            val svc = SyncService.instance ?: return
            val title = n.extras.getString("android.title") ?: ""
            val body = n.extras.getCharSequence("android.text")?.toString() ?: ""
            val now = System.currentTimeMillis()
            val isCall = n.category == Notification.CATEGORY_CALL || pkg in CALL_PKGS
            if (isCall) AppBus.log("اعلان تماس دیده شد: $pkg — «$title» (تماس=${s.callOn})")
            if (isCall) { // incoming calls are sent by CallReceiver; outgoing: send the contact name from the call notification (experimental)
                if (s.callOn && CallReceiver.outgoing && !CallReceiver.outSent && title.isNotBlank()) {
                    CallReceiver.outSent = true; CallReceiver.sent = true; svc.callEvent(3, "", title.take(16))
                }
                return
            }
            if (!s.noticeOn || pkg !in s.noticeApps.split(',')) return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val text = (if (body.isBlank()) title else "$title: $body").take(60)
            val key = pkg + text
            if (key == lastKey && now - lastAt < 5_000) return
            lastKey = key; lastAt = now
            svc.notice(Protocol.noticeType(pkg), text)
        } catch (e: Exception) { AppBus.log("اعلان: $e") }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        try {
            Prefs.init(applicationContext)
            if (sbn.notification?.category == Notification.CATEGORY_CALL && Prefs.s.callOn && lastKey.isNotEmpty()) {
                lastKey = ""
            }
        } catch (e: Exception) { AppBus.log("اعلان: $e") }
    }
}
