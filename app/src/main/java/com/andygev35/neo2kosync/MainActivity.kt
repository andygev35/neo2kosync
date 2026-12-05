package com.andygev35.neo2kosync

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var server: EditText
    private lateinit var user: EditText
    private lateinit var pass: EditText
    private lateinit var filenameHash: CheckBox
    private lateinit var autoPull: CheckBox
    private lateinit var status: TextView

    private fun hasAllFiles(): Boolean =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Syncer.sp(this)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        server = EditText(this).apply {
            hint = "KOSync server URL"
            setText(p.getString("server", "https://kosync.andygev35.com"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        user = EditText(this).apply {
            hint = "Username"
            setText(p.getString("user", ""))
        }
        pass = EditText(this).apply {
            hint = if (p.getString("key", "").isNullOrEmpty()) "Password"
            else "Password (leave blank to keep saved)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        filenameHash = CheckBox(this).apply {
            text = "Match documents by filename instead of KOReader's binary hash"
            isChecked = p.getBoolean("filename_hash", false)
        }
        autoPull = CheckBox(this).apply {
            text = "When a book opens and another device is ahead, jump automatically (otherwise ask)"
            isChecked = p.getBoolean("pull_auto", false)
        }
        val save = Button(this).apply { text = "Save and start" }
        val test = Button(this).apply { text = "Test login" }
        val files = Button(this).apply { text = "Grant all-files access" }
        val syncNow = Button(this).apply { text = "Sync now" }
        val watcher = Button(this).apply { text = "Enable page watcher (accessibility)" }
        status = TextView(this).apply { setPadding(0, pad, 0, 0) }

        for (v in listOf(server, user, pass, filenameHash, autoPull, save, test, files, watcher, syncNow, status)) col.addView(v)
        setContentView(ScrollView(this).apply { addView(col) })

        save.setOnClickListener {
            val e = p.edit()
                .putString("server", server.text.toString().trim())
                .putString("user", user.text.toString().trim())
                .putBoolean("filename_hash", filenameHash.isChecked)
                .putBoolean("pull_auto", autoPull.isChecked)
                .putBoolean("enabled", true)
            if (pass.text.isNotEmpty()) e.putString("key", Hashing.md5Hex(pass.text.toString()))
            e.apply()
            pass.setText("")
            startForegroundService(Intent(this, SyncService::class.java))
            refresh()
        }
        test.setOnClickListener {
            val key = if (pass.text.isNotEmpty()) Hashing.md5Hex(pass.text.toString())
            else p.getString("key", "") ?: ""
            val u = user.text.toString().trim()
            val s = server.text.toString().trim()
            status.text = "Testing login..."
            thread {
                val msg = try {
                    val code = KoSyncClient(s, u, key).auth()
                    if (code == 200) "Login OK" else "Server answered HTTP $code"
                } catch (ex: Exception) {
                    "Failed: ${ex.javaClass.simpleName} ${ex.message ?: ""}"
                }
                runOnUiThread { status.text = msg }
            }
        }
        files.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        }
        watcher.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        syncNow.setOnClickListener {
            status.text = "Syncing..."
            thread {
                try { Syncer(this).run() } catch (ex: Exception) {
                    Syncer.setStatus(this, "Error: ${ex.javaClass.simpleName} ${ex.message ?: ""}")
                }
                runOnUiThread { refresh() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val s = Syncer.sp(this).getString("status", "No sync yet")
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )?.contains(packageName) == true
        status.text = "All-files access: ${if (hasAllFiles()) "granted" else "NOT granted"}\n" +
            "Page watcher: ${if (enabled) "on" else "OFF (live push disabled)"}\n$s"
    }
}
