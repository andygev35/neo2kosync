package com.andygev35.neo2kosync

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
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
    private var chapter: Triple<String, Int, Int>? = null

    private var pullPending = false
    private var overlay: View? = null
    private var jumpPage = -1
    private var jumpTyped = 0
    private var jumpDeadline = 0L
    private var lastOpen = 0L

    private val resolve = Runnable {
        exec.execute {
            path = Syncer(this@ReaderWatcherService).latestOpenedPath()
            handler.post { maybePull() }
        }
    }

    private val tick = Runnable { driveJump() }

    private val closeMenu = Runnable {
        val root = rootInActiveWindow ?: return@Runnable
        if (root.findAccessibilityNodeInfosByViewId("$ID/reader_function_bar").isNotEmpty())
            performGlobalAction(GLOBAL_ACTION_BACK)
    }

    /** On book open: if another device is further ahead, offer (or just do) the jump. */
    private fun maybePull() {
        val book = path ?: return
        if (!pullPending || basePage < 0 || total <= 0) return
        pullPending = false
        val pg = basePage
        val t = total
        exec.execute {
            val syncer = Syncer(this@ReaderWatcherService)
            val r = syncer.remoteAhead(book, pg.toDouble() / t) ?: return@execute
            val target = Math.floor(r.pct * t).toInt().coerceIn(1, t)
            if (target <= pg) return@execute
            handler.post { if (syncer.autoPull()) startJump(target) else showPopup(r, target, pg, t) }
        }
    }

    private fun dismissOverlay() {
        overlay?.let {
            try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (e: Exception) {}
        }
        overlay = null
    }

    private fun showPopup(r: Syncer.Remote, target: Int, pg: Int, t: Int) {
        dismissOverlay()
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(16), px(20), px(16))
            background = GradientDrawable().apply { setColor(Color.WHITE); setStroke(px(2), Color.BLACK) }
        }
        box.addView(TextView(this).apply {
            setTextColor(Color.BLACK)
            textSize = 18f
            text = "${r.device} is at ${Math.round(r.pct * 100)}% (about page $target of $t).\n" +
                "You are on page $pg. Jump ahead?"
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(12), 0, 0) }
        val stay = Button(this).apply { text = "Stay here"; setOnClickListener { dismissOverlay() } }
        val go = Button(this).apply { text = "Jump to page $target"; setOnClickListener { dismissOverlay(); startJump(target) } }
        val w = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(stay, w)
        row.addView(go, w)
        box.addView(row)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE
        ).apply { gravity = Gravity.BOTTOM; y = px(24); x = 0 }
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).addView(box, lp)
            overlay = box
            handler.postDelayed({ if (overlay === box) dismissOverlay() }, 45000L)
        } catch (e: Exception) {
        }
    }

    private fun startJump(target: Int) {
        jumpPage = target
        jumpTyped = 0
        lastOpen = 0L
        jumpDeadline = System.currentTimeMillis() + 25000L
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 300L)
    }

    private fun tapKey(root: AccessibilityNodeInfo, ch: Char): Boolean {
        val rv = root.findAccessibilityNodeInfosByViewId("$ID/recycler_view_content").firstOrNull() ?: return false
        for (i in 0 until rv.childCount) {
            val c = rv.getChild(i) ?: continue
            if (c.getChild(0)?.text?.toString() == ch.toString())
                return c.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        return false
    }

    /** Opens NeoReader's go-to-page dialog, types the page on its keypad and presses OK. */
    private fun driveJump() {
        if (jumpPage < 0) return
        if (System.currentTimeMillis() > jumpDeadline) { jumpPage = -1; return }
        val root = rootInActiveWindow
        if (root != null) {
            val dialog = root.findAccessibilityNodeInfosByViewId("$ID/tv_input_content").firstOrNull()
            if (dialog != null) {
                val digits = jumpPage.toString()
                if (jumpTyped < digits.length) {
                    if (tapKey(root, digits[jumpTyped])) jumpTyped++
                } else {
                    root.findAccessibilityNodeInfosByViewId("$ID/button_positive").firstOrNull()
                        ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    jumpPage = -1
                    handler.postDelayed(closeMenu, 1500L)
                    return
                }
            } else {
                val now = System.currentTimeMillis()
                if (now - lastOpen > 1500L) {
                    val n = root.findAccessibilityNodeInfosByViewId("$ID/vl_page_num").firstOrNull()
                        ?: root.findAccessibilityNodeInfosByViewId("$ID/page_name").firstOrNull()
                    if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) lastOpen = now
                }
            }
        }
        handler.postDelayed(tick, 500L)
    }

    private val push = Runnable {
        val pg = page
        val t = total
        val ch = chapter
        if (pg < 0 || t <= 0 || pg == basePage) return@Runnable
        val known = path
        exec.execute {
            val syncer = Syncer(this@ReaderWatcherService)
            val book = known ?: syncer.latestOpenedPath() ?: return@execute
            path = book
            syncer.pushLive(book, pg.toDouble() / t.toDouble(), ch)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() != "com.onyx.kreader") return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.className?.toString()?.contains("ReaderTab") == true
        ) {
            // Reader opened or resumed: forget the old book, re-resolve it shortly.
            path = null
            pullPending = true
            jumpPage = -1
            dismissOverlay()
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
        chapter = root.findAccessibilityNodeInfosByViewId("com.onyx.kreader:id/tvChapter")
            .firstOrNull()?.text?.toString()?.let {
                Regex("^(.*?)\\s*\\((\\d+)\\s*/\\s*(\\d+)\\)\\s*$").find(it.trim())?.let { c ->
                    val i = c.groupValues[2].toIntOrNull()
                    val n = c.groupValues[3].toIntOrNull()
                    if (i != null && n != null) Triple(c.groupValues[1], i, n) else null
                }
            }
        if (basePage < 0) {
            basePage = pg
            page = pg
            maybePull()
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
        dismissOverlay()
        handler.removeCallbacksAndMessages(null)
        exec.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val ID = "com.onyx.kreader:id"
    }
}
