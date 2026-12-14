package com.hosein.gasvpn

import java.io.*
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Local HTTP/HTTPS proxy. Every request is forwarded through the Apps Script relay. */
class ProxyServer(private val cfg: Cfg, private val ca: CertManager) {
    private val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    private val pool = Executors.newCachedThreadPool()
    val port: Int get() = server.localPort

    fun start() {
        pool.execute {
            while (!server.isClosed) {
                try { val c = server.accept(); pool.execute { handle(c) } } catch (_: Exception) {}
            }
        }
    }

    fun stop() { try { server.close() } catch (_: Exception) {}; pool.shutdownNow() }

    private fun handle(c: Socket) {
        try {
            c.soTimeout = 120000
            val i = BufferedInputStream(c.getInputStream())
            i.mark(1)
            val b0 = i.read()
            i.reset()
            if (b0 == 5) { socks(c, i); return }
            val first = Http.readLine(i) ?: return
            val p = first.split(" ")
            if (p[0].equals("CONNECT", true)) {
                Http.readHeaders(i)
                val host = p[1].substringBeforeLast(':')
                val port = p[1].substringAfterLast(':').toIntOrNull() ?: 443
                c.getOutputStream().apply { write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray()); flush() }
                val ssl = ca.wrap(c, host)
                serve(BufferedInputStream(ssl.inputStream), ssl.outputStream,
                    "https://" + if (port == 443) host else "$host:$port", null)
            } else serve(i, c.getOutputStream(), null, first)
        } catch (_: Exception) {
        } finally { try { c.close() } catch (_: Exception) {} }
    }

    /** SOCKS5 entry used by the tun2socks engine. Only TCP 80/443 can be relayed (the relay is HTTP-only). */
    private fun socks(c: Socket, i: InputStream) {
        val o = c.getOutputStream()
        i.read()
        Http.readN(i, i.read())
        o.write(byteArrayOf(5, 0)); o.flush()
        val h = Http.readN(i, 4)
        fun fail(code: Int) { o.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)); o.flush() }
        if (h[1].toInt() != 1) { fail(7); return }          // UDP ASSOCIATE / BIND not supported
        val host = when (h[3].toInt()) {
            1 -> Http.readN(i, 4).joinToString(".") { (it.toInt() and 255).toString() }
            3 -> String(Http.readN(i, i.read()))
            else -> { fail(8); return }
        }
        val pb = Http.readN(i, 2)
        val port = ((pb[0].toInt() and 255) shl 8) or (pb[1].toInt() and 255)
        if (port != 443 && port != 80) { fail(5); return }
        o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
        if (port == 443) {
            val ssl = ca.wrap(c, host)
            serve(BufferedInputStream(ssl.inputStream), ssl.outputStream, "https://$host", null)
        } else serve(i, o, "http://$host", null)
    }

    private val dropReq = setOf("connection", "proxy-connection", "keep-alive", "content-length",
        "accept-encoding", "upgrade", "te", "proxy-authorization")
    private val dropResp = setOf("transfer-encoding", "content-length", "content-encoding", "connection", "keep-alive")

    private fun serve(i: InputStream, o: OutputStream, base: String?, firstLine: String?) {
        var line = firstLine
        while (true) {
            val rl = line ?: Http.readLine(i) ?: return
            line = null
            if (rl.isEmpty()) continue
            val p = rl.split(" ")
            if (p.size < 2) return
            val method = p[0]; val target = p[1]
            val hs = Http.readHeaders(i)
            val body = Http.readBody(i, hs, false)
            if (Http.hdr(hs, "upgrade") != null) { err(o, 501, "WebSocket/upgrade not supported by relay"); return }
            val url = if (target.startsWith("http", true)) target else (base ?: return) + target
            val fh = hs.filter { it.first.lowercase() !in dropReq }
            val r = try { Relay.call(cfg, method, url, fh, body) } catch (e: Exception) {
                err(o, 502, e.message ?: "relay error"); return
            }
            val sb = StringBuilder("HTTP/1.1 ${r.status} OK\r\n")
            for ((k, v) in r.headers) if (k.lowercase() !in dropResp) sb.append("$k: $v\r\n")
            sb.append("Content-Length: ${r.body.size}\r\n\r\n")
            o.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            if (method != "HEAD") o.write(r.body)
            o.flush()
            if (Http.hdr(hs, "connection").equals("close", true)) return
        }
    }

    private fun err(o: OutputStream, code: Int, msg: String) {
        val b = msg.toByteArray()
        o.write("HTTP/1.1 $code Error\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
        o.write(b); o.flush()
    }
}
