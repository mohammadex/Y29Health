package com.example.y29health

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Forwards chosen apps' notifications and incoming-call notifications (title = contact name) to the watch. */
class Notifier : NotificationListenerService() {
    companion object {
        val CALL_PKGS = setOf("com.android.incallui", "com.samsung.android.incallui", "com.google.android.dialer", "com.android.server.telecom", "com.samsung.android.dialer")
    }
    override fun onListenerConnected() { AppBus.log("دسترسی اعلان‌ها فعال است"); Prefs.init(applicationContext); MusicControl.start(applicationContext) }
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
            if (isCall) { // normally CallReceiver sends calls; fallback for incoming when its broadcast was not delivered
                val ringing = try { (getSystemService(TELEPHONY_SERVICE) as android.telephony.TelephonyManager).callState == android.telephony.TelephonyManager.CALL_STATE_RINGING } catch (_: Exception) { false }
                if (s.callOn && (ringing || (n.actions?.size ?: 0) >= 2) && !CallReceiver.sent && title.isNotBlank()) {
                    CallReceiver.sent = true
                    val isNum = title.all { it.isDigit() || it in "+ -()" }
                    svc.callEvent(1, if (isNum) title else "", if (isNum) "" else title)
                }
                return
            }
            if (!s.noticeOn || pkg !in s.noticeApps.split(',')) return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val t = Protocol.clean(title).take(14); val bd = Protocol.clean(body)
            val text = if (bd.isBlank()) t else if (t.isBlank()) bd else "$t: $bd"
            val key = pkg + text
            if (key == lastKey && now - lastAt < 5_000) return
            lastKey = key; lastAt = now
            svc.notice(Protocol.noticeType(pkg), text)
        } catch (e: Exception) { AppBus.log("اعلان: $e") }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        try {
            Prefs.init(applicationContext)
            if (sbn.notification?.category == Notification.CATEGORY_CALL && Prefs.s.callOn) {
                lastKey = ""
                if (CallReceiver.sent) { CallReceiver.sent = false; CallReceiver.outgoing = false; SyncService.instance?.callEvent(4, "", "") }
            }
        } catch (e: Exception) { AppBus.log("اعلان: $e") }
    }
}
