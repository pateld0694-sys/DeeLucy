package com.example.nfctester

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Person/bed assignment returned by the web app for a tag UID. */
data class Assignment(
    val tagUid: String,
    val residentId: String,
    val name: String,
    val bed: String,
    val room: String,
    val ward: String,
    val notes: String,
    val lastStatus: String?,
    val lastStatusTime: String?,
)

sealed class LookupResult {
    data class Found(val assignment: Assignment) : LookupResult()
    data class NotAssigned(val uid: String) : LookupResult()
    data class Error(val message: String) : LookupResult()
}

/** Minimal blocking HTTP client for the Bed Check web app. Call from a background thread. */
class ApiClient(baseUrl: String, private val device: String) {

    private val base = baseUrl.trim().trimEnd('/')

    fun health(): String {
        val (code, body) = request("GET", "/api/health")
        return if (code == 200) "Connected to server" else "Server replied HTTP $code: $body"
    }

    fun lookup(uid: String): LookupResult = try {
        val path = "/api/tag/" + URLEncoder.encode(uid, "UTF-8") + "?device=" + URLEncoder.encode(device, "UTF-8")
        val (code, body) = request("GET", path)
        when (code) {
            200 -> {
                val j = JSONObject(body)
                LookupResult.Found(
                    Assignment(
                        tagUid = j.optString("tag_uid"),
                        residentId = j.optString("resident_id"),
                        name = j.optString("name"),
                        bed = j.optString("bed"),
                        room = j.optString("room"),
                        ward = j.optString("ward"),
                        notes = j.optString("notes"),
                        lastStatus = j.optString("last_status").takeIf { j.has("last_status") && !j.isNull("last_status") },
                        lastStatusTime = j.optString("last_status_time").takeIf { j.has("last_status_time") && !j.isNull("last_status_time") },
                    )
                )
            }
            404 -> LookupResult.NotAssigned(uid)
            else -> LookupResult.Error("Server replied HTTP $code")
        }
    } catch (e: IOException) {
        LookupResult.Error("Cannot reach server at $base (${e.javaClass.simpleName})")
    } catch (e: Exception) {
        LookupResult.Error("Unexpected error: ${e.message}")
    }

    /**
     * Returns null on success, otherwise an error message.
     * [checkedAt] is the phone's local time, "yyyy-MM-dd HH:mm:ss"; [timezone] e.g. "America/New_York (-05:00)".
     */
    fun sendStatus(uid: String, status: String, checkedAt: String, timezone: String): String? = try {
        val payload = JSONObject()
            .put("tag_uid", uid)
            .put("status", status)
            .put("device", device)
            .put("checked_at", checkedAt)
            .put("timezone", timezone)
            .toString()
        val (code, body) = request("POST", "/api/status", payload)
        if (code == 200) null else (runCatching { JSONObject(body).optString("error") }.getOrNull() ?: "HTTP $code")
    } catch (e: IOException) {
        "Cannot reach server at $base (${e.javaClass.simpleName})"
    }

    private fun request(method: String, path: String, jsonBody: String? = null): Pair<Int, String> {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(jsonBody.toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return code to body
        } finally {
            conn.disconnect()
        }
    }
}
