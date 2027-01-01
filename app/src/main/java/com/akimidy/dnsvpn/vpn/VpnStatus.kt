package com.akimidy.dnsvpn.vpn

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

/** Shared, thread-safe status and log buffer. The UI reads it; the service and engines write it. */
object VpnStatus {
    @Volatile var state: String = "Disconnected"
    @Volatile var resolver: String = ""
    private val lines = ConcurrentLinkedDeque<String>()

    fun set(newState: String, newResolver: String) {
        state = newState
        resolver = newResolver
    }

    fun log(message: String) {
        if (state == "Connected" && isRoutineEngineOutput(message)) return
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        lines.addLast("$stamp $message")
        while (lines.size > 500) lines.pollFirst()
        Log.i("AkimidyVpn", message)
    }

    fun logText(): String = lines.joinToString("\n")

    private fun isRoutineEngineOutput(message: String): Boolean {
        val engineOutput = message.startsWith("[dnstt]") || message.startsWith("[xray]")
        if (!engineOutput) return false
        val lower = message.lowercase()
        return listOf("warning", "error", "failed", "fatal", "panic").none(lower::contains)
    }
}
