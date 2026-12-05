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

    private fun progressString(
        file: File, fraction: Double, path: String, chapter: Triple<String, Int, Int>? = null
    ): String {
        if (file.name.endsWith(".epub", ignoreCase = true)) {
            if (chapter != null) EpubPos.xpointerInChapter(file, chapter.first, chapter.second, chapter.third)?.let { return it }
            EpubPos.xpointerAt(file, fraction)?.let { return it }
        }
        // PDFs etc.: KOReader expects a page number.
        val total = totalPages(path) ?: return ""
        return Math.max(1, Math.round(fraction * total).toInt()).toString()
    }

    private fun lastFrac(path: String): Double? {
        val j = JSONObject(prefs.getString("lastfrac", "{}") ?: "{}")
        return if (j.has(path)) j.optDouble(path) else null
    }

    private fun setLastFrac(path: String, frac: Double) {
        val j = JSONObject(prefs.getString("lastfrac", "{}") ?: "{}")
        j.put(path, frac)
        prefs.edit().putString("lastfrac", j.toString()).apply()
    }

    /** Path of the book NeoReader opened most recently (it bumps lastAccess on open). */
    fun latestOpenedPath(): String? {
        val c = try {
            ctx.contentResolver.query(URI, arrayOf("nativeAbsolutePath", "lastAccess"), null, null, null)
        } catch (e: Exception) {
            null
        } ?: return null
        var best: String? = null
        var bestT = Long.MIN_VALUE
        c.use {
            while (it.moveToNext()) {
                val p = it.getString(0) ?: continue
                val t = it.getLong(1)
                if (t > bestT) { bestT = t; best = p }
            }
        }
        return best
    }

    class Remote(val pct: Double, val device: String)

    fun autoPull(): Boolean = prefs.getBoolean("pull_auto", false)

    /** Server position for this book if another device is at least [minAhead] beyond [localFrac]. */
    fun remoteAhead(path: String, localFrac: Double, minAhead: Double = 0.02): Remote? {
        val server = prefs.getString("server", "") ?: ""
        val user = prefs.getString("user", "") ?: ""
        val key = prefs.getString("key", "") ?: ""
        if (server.isBlank() || user.isBlank() || key.isBlank()) return null
        val file = File(path)
        if (!file.isFile) return null
        return try {
            val doc = if (prefs.getBoolean("filename_hash", false)) Hashing.md5Hex(file.name)
            else Hashing.partialMd5(file)
            val j = KoSyncClient(server, user, key).get(doc) ?: return null
            if (j.optString("device_id") == deviceId()) return null
            val pct = j.optDouble("percentage", -1.0)
            if (pct < 0 || pct - localFrac < minAhead) return null
            Remote(pct, j.optString("device", "Another device"))
        } catch (e: Exception) {
            null
        }
    }

    /** Push a position read live from the reader UI, while the screen (and Wi-Fi) are still on. */
    @Synchronized
    fun pushLive(path: String, frac: Double, chapter: Triple<String, Int, Int>? = null) {
        val server = prefs.getString("server", "") ?: ""
        val user = prefs.getString("user", "") ?: ""
        val key = prefs.getString("key", "") ?: ""
        if (server.isBlank() || user.isBlank() || key.isBlank()) return
        val last = lastFrac(path)
        if (last != null && Math.abs(last - frac) < 0.002) return
        val file = File(path)
        if (!file.isFile) return
        val label = file.nameWithoutExtension.take(40) + " " + Math.round(frac * 100) + "%"
        try {
            val doc = if (prefs.getBoolean("filename_hash", false)) Hashing.md5Hex(file.name)
            else Hashing.partialMd5(file)
            val code = KoSyncClient(server, user, key)
                .put(doc, progressString(file, frac, path, chapter), frac, Build.MODEL, deviceId())
            if (code == 200) {
                setLastFrac(path, frac)
                setStatus(ctx, "Live push: $label")
            } else {
                setStatus(ctx, "Live push failed (HTTP $code): $label")
            }
        } catch (e: java.io.IOException) {
            setStatus(ctx, "Live push offline (${e.javaClass.simpleName}): $label")
        } catch (e: Exception) {
            setStatus(ctx, "Live push error (${e.javaClass.simpleName}): $label")
        }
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
            val seen = lastFrac(r.path)
            if (seen != null && Math.abs(seen - frac) < 0.01) { pushed.put(r.path, r.progress); continue }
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
                    pushed.put(r.path, r.progress); setLastFrac(r.path, frac); ok++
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
