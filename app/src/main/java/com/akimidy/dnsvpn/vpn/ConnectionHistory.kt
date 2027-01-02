package com.akimidy.dnsvpn.vpn

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ConnectionHistory {
    private const val PREFS = "connection_history"
    private const val KEY_EVENTS = "events"
    private const val MAX_EVENTS = 200
    private val lock = Any()

    fun record(context: Context, message: String) {
        synchronized(lock) {
            try {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val events = read(prefs.getString(KEY_EVENTS, null))
                events.put(
                    JSONObject()
                        .put("time", System.currentTimeMillis())
                        .put("message", message)
                )
                val trimmed = JSONArray()
                for (index in (events.length() - MAX_EVENTS).coerceAtLeast(0) until events.length()) {
                    trimmed.put(events.getJSONObject(index))
                }
                check(prefs.edit().putString(KEY_EVENTS, trimmed.toString()).commit()) {
                    "Could not save connection history."
                }
            } catch (e: Exception) {
                Log.e("AkimidyVpn", "Could not record connection history", e)
            }
        }
    }

    fun entries(context: Context): List<String> = synchronized(lock) {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_EVENTS, null)
        val events = read(raw)
        (0 until events.length()).mapNotNull { index ->
            val event = events.optJSONObject(index) ?: return@mapNotNull null
            val time = event.optLong("time", 0L)
            val message = event.optString("message").takeIf(String::isNotBlank) ?: return@mapNotNull null
            "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(time))}  $message"
        }
    }

    fun clear(context: Context) {
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_EVENTS).commit()) {
            "Could not clear connection history."
        }
    }

    private fun read(raw: String?): JSONArray {
        if (raw.isNullOrBlank()) return JSONArray()
        return try {
            JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
    }
}
