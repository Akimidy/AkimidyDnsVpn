package com.akimidy.dnsvpn.vpn

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/** One tiny HTTP request through the local SOCKS5 proxy. True when the whole chain works. */
object SocksHealth {
    fun check(socksPort: Int, host: String, path: String, timeoutMs: Int): Boolean {
        return try {
            Socket().use { s ->
                s.soTimeout = timeoutMs
                s.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
                val out = s.getOutputStream()
                val inp = s.getInputStream()

                out.write(byteArrayOf(5, 1, 0))
                out.flush()
                val greeting = readExactly(inp, 2)
                if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) return false

                val hostBytes = host.toByteArray(Charsets.US_ASCII)
                val request = ByteArray(5 + hostBytes.size + 2)
                request[0] = 5; request[1] = 1; request[2] = 0; request[3] = 3
                request[4] = hostBytes.size.toByte()
                System.arraycopy(hostBytes, 0, request, 5, hostBytes.size)
                request[5 + hostBytes.size] = 0
                request[6 + hostBytes.size] = 80
                out.write(request)
                out.flush()

                val head = readExactly(inp, 4)
                if (head[1].toInt() != 0) return false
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
                while (firstLine.length < 200) {
                    val b = inp.read()
                    if (b < 0 || b == '\n'.code) break
                    firstLine.append(b.toChar())
                }
                val parts = firstLine.toString().trim().split(" ")
                parts.size >= 2 && parts[0].startsWith("HTTP/") && (parts[1].startsWith("2") || parts[1].startsWith("3"))
            }
        } catch (ignored: Exception) {
            false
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
