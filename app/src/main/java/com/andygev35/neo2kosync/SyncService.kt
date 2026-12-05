package com.andygev35.neo2kosync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import java.util.concurrent.Executors

/**
 * Lightweight foreground service. NeoReader only flushes progress to its library when the book
 * pauses (screen lock, leaving the book), so we sync a few seconds after screen off / unlock and
 * whenever the provider notifies us. No polling loop.
 */
class SyncService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()

    private val trigger = Runnable {
        // Keep the CPU awake long enough to finish the request after the screen turns off.
        val wl = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "neo2kosync:sync")
        wl.acquire(30_000L)
        exec.execute {
            try {
                Syncer(this@SyncService).run()
            } catch (e: Exception) {
                Syncer.setStatus(this@SyncService, "Error: ${e.javaClass.simpleName} ${e.message ?: ""}")
            } finally {
                if (wl.isHeld) wl.release()
            }
        }
    }

    private fun schedule(delayMs: Long) {
        handler.removeCallbacks(trigger)
        handler.postDelayed(trigger, delayMs)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            schedule(if (intent.action == Intent.ACTION_SCREEN_OFF) 1500L else 5000L)
        }
    }

    // Wi-Fi is typically off while the screen sleeps; retry as soon as a network comes back.
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            schedule(2000L)
        }
    }

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            schedule(5000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val channelId = "sync"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Sync", NotificationManager.IMPORTANCE_MIN)
        )
        val n = Notification.Builder(this, channelId)
            .setContentTitle("Neo2KOSync")
            .setContentText("Syncing NeoReader progress")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .build()
        startForeground(1, n)

        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        try {
            contentResolver.registerContentObserver(Syncer.URI, true, observer)
        } catch (e: Exception) {
            // Provider may not notify; the screen triggers still work.
        }
        try {
            getSystemService(ConnectivityManager::class.java)
                .registerDefaultNetworkCallback(netCallback)
        } catch (e: Exception) {
            // Screen triggers still work.
        }
        schedule(2000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        schedule(1000L)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(trigger)
        try { unregisterReceiver(receiver) } catch (e: Exception) {}
        try { contentResolver.unregisterContentObserver(observer) } catch (e: Exception) {}
        try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) } catch (e: Exception) {}
        exec.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
