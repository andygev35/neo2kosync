package com.andygev35.neo2kosync

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.Executors

/**
 * Watches NeoReader's footer ("26/629") while the screen is on, and pushes the position a few
 * seconds after you stop turning pages. Boox turns Wi-Fi off the moment the screen sleeps, so
 * pushing from the screen-off hook is too late; this pushes while the network is still up.
 *
 * Book identity comes from the Onyx library: NeoReader bumps `lastAccess` when a book opens.
 */
class ReaderWatcherService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()

    private var path: String? = null
    private var basePage = -1 // first page seen after the book opened; no push until it changes
    private var page = -1
    private var total = -1

    private val resolve = Runnable {
        exec.execute { path = Syncer(this@ReaderWatcherService).latestOpenedPath() }
    }

    private val push = Runnable {
        val pg = page
        val t = total
        if (pg < 0 || t <= 0 || pg == basePage) return@Runnable
        val known = path
        exec.execute {
            val syncer = Syncer(this@ReaderWatcherService)
            val book = known ?: syncer.latestOpenedPath() ?: return@execute
            path = book
            syncer.pushLive(book, pg.toDouble() / t.toDouble())
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() != "com.onyx.kreader") return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.className?.toString()?.contains("ReaderTab") == true
        ) {
            // Reader opened or resumed: forget the old book, re-resolve it shortly.
            path = null
            basePage = -1
            page = -1
            handler.removeCallbacks(resolve)
            handler.postDelayed(resolve, 1500L)
        }

        val root = rootInActiveWindow ?: return
        val node = root.findAccessibilityNodeInfosByViewId("com.onyx.kreader:id/page_name")
            .firstOrNull() ?: return
        val text = node.text?.toString() ?: return
        val m = Regex("(\\d+)\\s*/\\s*(\\d+)").find(text) ?: return
        val pg = m.groupValues[1].toIntOrNull() ?: return
        val t = m.groupValues[2].toIntOrNull() ?: return
        if (t <= 0) return

        total = t
        if (basePage < 0) {
            basePage = pg
            page = pg
            return
        }
        if (pg != page) {
            page = pg
            handler.removeCallbacks(push)
            handler.postDelayed(push, 6000L)
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        exec.shutdown()
        super.onDestroy()
    }
}
