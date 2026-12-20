package com.example.y29health

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager

/** Incoming call -> real caller number + contact name to the watch (0x55 frame), like Fere Fit. 1 ringing, 3 answered, 4 ended. */
class CallReceiver : BroadcastReceiver() {
    companion object {
        private var prev = TelephonyManager.EXTRA_STATE_IDLE; private var lastRing = ""
        @Volatile var outgoing = false; @Volatile var outSent = false; @Volatile var sent = false
    }

    override fun onReceive(ctx: Context, i: Intent) {
        try {
            Prefs.init(ctx.applicationContext)
            if (!Prefs.s.callOn) return
            if (i.action == Intent.ACTION_NEW_OUTGOING_CALL) { // fires BEFORE the call is placed, so the watch already has the name when its call screen opens
                val n = i.getStringExtra(Intent.EXTRA_PHONE_NUMBER) ?: return
                if (sent && lastRing == n) return
                lastRing = n; sent = true; outSent = true
                AppBus.log("تماس خروجی: $n")
                SyncService.instance?.callEvent(1, n, nameOf(ctx, n)); return
            }
            val st = i.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
            val num = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""
            val svc = SyncService.instance
            when (st) {
                TelephonyManager.EXTRA_STATE_RINGING -> if (num.isNotEmpty() && num != lastRing) {
                    lastRing = num; sent = true; svc?.callEvent(1, num, nameOf(ctx, num))
                }
                TelephonyManager.EXTRA_STATE_OFFHOOK ->
                    if (prev == TelephonyManager.EXTRA_STATE_RINGING) svc?.callEvent(3, lastRing, nameOf(ctx, lastRing))
                    else if (prev == TelephonyManager.EXTRA_STATE_IDLE) { outgoing = true; outSent = false } // outgoing call: name comes from the call notification
                TelephonyManager.EXTRA_STATE_IDLE -> if (prev != TelephonyManager.EXTRA_STATE_IDLE) { if (sent) svc?.callEvent(4, lastRing, ""); sent = false; outgoing = false; outSent = false; lastRing = "" }
            }
            prev = st
        } catch (e: Exception) { AppBus.log("تماس: $e") }
    }

    private fun nameOf(ctx: Context, num: String): String = try {
        ctx.contentResolver.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(num)),
            arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) ?: "" else "" } ?: ""
    } catch (e: Exception) { "" }
}
