package com.akimidy.dnsvpn.account

import org.json.JSONArray
import org.json.JSONObject

data class VpnAccount(
    val serverAddress: String = "127.0.0.1",
    val serverPort: Int = 80,
    val name: String,
    val domain: String,
    val pubkey: String,
    val resolvers: List<String> = listOf("8.8.8.8:53", "1.1.1.1:53", "9.9.9.9:53"),
    val protocol: String = "vless",
    val id: String,
    val path: String = "/vless",
    val host: String = "",
    val dnsMode: String = "udp",
    val dohUrl: String = "",
    val dotHost: String = "",
    val muxEnabled: Boolean = false
) {
    fun validate(): String? {
        if (serverAddress.isBlank()) return "Set the DNSTT server's forwarding target address."
        if (serverPort !in 1..65535) return "DNSTT forwarding target port must be between 1 and 65535."
        if (domain.isBlank() || domain.contains("[")) return "Set your actual DNS tunnel domain."
        if (pubkey.isBlank() || pubkey.contains("[")) return "Set your actual DNSTT public key."
        if (id.isBlank() || id.contains("[")) return "Set the VLESS/VMess UUID or Trojan password."
        if (protocol !in setOf("vless", "vmess", "trojan")) return "Protocol must be vless, vmess, or trojan."
        if (path !in setOf("/vless", "/vmess", "/trojan")) return "Path must be /vless, /vmess, or /trojan."
        if (dnsMode !in setOf("udp", "doh", "dot")) return "DNS mode must be udp, doh, or dot."
        if (dnsMode == "udp" && resolvers.isEmpty()) return "Add at least one DNS resolver."
        if (dnsMode == "doh" && !dohUrl.startsWith("https://")) return "DoH URL must start with https://."
        if (dnsMode == "dot" && dotHost.isBlank()) return "Set a DNS-over-TLS host:port."
        return null
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("serverAddress", serverAddress).put("serverPort", serverPort)
            .put("name", name); put("domain", domain); put("pubkey", pubkey)
        put("resolvers", JSONArray(resolvers)); put("protocol", protocol); put("id", id)
        put("path", path); put("host", host); put("dnsMode", dnsMode)
        put("dohUrl", dohUrl); put("dotHost", dotHost); put("muxEnabled", muxEnabled)
    }

    companion object {
        fun fromJson(s: String): VpnAccount {
            val o = JSONObject(s)
            val arr = o.optJSONArray("resolvers") ?: JSONArray()
            val resolvers = (0 until arr.length()).map { arr.getString(it) }
            return VpnAccount(
                serverAddress = o.optString("serverAddress", "127.0.0.1"),
                serverPort = o.optInt("serverPort", 80),
                name = o.optString("name", "My account"),
                domain = o.optString("domain"),
                pubkey = o.optString("pubkey"),
                resolvers = resolvers.ifEmpty { listOf("8.8.8.8:53", "1.1.1.1:53", "9.9.9.9:53") },
                protocol = o.optString("protocol", "vless").lowercase(),
                id = o.optString("id"),
                path = o.optString("path", "/vless"),
                host = o.optString("host"),
                dnsMode = o.optString("dnsMode", "udp"),
                dohUrl = o.optString("dohUrl"),
                dotHost = o.optString("dotHost"),
                muxEnabled = o.optBoolean("muxEnabled", false)
            )
        }
    }
}
