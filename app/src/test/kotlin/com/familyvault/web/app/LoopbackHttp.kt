package com.familyvault.web.app

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * A few lines of plain HTTP over a socket to 127.0.0.1, for tests only. The app itself has no
 * HTTP client (rule 1), and the tests avoid one too.
 */
object LoopbackHttp {
    val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    data class Response(val status: Int, val headers: List<Pair<String, String>>, val body: String) {
        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    }

    fun get(port: Int, path: String, cookie: String? = null, host: String = "127.0.0.1:$port"): Response {
        Socket().use { s ->
            s.connect(InetSocketAddress(LOOPBACK, port), 5_000)
            // Diagnostics reads sample files of every type with real text recognition: allow it time.
            s.soTimeout = 180_000
            val req = buildString {
                append("GET ").append(path).append(" HTTP/1.0\r\n")
                append("Host: ").append(host).append("\r\n")
                if (cookie != null) append("Cookie: ").append(cookie).append("\r\n")
                append("Connection: close\r\n\r\n")
            }
            s.getOutputStream().apply { write(req.toByteArray()); flush() }
            val raw = String(s.getInputStream().readBytes(), Charsets.UTF_8)
            val split = raw.indexOf("\r\n\r\n")
            val head = if (split >= 0) raw.substring(0, split) else raw
            val body = if (split >= 0) raw.substring(split + 4) else ""
            val lines = head.split("\r\n")
            val status = lines.first().split(' ')[1].toInt()
            val headers = lines.drop(1).mapNotNull { l ->
                val i = l.indexOf(':')
                if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
            }
            return Response(status, headers, body)
        }
    }
}
