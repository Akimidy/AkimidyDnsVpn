package com.akimidy.dnsvpn.vpn

import android.content.Context
import com.akimidy.dnsvpn.account.VpnAccount
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class EngineMissingException(message: String) : IllegalStateException(message)

/**
 * Starts and stops the two engines that run as separate processes:
 *   libdnstt.so : the dnstt-client DNS tunnel (an executable renamed to lib*.so)
 *   libxray.so  : Xray-core
 * Android only lets an app execute files that are installed with it, which is why they live in
 * jniLibs for the device ABI and are launched from applicationInfo.nativeLibraryDir
 * (build.gradle.kts sets useLegacyPackaging = true so they are extracted there).
 */
class EngineController(private val context: Context, private val logSink: (String) -> Unit) {
    private var dnstt: Process? = null
    private var xray: Process? = null

    private fun nativeBinary(name: String): File {
        val f = File(context.applicationInfo.nativeLibraryDir, name)
        if (!f.exists()) {
            throw EngineMissingException("$name is not inside the app. Check that the APK includes native libraries for this device ABI.")
        }
        return f
    }

    fun dnsttArgs(account: VpnAccount, resolver: String, pubkeyFile: File, localPort: Int): List<String> {
        val transport = when (account.dnsMode) {
            "doh" -> listOf("-doh", account.dohUrl)
            "dot" -> listOf("-dot", account.dotHost)
            else -> listOf("-udp", if (resolver.contains(":")) resolver else "$resolver:53")
        }
        return listOf(nativeBinary("libdnstt.so").absolutePath) + transport +
            listOf("-pubkey-file", pubkeyFile.absolutePath, account.domain, "127.0.0.1:$localPort")
    }

    @Synchronized
    fun startDnstt(args: List<String>) {
        stopProcess(dnstt)
        dnstt = launch("dnstt", args)
    }

    @Synchronized
    fun startXray(configFile: File) {
        stopProcess(xray)
        xray = launch("xray", listOf(nativeBinary("libxray.so").absolutePath, "run", "-config", configFile.absolutePath))
    }

    fun dnsttAlive(): Boolean = dnstt?.isAlive == true
    fun xrayAlive(): Boolean = xray?.isAlive == true

    @Synchronized
    fun stopAll() {
        stopProcess(xray); xray = null
        stopProcess(dnstt); dnstt = null
    }

    fun waitPort(port: Int, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 500) }
                return true
            } catch (ignored: Exception) {
                Thread.sleep(250)
            }
        }
        return false
    }

    private fun launch(tag: String, command: List<String>): Process {
        val builder = ProcessBuilder(command).redirectErrorStream(true).directory(context.filesDir)
        builder.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
        val process = builder.start()
        Thread({
            try {
                process.inputStream.bufferedReader().forEachLine { logSink("[$tag] $it") }
            } catch (ignored: Exception) {
            }
        }, "log-$tag").apply { isDaemon = true; start() }
        return process
    }

    private fun stopProcess(p: Process?) {
        if (p == null) return
        p.destroy()
        try {
            if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
        } catch (ignored: InterruptedException) {
            p.destroyForcibly()
        }
    }
}
