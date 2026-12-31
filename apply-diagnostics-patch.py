import os, sys
base = "app/src/main/java/com/akimidy/dnsvpn/"
def rd(p): return open(p, encoding="utf-8").read()
def wr(p, t): open(p, "w", encoding="utf-8", newline="").write(t)
def swap(path, old, new):
    t = rd(path)
    if new in t: return   # already applied
    if t.count(old) != 1:
        sys.exit("ABORT: cannot find the expected text in %s (found %d times). Nothing was pushed." % (path, t.count(old)))
    wr(path, t.replace(old, new))

wr(base + "vpn/SocksHealth.kt", r'''package com.akimidy.dnsvpn.vpn

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** One tiny HTTP request through the local SOCKS5 proxy. Returns null when the chain works, else the reason. */
object SocksHealth {
    fun check(socksPort: Int, host: String, path: String, timeoutMs: Int): String? {
        val s = Socket()
        try {
            s.soTimeout = timeoutMs
            try {
                s.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
            } catch (e: Exception) {
                return "Xray is not accepting connections on the local proxy port (${e.message})"
            }
            val out = s.getOutputStream()
            val inp = s.getInputStream()

            out.write(byteArrayOf(5, 1, 0))
            out.flush()
            val greeting = try { readExactly(inp, 2) } catch (e: Exception) { return "Xray closed the proxy connection at once" }
            if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) return "unexpected answer from the local proxy"

            val hostBytes = host.toByteArray(Charsets.US_ASCII)
            val request = ByteArray(5 + hostBytes.size + 2)
            request[0] = 5; request[1] = 1; request[2] = 0; request[3] = 3
            request[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, request, 5, hostBytes.size)
            request[5 + hostBytes.size] = 0
            request[6 + hostBytes.size] = 80
            out.write(request)
            out.flush()

            val head = try {
                readExactly(inp, 4)
            } catch (e: SocketTimeoutException) {
                return "no answer from Xray within ${timeoutMs / 1000} s"
            } catch (e: Exception) {
                return "Xray closed the connection while opening the test request"
            }
            if (head[1].toInt() != 0) return "Xray refused the test request (SOCKS code ${head[1].toInt()})"
            val remaining = when (head[3].toInt()) {
                1 -> 6
                4 -> 18
                3 -> (readExactly(inp, 1)[0].toInt() and 0xff) + 2
                else -> 0
            }
            if (remaining > 0) readExactly(inp, remaining)

            out.write("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()

            val firstLine = StringBuilder()
            try {
                while (firstLine.length < 200) {
                    val b = inp.read()
                    if (b < 0 || b == '\n'.code) break
                    firstLine.append(b.toChar())
                }
            } catch (e: SocketTimeoutException) {
                return "connected, but the tunnel gave no answer within ${timeoutMs / 1000} s (DNS tunnel or server side stalled)"
            }
            if (firstLine.isEmpty()) return "the tunnel closed the connection without an answer (V2Ray path rejected or tunnel down)"
            val parts = firstLine.toString().trim().split(" ")
            val ok = parts.size >= 2 && parts[0].startsWith("HTTP/") && (parts[1].startsWith("2") || parts[1].startsWith("3"))
            return if (ok) null else "unexpected answer: ${firstLine.toString().trim()}"
        } catch (e: Exception) {
            return "error: ${e.message}"
        } finally {
            try { s.close() } catch (e: Exception) { }
        }
    }

    private fun readExactly(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = inp.read(buf, got, n - got)
            if (r < 0) throw java.io.IOException("closed")
            got += r
        }
        return buf
    }
}
''')

sup = base + "vpn/TunnelSupervisor.kt"
swap(sup, "if (SocksHealth.check(SOCKS_PORT, HEALTH_HOST, HEALTH_PATH, HEALTH_TIMEOUT_MS)) {",
          "val problem = SocksHealth.check(SOCKS_PORT, HEALTH_HOST, HEALTH_PATH, HEALTH_TIMEOUT_MS)\n                if (problem == null) {")
swap(sup, 'VpnStatus.log("Health check failed ($fails/$FAIL_LIMIT)")',
          'VpnStatus.log("Health check failed ($fails/$FAIL_LIMIT): $problem")')
swap(sup, "engines.startDnstt(engines.dnsttArgs(account, currentResolver(), pubkeyFile, DNSTT_PORT))",
          "val dnsttArgs = engines.dnsttArgs(account, currentResolver(), pubkeyFile, DNSTT_PORT)\n        VpnStatus.log(\"dnstt-client \" + dnsttArgs.drop(1).joinToString(\" \"))\n        engines.startDnstt(dnsttArgs)")
swap(base + "vpn/TunBridge.kt", "            TProxyService.TProxyStartService(cfg.absolutePath, tunFd)",
     "            val result = TProxyService.TProxyStartService(cfg.absolutePath, tunFd)\n            VpnStatus.log(\"tun2socks started: $result\")")
swap(base + "MainActivity.kt", 'text = "Enable Xray mux"; isChecked = true', 'text = "Enable Xray mux"; isChecked = false')
print("All edits applied.")
