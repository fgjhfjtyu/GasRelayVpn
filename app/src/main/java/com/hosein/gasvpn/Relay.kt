package com.hosein.gasvpn

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class Cfg(val deployId: String, val authKey: String, val frontIp: String, val frontSni: String)
class Resp(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray)

/**
 * Speaks the Google Apps Script relay protocol over a domain-fronted connection.
 * Request : { k, u, m, h, b(base64), ct, r }  or batch { k, q: [ item, ... ] }
 * Response: { s, h, b(base64), gz? } | { e }  or batch { q: [ ... ] }
 * Requests that arrive close together are sent as ONE batch (the script runs them with fetchAll).
 */
object Relay {
    private const val MAX_BATCH = 8
    private const val BATCH_WINDOW_MS = 15L

    private class Pending(val item: JSONObject) { val done = CompletableFuture<Resp>() }

    private class Batcher(val cfg: Cfg) {
        @Volatile private var closed = false
        private val queue = LinkedBlockingQueue<Pending>()
        private val pool = Executors.newCachedThreadPool { r -> Thread(r, "relay-send").apply { isDaemon = true } }
        private val loop = Thread({ run() }, "relay-batcher").apply { isDaemon = true; start() }

        fun submit(item: JSONObject): CompletableFuture<Resp> { val p = Pending(item); queue.add(p); return p.done }

        fun close() { closed = true; loop.interrupt(); pool.shutdownNow() }

        private fun run() {
            try {
                while (!closed) {
                    val batch = arrayListOf(queue.take())
                    val deadline = System.nanoTime() + BATCH_WINDOW_MS * 1_000_000L
                    while (batch.size < MAX_BATCH) {
                        val left = deadline - System.nanoTime()
                        if (left <= 0) break
                        batch.add(queue.poll(left, TimeUnit.NANOSECONDS) ?: break)
                    }
                    pool.execute { send(batch) }
                }
            } catch (_: InterruptedException) {
            } catch (_: java.util.concurrent.RejectedExecutionException) {
            }
            queue.forEach { it.done.completeExceptionally(IOException("رله بسته شد")) }
        }

        private fun send(batch: List<Pending>) {
            try {
                val req = JSONObject().put("k", cfg.authKey)
                if (batch.size == 1) {
                    val item = batch[0].item
                    for (k in item.keys()) req.put(k, item.get(k))
                } else {
                    val arr = JSONArray()
                    batch.forEach { arr.put(it.item) }
                    req.put("q", arr)
                }
                val raw = post(cfg, "/macros/s/${cfg.deployId}/exec", req.toString().toByteArray())
                val j = extractJson(String(raw.body, Charsets.UTF_8))
                if (batch.size == 1) { complete(batch[0], j); return }
                if (j.has("e")) throw IOException(friendly(j.getString("e")))
                val arr = j.getJSONArray("q")
                for ((i, p) in batch.withIndex()) {
                    if (i < arr.length()) complete(p, arr.getJSONObject(i))
                    else p.done.completeExceptionally(IOException("پاسخ دسته‌ای رله ناقص است"))
                }
            } catch (e: Throwable) {
                val err = if (e is IOException) e else IOException(e.message ?: e.javaClass.simpleName)
                batch.forEach { it.done.completeExceptionally(err) }
            }
        }

        private fun complete(p: Pending, j: JSONObject) {
            try { p.done.complete(parse(j)) } catch (e: Exception) { p.done.completeExceptionally(e) }
        }
    }

    @Volatile private var batcher: Batcher? = null

    @Synchronized private fun batcherFor(cfg: Cfg): Batcher {
        val b = batcher
        if (b != null && b.cfg === cfg) return b
        b?.close()
        return Batcher(cfg).also { batcher = it }
    }

    /** Stops the background sender. Call when the VPN service shuts down. */
    @Synchronized fun reset() { batcher?.close(); batcher = null }

    /** Accepts a bare Deployment ID or a full https://script.google.com/macros/s/<ID>/exec URL. */
    fun normalizeId(s: String): String {
        val t = s.trim()
        return Regex("/macros/s/([^/?#]+)").find(t)?.groupValues?.get(1) ?: t
    }

    fun isDefaultKey(k: String) = k.isBlank() || k == "CHANGE_ME_TO_A_STRONG_SECRET"

    /** Headers the script drops anyway (SKIP_HEADERS). Stripping them here saves bytes and never leaks the real IP. */
    private val skipHeaders = setOf("host", "connection", "content-length", "transfer-encoding", "proxy-connection",
        "proxy-authorization", "priority", "te", "x-forwarded-for", "x-forwarded-host", "x-forwarded-proto",
        "x-forwarded-port", "x-real-ip", "forwarded", "via", "x-mhr-hop", "accept-encoding")
    /** Same pattern as the script's loop guard: a GAS URL as target would only burn quota. */
    private val gasUrl = Regex("^https?://script\\.google\\.com/macros/", RegexOption.IGNORE_CASE)

    private fun friendly(e: String): String = when {
        e.startsWith("batch fetchAll failed") -> "درخواست دسته‌ای ناموفق بود و برای امنیت دوباره ارسال نشد؛ دوباره تلاش کن"
        e == "bad item" -> "آیتم دسته‌ای نامعتبر است"
        e.equals("unauthorized", true) -> "AUTH_KEY برنامه با AUTH_KEY داخل اسکریپت یکی نیست"
        e.startsWith("loop detected") -> "مقصد یک آدرس Google Apps Script است و رله آن را رد می‌کند"
        e == "bad url" -> "آدرس درخواست نامعتبر است"
        else -> e
    }

    private fun parse(j: JSONObject): Resp {
        if (j.has("e")) throw IOException(friendly(j.getString("e")))
        var b = Base64.decode(j.optString("b", ""), Base64.DEFAULT)
        if (j.optInt("gz", 0) == 1) b = GZIPInputStream(ByteArrayInputStream(b)).readBytes()
        val hl = mutableListOf<Pair<String, String>>()
        j.optJSONObject("h")?.let { ho ->
            for (k in ho.keys()) {
                val v = ho.get(k)
                if (v is JSONArray) for (x in 0 until v.length()) hl.add(k to v.getString(x))
                else hl.add(k to v.toString())
            }
        }
        return Resp(j.getInt("s"), hl, b)
    }

    fun call(cfg: Cfg, method: String, url: String, headers: List<Pair<String, String>>, body: ByteArray): Resp {
        if (gasUrl.containsMatchIn(url)) throw IOException(friendly("loop detected: relay target cannot be a Google Apps Script URL"))
        val ct = Http.hdr(headers, "content-type")
        val h = JSONObject()
        for ((k, v) in headers) {
            val lk = k.lowercase()
            if (lk == "content-type" && ct != null) continue
            if (lk in skipHeaders) continue
            h.put(k, v)
        }
        val item = JSONObject().put("u", url).put("m", method.uppercase()).put("h", h).put("r", false)
        if (body.isNotEmpty()) {
            item.put("b", Base64.encodeToString(body, Base64.NO_WRAP))
            // Without "ct" UrlFetchApp would label a binary payload as form-urlencoded.
            item.put("ct", ct ?: "application/octet-stream")
        }
        try {
            return batcherFor(cfg).submit(item).get(100, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw (e.cause as? IOException) ?: IOException(e.cause?.message ?: "relay error")
        } catch (e: TimeoutException) {
            throw IOException("زمان پاسخ رله تمام شد")
        }
    }

    /** One real request through the script; returns a human-readable result or throws. */
    fun test(cfg: Cfg): String {
        val t0 = System.currentTimeMillis()
        val r = call(cfg, "GET", "http://connectivitycheck.gstatic.com/generate_204",
            listOf("User-Agent" to "Mozilla/5.0"), ByteArray(0))
        return "رله سالم است · کد ${r.status} · ${System.currentTimeMillis() - t0} میلی‌ثانیه"
    }

    private fun post(cfg: Cfg, path: String, payload: ByteArray): Resp {
        var host = "script.google.com"
        var p = path
        var method = "POST"
        var data: ByteArray? = payload
        for (n in 0 until 6) {
            val r = rawRequest(cfg, host, p, method, data)
            if (r.status in listOf(301, 302, 303, 307, 308)) {
                val loc = Http.hdr(r.headers, "location") ?: return r
                val u = URI(loc)
                host = u.host ?: host
                p = (u.rawPath ?: "/") + (u.rawQuery?.let { "?$it" } ?: "")
                method = "GET"; data = null
            } else return r
        }
        throw IOException("too many redirects")
    }

    private fun rawRequest(cfg: Cfg, host: String, path: String, method: String, data: ByteArray?): Resp {
        val plain = Socket()
        plain.connect(InetSocketAddress(cfg.frontIp, 443), 10000)
        plain.soTimeout = 60000
        // SNI = frontSni (e.g. www.google.com); the HTTP Host header carries the real target.
        val s = (SSLSocketFactory.getDefault() as SSLSocketFactory)
            .createSocket(plain, cfg.frontSni, 443, true) as SSLSocket
        s.use {
            val o = BufferedOutputStream(it.outputStream)
            val sb = StringBuilder("$method $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nAccept: */*\r\nConnection: close\r\n")
            if (data != null) sb.append("Content-Type: application/json\r\nContent-Length: ${data.size}\r\n")
            sb.append("\r\n")
            o.write(sb.toString().toByteArray())
            if (data != null) o.write(data)
            o.flush()
            val i = BufferedInputStream(it.inputStream)
            val st = Http.readLine(i) ?: throw IOException("empty response")
            val status = st.split(" ")[1].toInt()
            val hs = Http.readHeaders(i)
            return Resp(status, hs, Http.readBody(i, hs, true))
        }
    }

    /** The script answers via HtmlService, so the JSON is either bare or wrapped in goog.script.init("...") . */
    fun extractJson(t: String): JSONObject {
        val s = t.trim()
        if (s.startsWith("{")) try { return JSONObject(s) } catch (_: Exception) {}
        val m = Regex("goog\\.script\\.init\\(\"((?:[^\"\\\\]|\\\\.)*)\"").find(s)
            ?: throw IOException("پاسخ نامعتبر از اسکریپت؛ Deployment ID را بررسی کن و دسترسی را روی Anyone بگذار")
        val outer = JSONObject(unescapeJs(m.groupValues[1]))
        val inner = outer.getString("userHtml")
        return JSONObject(inner.substring(inner.indexOf('{'), inner.lastIndexOf('}') + 1))
    }

    private fun unescapeJs(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { sb.append(c); i++; continue }
            when (val n = s[i + 1]) {
                'x' -> { sb.append(s.substring(i + 2, i + 4).toInt(16).toChar()); i += 4 }
                'u' -> { sb.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 }
                'n' -> { sb.append('\n'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                else -> { sb.append(n); i += 2 }
            }
        }
        return sb.toString()
    }
}
