package com.hosein.gasvpn

import java.io.*

object Http {
    fun readLine(i: InputStream): String? {
        val sb = ByteArrayOutputStream()
        while (true) {
            val c = i.read()
            if (c == -1) return if (sb.size() == 0) null else sb.toString("ISO-8859-1")
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.write(c)
        }
        return sb.toString("ISO-8859-1")
    }

    fun readHeaders(i: InputStream): MutableList<Pair<String, String>> {
        val l = mutableListOf<Pair<String, String>>()
        while (true) {
            val line = readLine(i) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) l.add(line.substring(0, idx).trim() to line.substring(idx + 1).trim())
        }
        return l
    }

    fun hdr(h: List<Pair<String, String>>, n: String): String? =
        h.firstOrNull { it.first.equals(n, true) }?.second

    fun readN(i: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var o = 0
        while (o < n) {
            val r = i.read(b, o, n - o)
            if (r < 0) throw EOFException()
            o += r
        }
        return b
    }

    fun readBody(i: InputStream, h: List<Pair<String, String>>, untilEof: Boolean): ByteArray {
        val te = hdr(h, "transfer-encoding")
        if (te != null && te.contains("chunked", true)) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sz = (readLine(i) ?: break).substringBefore(';').trim().toIntOrNull(16) ?: break
                if (sz == 0) {
                    while (true) { val l = readLine(i); if (l.isNullOrEmpty()) break }
                    break
                }
                out.write(readN(i, sz))
                readLine(i)
            }
            return out.toByteArray()
        }
        val cl = hdr(h, "content-length")?.toIntOrNull()
        if (cl != null) return readN(i, cl)
        return if (untilEof) i.readBytes() else ByteArray(0)
    }
}
