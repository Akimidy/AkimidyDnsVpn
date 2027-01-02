package com.akimidy.dnsvpn.vpn

import android.content.Context
import com.akimidy.dnsvpn.account.VpnAccount
import com.akimidy.dnsvpn.xray.XrayConfigBuilder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the chain healthy:  tun -> tun2socks -> Xray(SOCKS) -> dnstt-client -> DNS resolver -> server.
 *  - a tiny request goes through the whole chain every 15 s (this also keeps the tunnel active)
 *  - after 3 failed checks the tunnel restarts on the NEXT resolver
 *  - if an engine process dies, or the phone's network changes, everything restarts at once
 *  - 5 restarts within 2 minutes -> wait 30 s so a bad setup does not hammer the phone
 */
class TunnelSupervisor(
    private val context: Context,
    private val account: VpnAccount,
    private val tunFd: Int,
    private val tunMtu: Int,
    private val onState: (String, String) -> Unit
) {
    companion object {
        const val DNSTT_PORT = 7000
        const val SOCKS_PORT = XrayConfigBuilder.SOCKS_PORT
        private const val FIRST_CHECK_DELAY_MS = 3_000L
        private const val HEALTH_INTERVAL_MS = 15_000L
        private const val HEALTH_TIMEOUT_MS = 20_000
        private const val FAIL_LIMIT = 3
        private const val HEALTH_HOST = "www.gstatic.com"
        private const val HEALTH_PATH = "/generate_204"
    }

    private val engines = EngineController(context) { VpnStatus.log(it) }
    private val tun = TunBridge(context)
    private val running = AtomicBoolean(false)
    private val networkChanged = AtomicBoolean(false)
    private val prefs = context.getSharedPreferences("vpn_runtime", Context.MODE_PRIVATE)
    private val restartTimes = ArrayDeque<Long>()
    private var worker: Thread? = null
    private var resolverIdx = 0
    private lateinit var pubkeyFile: File
    private lateinit var xrayFile: File

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = Thread({ runLoop() }, "tunnel-supervisor").also { it.start() }
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        try {
            worker?.join(20_000)
        } catch (ignored: InterruptedException) {
        }
        cleanup()
    }

    fun onNetworkChanged() {
        networkChanged.set(true)
    }

    private fun runLoop() {
        try {
            val dir = File(context.filesDir, "runtime").apply { mkdirs() }
            pubkeyFile = File(dir, "dnstt.pub").apply { writeText(account.pubkey.trim() + "\n") }
            xrayFile = File(dir, "xray.json").apply { writeText(XrayConfigBuilder.build(account, DNSTT_PORT)) }
            resolverIdx = prefs.getInt("last_good_idx", 0) % resolverCount()
            if (account.protocol in setOf("vless", "vmess")) {
                recordEvent(if (account.muxEnabled) "Xray mux: ON (concurrency=8)" else "Xray mux: OFF - disabled to avoid UDP/443 (QUIC) drops.")
            }

            bringUp("first start")
            tun.start(tunFd, SOCKS_PORT, tunMtu)

            var fails = 0
            var firstCheck = true
            while (running.get()) {
                Thread.sleep(if (firstCheck) FIRST_CHECK_DELAY_MS else HEALTH_INTERVAL_MS)
                firstCheck = false
                if (!running.get()) break

                if (networkChanged.getAndSet(false)) {
                    recordEvent("Network changed; restarting tunnel")
                    bringUp("network changed"); fails = 0; firstCheck = true
                    continue
                }
                if (!engines.dnsttAlive() || !engines.xrayAlive()) {
                    recordEvent("Tunnel engine stopped; restarting")
                    bringUp("engine stopped"); fails = 0; firstCheck = true
                    continue
                }
                val problem = SocksHealth.check(SOCKS_PORT, HEALTH_HOST, HEALTH_PATH, HEALTH_TIMEOUT_MS)
                if (problem == null) {
                    if (fails > 0) recordEvent("Connection recovered via ${currentResolver()}")
                    else if (VpnStatus.state != "Connected") recordEvent("Connected via ${currentResolver()}")
                    fails = 0
                    prefs.edit().putInt("last_good_idx", resolverIdx).apply()
                    publish("Connected")
                } else {
                    fails++
                    VpnStatus.log("Health check failed ($fails/$FAIL_LIMIT): $problem")
                    if (fails == 1) recordEvent("Connection check failed: $problem")
                    publish(if (fails >= FAIL_LIMIT) "Reconnecting" else "Checking connection")
                    if (fails >= FAIL_LIMIT) {
                        recordEvent("Health check failed $FAIL_LIMIT times; switching DNS resolver")
                        resolverIdx = (resolverIdx + 1) % resolverCount()
                        bringUp("tunnel stalled, trying the next resolver")
                        fails = 0; firstCheck = true
                    }
                }
            }
        } catch (ignored: InterruptedException) {
            // stop() asked us to finish
        } catch (e: Throwable) {
            recordEvent("Tunnel stopped by error: ${e.message ?: e.javaClass.simpleName}")
            publish("Error: ${e.message}")
        } finally {
            cleanup()
        }
    }

    private fun bringUp(reason: String) {
        val now = System.currentTimeMillis()
        restartTimes.addLast(now)
        while (restartTimes.size > 5) restartTimes.removeFirst()
        if (restartTimes.size == 5 && now - restartTimes.first() < 120_000) {
            VpnStatus.log("Restarting too fast, waiting 30 s")
            publish("Waiting 30 s")
            Thread.sleep(30_000)
        }
        publish("Connecting")
        VpnStatus.log("Starting tunnel via ${currentResolver()} ($reason)")
        recordEvent("Connecting via ${currentResolver()} ($reason)")
        VpnStatus.log(
            "Expected server-side DNSTT forwarding target: ${account.serverAddress}:${account.serverPort}"
        )
        engines.stopAll()
        val dnsttArgs = engines.dnsttArgs(account, currentResolver(), pubkeyFile, DNSTT_PORT)
        VpnStatus.log("dnstt-client " + dnsttArgs.drop(1).joinToString(" "))
        engines.startDnstt(dnsttArgs)
        if (!engines.waitPort(DNSTT_PORT, 8_000)) VpnStatus.log("Tunnel port did not open in time")
        engines.startXray(xrayFile)
        if (!engines.waitPort(SOCKS_PORT, 8_000)) VpnStatus.log("Proxy port did not open in time")
    }

    private fun resolverCount() = maxOf(1, account.resolvers.size)

    private fun currentResolver(): String = when (account.dnsMode) {
        "doh" -> account.dohUrl
        "dot" -> account.dotHost
        else -> account.resolvers.getOrElse(resolverIdx % resolverCount()) { "8.8.8.8:53" }
    }

    private fun publish(state: String) {
        VpnStatus.set(state, currentResolver())
        onState(state, currentResolver())
    }

    private fun recordEvent(message: String) {
        VpnStatus.log(message)
        ConnectionHistory.record(context, message)
    }

    @Synchronized
    private fun cleanup() {
        engines.stopAll()
        tun.stop()
    }
}
