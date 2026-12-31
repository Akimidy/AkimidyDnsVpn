package com.akimidy.dnsvpn.vpn

import android.content.Context
import hev.htproxy.TProxyService
import java.io.File

/**
 * tun2socks: reads IP packets from the VPN interface and forwards them to Xray's SOCKS port.
 * It runs INSIDE the app process as a native library (hev-socks5-tunnel), because a child
 * process cannot inherit the VPN file descriptor from Java.
 */
class TunBridge(private val context: Context) {
    private var started = false

    fun start(tunFd: Int, socksPort: Int, mtu: Int) {
        val cfg = File(context.filesDir, "runtime/hev.yml")
        cfg.parentFile?.mkdirs()
        cfg.writeText(
            "tunnel:\n  mtu: $mtu\n" +
                "socks5:\n  port: $socksPort\n  address: 127.0.0.1\n  udp: 'udp'\n"
        )
        try {
            val result = TProxyService.TProxyStartService(cfg.absolutePath, tunFd)
            VpnStatus.log("tun2socks started: $result")
            started = true
        } catch (t: Throwable) {
            throw EngineMissingException(
                "tun2socks library (libhev-socks5-tunnel.so) is missing or does not match the app: ${t.message}"
            )
        }
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            TProxyService.TProxyStopService()
        } catch (ignored: Throwable) {
        }
    }
}
