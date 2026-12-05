package com.andygev35.neo2kosync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED &&
            Syncer.sp(context).getBoolean("enabled", false)
        ) {
            context.startForegroundService(Intent(context, SyncService::class.java))
        }
    }
}
