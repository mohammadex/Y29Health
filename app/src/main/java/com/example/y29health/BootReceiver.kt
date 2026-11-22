package com.example.y29health

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            Prefs.init(context)
            if (Prefs.s.autoStart) SyncService.start(context)
        } catch (_: Exception) {}
    }
}
