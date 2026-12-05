package com.andygev35.neo2kosync

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Minimal client for the KOReader sync protocol (kosync). [key] is md5(password). */
class KoSyncClient(base: String, private val user: String, private val key: String) {
    private val root = base.trim().trimEnd('/')

    private fun open(method: String, path: String): HttpURLConnection {
        val c = URL(root + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15000
        c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/vnd.koreader.v1+json")
        c.setRequestProperty("x-auth-user", user)
        c.setRequestProperty("x-auth-key", key)
        return c
    }

    /** HTTP status of GET /users/auth (200 = credentials accepted). */
    fun auth(): Int {
        val c = open("GET", "/users/auth")
        return try { c.responseCode } finally { c.disconnect() }
    }

    /** HTTP status of PUT /syncs/progress (200 = stored). */
    fun put(
        document: String,
        progress: String,
        percentage: Double,
        device: String,
        deviceId: String
    ): Int {
        val c = open("PUT", "/syncs/progress")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        val body = JSONObject()
            .put("document", document)
            .put("progress", progress)
            .put("percentage", percentage)
            .put("device", device)
            .put("device_id", deviceId)
            .toString()
        return try {
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            c.responseCode
        } finally {
            c.disconnect()
        }
    }

    /** GET /syncs/progress/{document}; null if the server has nothing for it. (Used by the pull half later.) */
    fun get(document: String): JSONObject? {
        val c = open("GET", "/syncs/progress/$document")
        return try {
            if (c.responseCode != 200) null
            else JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }
}
