package com.andygev35.neo2kosync

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Reads the Onyx library (Metadata table), and pushes books whose NeoReader progress changed
 * since the last push to the KOSync server.
 *
 * The first run only records a baseline, so installing the app never uploads your whole library.
 */
class Syncer(private val ctx: Context) {
    companion object {
        val URI: Uri = Uri.parse("content://com.onyx.content.database.ContentProvider/Metadata")

        fun sp(ctx: Context): SharedPreferences =
            ctx.getSharedPreferences("n2k", Context.MODE_PRIVATE)

        fun setStatus(ctx: Context, msg: String) {
            val t = SimpleDateFormat("MMM d HH:mm", Locale.US).format(Date())
            sp(ctx).edit().putString("status", "$t  $msg").apply()
        }
    }

    private val prefs = sp(ctx)

    private class Row(val path: String, val progress: String) {
        /** NeoReader stores progress as "465/10000". */
        val fraction: Double? get() {
            val p = progress.split('/')
            if (p.size != 2) return null
            val n = p[0].toDoubleOrNull() ?: return null
            val d = p[1].toDoubleOrNull() ?: return null
            return if (d > 0) (n / d).coerceIn(0.0, 1.0) else null
        }
    }

    private fun readRows(): List<Row>? {
        val out = ArrayList<Row>()
        val c = try {
            ctx.contentResolver.query(URI, arrayOf("nativeAbsolutePath", "progress"), null, null, null)
        } catch (e: Exception) {
            null
        } ?: return null
        c.use {
            while (it.moveToNext()) {
                val path = it.getString(0) ?: continue
                val progress = it.getString(1) ?: continue
                out.add(Row(path, progress))
            }
        }
        return out
    }

    private fun totalPages(path: String): Int? {
        val c = try {
            ctx.contentResolver.query(
                URI, arrayOf("extraAttributes"), "nativeAbsolutePath=?", arrayOf(path), null
            )
        } catch (e: Exception) {
            null
        } ?: return null
        c.use {
            if (!it.moveToFirst()) return null
            val json = it.getString(0) ?: return null
            return Regex("\"total_page\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull()
        }
    }

    private fun deviceId(): String {
        var id = prefs.getString("device_id", null)
        if (id == null) {
            id = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)
            prefs.edit().putString("device_id", id).apply()
        }
        return id
    }

    private fun progressString(file: File, fraction: Double, path: String): String {
        if (file.name.endsWith(".epub", ignoreCase = true)) {
            EpubPos.xpointerAt(file, fraction)?.let { return it }
        }
        // PDFs etc.: KOReader expects a page number.
        val total = totalPages(path) ?: return ""
        return Math.max(1, Math.round(fraction * total).toInt()).toString()
    }

    @Synchronized
    fun run() {
        val server = prefs.getString("server", "") ?: ""
        val user = prefs.getString("user", "") ?: ""
        val key = prefs.getString("key", "") ?: ""
        if (server.isBlank() || user.isBlank() || key.isBlank()) {
            setStatus(ctx, "Not configured"); return
        }
        val rows = readRows()
        if (rows == null) {
            setStatus(ctx, "Cannot read the Onyx library provider"); return
        }

        val pushed = JSONObject(prefs.getString("pushed", "{}") ?: "{}")
        val firstRun = !prefs.getBoolean("baseline", false)
        val client = KoSyncClient(server, user, key)
        val filenameHash = prefs.getBoolean("filename_hash", false)
        var ok = 0
        var failed = 0
        var lastErr = ""
        var offline = false

        for (r in rows) {
            if (firstRun) { pushed.put(r.path, r.progress); continue }
            if (pushed.optString(r.path, "") == r.progress) continue
            val frac = r.fraction ?: continue
            val file = File(r.path)
            if (!file.isFile) continue
            val (doc, prog) = try {
                Pair(
                    if (filenameHash) Hashing.md5Hex(file.name) else Hashing.partialMd5(file),
                    progressString(file, frac, r.path)
                )
            } catch (e: Exception) {
                failed++; lastErr = "read " + e.javaClass.simpleName + ": " + (e.message ?: "")
                continue
            }
            try {
                val code = client.put(doc, prog, frac, Build.MODEL, deviceId())
                if (code == 200) {
                    pushed.put(r.path, r.progress); ok++
                } else {
                    failed++; lastErr = "HTTP $code"
                }
            } catch (e: java.io.IOException) {
                // No route / DNS failure (Wi-Fi is usually off right after screen-off).
                // Leave the change unpushed; the network callback retries when Wi-Fi returns.
                offline = true; lastErr = e.javaClass.simpleName
                break
            } catch (e: Exception) {
                failed++; lastErr = e.javaClass.simpleName + ": " + (e.message ?: "")
            }
        }

        prefs.edit().putString("pushed", pushed.toString()).putBoolean("baseline", true).apply()
        setStatus(
            ctx,
            when {
                offline -> "Offline; will retry when the network returns ($lastErr)"
                firstRun -> "Baseline saved for ${rows.size} books; changes will sync from now on"
                failed > 0 -> "Pushed $ok, failed $failed ($lastErr)"
                ok > 0 -> "Pushed $ok book(s)"
                else -> "Checked, nothing changed"
            }
        )
    }
}
