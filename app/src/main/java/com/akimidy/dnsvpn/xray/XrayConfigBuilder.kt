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
    private val dnsUpstreams = listOf("1.1.1.1")

    private fun dnsHosts() = JSONObject().apply {
        put("dns.alidns.com", JSONArray()
            .put("223.5.5.5").put("223.6.6.6")
            .put("2400:3200::1").put("2400:3200:baba::1"))
        put("dns.cloudflare.com", JSONArray()
            .put("104.16.132.229").put("104.16.133.229")
            .put("2606:4700::6810:84e5").put("2606:4700::6810:85e5"))
        put("one.one.one.one", JSONArray()
            .put("1.1.1.1").put("1.0.0.1")
            .put("2606:4700:4700::1111").put("2606:4700:4700::1001"))
        put("dns.quad9.net", JSONArray()
            .put("9.9.9.9").put("149.112.112.112")
            .put("2620:fe::fe").put("2620:fe::9"))
        put("dot.pub", JSONArray().put("1.12.12.12").put("120.53.53.53"))
        put("cloudflare-dns.com", JSONArray()
            .put("104.16.248.249").put("104.16.249.249")
            .put("2606:4700::6810:f8f9").put("2606:4700::6810:f9f9"))
        put("common.dot.dns.yandex.net", JSONArray()
            .put("77.88.8.8").put("77.88.8.1")
            .put("2a02:6b8::feed:0ff").put("2a02:6b8:0:1::feed:0ff"))
        put("domain:googleapis.cn", "googleapis.com")
        put("dns.google", JSONArray()
            .put("8.8.8.8").put("8.8.4.4")
            .put("2001:4860:4860::8888").put("2001:4860:4860::8844"))
    }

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
        val ws = JSONObject().put("path", account.path)
            .put("host", account.host.ifBlank { account.domain })
        val stream = JSONObject().put("network", "ws").put("security", "none").put("wsSettings", ws)

        val proxy = JSONObject()
            .put("tag", "proxy")
            .put("protocol", account.protocol)
            .put("settings", settings)
            .put("streamSettings", stream)

        // Mux: ON = faster, OFF = stable for DNS tunnel (default OFF)
        if (account.muxEnabled && (account.protocol == "vless" || account.protocol == "vmess")) {
            proxy.put("mux", JSONObject().put("enabled", true).put("concurrency", 8))
        }

        val socksIn = JSONObject()
            .put("tag", "socks-in").put("listen", "127.0.0.1").put("port", SOCKS_PORT).put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
            .put("sniffing", JSONObject().put("enabled", true)
                .put("destOverride", JSONArray().put("http").put("tls")))

        // Level 0 is what these users and the socks inbound actually use, so the timeouts must live here.
        // Xray's defaults (handshake 4 s, half-close 1-5 s) are too strict for a slow DNS tunnel.
        val policy = JSONObject().put("levels", JSONObject().put("0", JSONObject()
            .put("handshake", 12).put("connIdle", 600).put("uplinkOnly", 5).put("downlinkOnly", 30)))

        val dns = JSONObject()
            .put("hosts", dnsHosts())
            .put("servers", JSONArray(dnsUpstreams))
            // The TUN bridge is IPv4-focused; keep DNS answers aligned with supported routing.
            .put("queryStrategy", "UseIPv4")
        val dnsRoutingRule = JSONObject()
            .put("type", "field")
            .put("ip", JSONArray(dnsUpstreams))
            .put("port", "53")
            .put("network", "udp")
            .put("outboundTag", "proxy")

        val config = JSONObject()
            .put("log", JSONObject().put("loglevel", "debug"))
            .put("inbounds", JSONArray().put(socksIn))
            .put("outbounds", JSONArray().put(proxy)
                .put(JSONObject().put("protocol", "freedom").put("tag", "direct")))
            .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", JSONArray()
                .put(dnsRoutingRule)
                .put(JSONObject().put("type", "field").put("inboundTag", JSONArray().put("socks-in"))
                    .put("outboundTag", "proxy"))))
            .put("dns", dns)
            .put("policy", policy)
        return config.toString(2)
    }
}
