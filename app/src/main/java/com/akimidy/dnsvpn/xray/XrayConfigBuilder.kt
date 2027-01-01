package com.akimidy.dnsvpn.xray

import com.akimidy.dnsvpn.account.VpnAccount
import org.json.JSONArray
import org.json.JSONObject

/**
 * Produces the Xray client config. The outbound server is the LOCAL DNSTT listener,
 * not the remote server: DNSTT carries the WebSocket bytes through the DNS tunnel to the
 * server's multiplexer, which routes /vless, /vmess and /trojan to V2Ray.
 */
object XrayConfigBuilder {
    const val SOCKS_PORT = 10808

    fun build(account: VpnAccount, dnsttLocalPort: Int = 7000): String {
        require(dnsttLocalPort in 1025..65535)

        val settings = JSONObject()
            .put("address", "127.0.0.1")
            .put("port", dnsttLocalPort)
        when (account.protocol) {
            "vless" -> {
                settings.put("id", account.id)
                    .put("encryption", "none")
                    .put("level", 0)
            }
            "vmess" -> {
                settings.put("id", account.id)
                    .put("security", "auto")
                    .put("level", 0)
            }
            "trojan" -> settings.put("password", account.id).put("level", 0)
            else -> error("Unsupported protocol: ${account.protocol}")
        }
        if (account.muxEnabled && account.protocol in setOf("vless", "vmess")) {
            settings.put("multiplex", JSONObject().put("maxInnerConns", 8))
        }

        val ws = JSONObject().put("path", account.path)
            .put("host", account.host.ifBlank { account.domain })
        val stream = JSONObject().put("network", "ws").put("security", "none").put("wsSettings", ws)

        val proxy = JSONObject()
            .put("tag", "proxy")
            .put("protocol", account.protocol)
            .put("settings", settings)
            .put("streamSettings", stream)

        val socksIn = JSONObject()
            .put("tag", "socks-in").put("listen", "127.0.0.1").put("port", SOCKS_PORT).put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
            .put("sniffing", JSONObject().put("enabled", true)
                .put("destOverride", JSONArray().put("http").put("tls")))

        // Level 0 is what these users and the socks inbound actually use, so the timeouts must live here.
        // Xray's defaults (handshake 4 s, half-close 1-5 s) are too strict for a slow DNS tunnel.
        val policy = JSONObject().put("levels", JSONObject().put("0", JSONObject()
            .put("handshake", 12).put("connIdle", 600).put("uplinkOnly", 5).put("downlinkOnly", 30)))

        val config = JSONObject()
            .put("log", JSONObject().put("loglevel", "debug"))
            .put("inbounds", JSONArray().put(socksIn))
            .put("outbounds", JSONArray().put(proxy)
                .put(JSONObject().put("protocol", "freedom").put("tag", "direct")))
            .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", JSONArray().put(
                JSONObject().put("type", "field").put("inboundTag", JSONArray().put("socks-in"))
                    .put("outboundTag", "proxy"))))
            .put("dns", JSONObject().put("servers", JSONArray().put("1.1.1.1")).put("queryStrategy", "UseIPv4"))
            .put("policy", policy)
        return config.toString(2)
    }
}
