package com.hosein.gasvpn

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Parser for Xray-compatible share links and Xray JSON outbound profiles.
 * Unsupported protocols are returned with their real protocol name and are rejected by XrayProfile.supports.
 */
object XrayLinkParser {
    data class Parsed(val name: String, val outbound: JSONObject)

    fun parse(raw: String): List<Parsed> {
        val input = raw.trim()
        require(input.isNotEmpty()) { "لینک یا JSON خالی است" }
        if (input.startsWith("{") || input.startsWith("[")) return parseJson(input)
        val links = input.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }.toList()
        require(links.isNotEmpty()) { "هیچ لینک قابل‌خواندنی پیدا نشد" }
        return links.mapIndexed { i, line -> parseUri(line, i + 1) }
    }

    private fun parseJson(raw: String): List<Parsed> {
        val root = if (raw.trimStart().startsWith("[")) {
            JSONObject().put("outbounds", JSONArray(raw))
        } else JSONObject(raw)

        val outbounds = root.optJSONArray("outbounds") ?: run {
            // Some files contain one outbound object instead of a full Xray config.
            if (root.has("protocol")) JSONArray().put(root)
            else error("JSON باید پیکربندی Xray با outbounds یا یک outbound معتبر باشد")
        }
        val accepted = mutableListOf<Parsed>()
        val rejected = mutableListOf<String>()
        for (i in 0 until outbounds.length()) {
            val source = outbounds.optJSONObject(i) ?: continue
            val protocol = source.optString("protocol").lowercase()
            if (!XrayProfile.supports(protocol)) {
                if (protocol.isNotBlank() && protocol !in setOf("freedom", "blackhole", "dns", "loopback")) rejected += protocol
                continue
            }
            val settings = source.optJSONObject("settings") ?: JSONObject()
            val hostPort = extractEndpoint(protocol, settings)
            if (hostPort.first.isBlank() || hostPort.second !in 1..65535) {
                rejected += "$protocol (بدون آدرس/پورت سرور)"
                continue
            }
            val normalized = JSONObject()
                .put("type", protocol)
                .put("xray_raw", true)
                .put("raw", JSONObject(source.toString()))
                .put("server", hostPort.first)
                .put("server_port", hostPort.second)
            accepted += Parsed(source.optString("tag").ifBlank { "$protocol-${i + 1}" }, normalized)
        }
        require(accepted.isNotEmpty()) {
            if (rejected.isNotEmpty()) "پروتکل‌های این فایل با Xray این نسخه سازگار نیستند: ${rejected.distinct().joinToString()}"
            else "هیچ outbound قابل‌استفاده‌ای در فایل Xray پیدا نشد"
        }
        return accepted
    }

    private fun extractEndpoint(protocol: String, settings: JSONObject): Pair<String, Int> {
        val node = when (protocol) {
            "vless", "vmess" -> settings.optJSONArray("vnext")?.optJSONObject(0)
            "trojan", "shadowsocks", "socks", "http" -> settings.optJSONArray("servers")?.optJSONObject(0)
            "wireguard" -> {
                val endpoint = settings.optJSONArray("peers")?.optJSONObject(0)?.optString("endpoint").orEmpty()
                val host = endpoint.substringBeforeLast(':', endpoint).removePrefix("[").removeSuffix("]")
                val port = endpoint.substringAfterLast(':', "0").toIntOrNull() ?: 0
                return host to port
            }
            else -> null
        } ?: JSONObject()
        return node.optString("address") to node.optInt("port", 0)
    }

    private fun parseUri(line: String, index: Int): Parsed {
        val scheme = line.substringBefore("://", "").lowercase()
        return when (scheme) {
            "vless", "trojan", "hysteria2", "hy2", "tuic", "socks", "socks5", "http" -> parseUriBased(line, scheme, index)
            "vmess" -> parseVmess(line, index)
            "ss" -> parseShadowsocks(line, index)
            else -> error("پروتکل پشتیبانی‌نشده: $scheme")
        }
    }

    private fun parseUriBased(line: String, scheme: String, index: Int): Parsed {
        val u = URI(line)
        val host = u.host?.removePrefix("[")?.removeSuffix("]") ?: error("آدرس سرور نامعتبر است")
        val defaultPort = when (scheme) {
            "hysteria2", "hy2", "tuic", "trojan", "http" -> 443
            else -> 0
        }
        val port = u.port.takeIf { it > 0 } ?: defaultPort.takeIf { it > 0 } ?: error("پورت مشخص نشده")
        val q = query(u.rawQuery)
        val type = when (scheme) {
            "hy2" -> "hysteria2"
            "socks5" -> "socks"
            else -> scheme
        }
        val out = JSONObject().put("type", type).put("tag", "proxy-$index")
            .put("server", host).put("server_port", port)

        when (type) {
            "vless" -> {
                out.put("uuid", decode(u.rawUserInfo?.substringBefore(':') ?: error("UUID موجود نیست")))
                q["flow"]?.takeIf { it.isNotBlank() }?.let { out.put("flow", it) }
            }
            "trojan", "hysteria2" -> out.put("password", decode(u.rawUserInfo ?: error("رمز موجود نیست")))
            "tuic" -> {
                val creds = (u.rawUserInfo ?: error("شناسه و رمز موجود نیست")).split(':', limit = 2)
                require(creds.size == 2) { "فرمت TUIC نامعتبر است" }
                out.put("uuid", decode(creds[0])).put("password", decode(creds[1]))
            }
            "socks", "http" -> {
                val userInfo = u.rawUserInfo.orEmpty()
                if (userInfo.isNotBlank()) {
                    val pair = userInfo.split(':', limit = 2)
                    out.put("username", decode(pair[0]))
                    if (pair.size > 1) out.put("password", decode(pair[1]))
                }
            }
        }

        val tlsOn = q["security"] == "tls" || q["security"] == "reality" ||
            type in listOf("trojan", "hysteria2", "tuic") || q["sni"] != null
        if (tlsOn) {
            val tls = JSONObject().put("enabled", true)
            (q["sni"] ?: q["peer"] ?: q["host"])?.let { tls.put("server_name", it) }
            q["alpn"]?.let { tls.put("alpn", JSONArray(it.split(','))) }
            if (q["allowInsecure"] == "1" || q["insecure"] == "1") tls.put("insecure", true)
            val fp = q["fp"] ?: if (q["pbk"] != null || q["security"] == "reality") "chrome" else null
            if (fp != null) tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", fp))
            if (q["pbk"] != null || q["sid"] != null) {
                val reality = JSONObject().put("enabled", true)
                q["pbk"]?.let { reality.put("public_key", it) }
                q["sid"]?.let { reality.put("short_id", it) }
                q["spx"]?.let { reality.put("spider_x", it) }
                tls.put("reality", reality)
            }
            out.put("tls", tls)
        }

        when (val network = q["type"] ?: q["network"]) {
            "ws" -> {
                val transport = JSONObject().put("type", "ws").put("path", q["path"] ?: "/")
                q["host"]?.let { transport.put("headers", JSONObject().put("Host", it)) }
                out.put("transport", transport)
            }
            "grpc" -> out.put("transport", JSONObject().put("type", "grpc")
                .put("service_name", q["serviceName"] ?: q["service_name"] ?: ""))
            "httpupgrade" -> out.put("transport", JSONObject().put("type", "httpupgrade")
                .put("path", q["path"] ?: "/").put("host", q["host"] ?: ""))
            "xhttp" -> out.put("transport", JSONObject().put("type", "xhttp")
                .put("path", q["path"] ?: "/").put("host", q["host"] ?: "")
                .put("mode", q["mode"] ?: "auto"))
            "http", "h2" -> out.put("transport", JSONObject().put("type", "http")
                .put("path", q["path"] ?: "/").put("host", JSONArray((q["host"] ?: "").split(',').filter { it.isNotBlank() })))
        }
        return Parsed(decode(u.rawFragment ?: "$type-$index"), out)
    }

    private fun parseVmess(line: String, index: Int): Parsed {
        val body = line.substringAfter("://").substringBefore('#').trim()
        val decoded = decodeBase64(body)
        val j = JSONObject(decoded)
        val out = JSONObject().put("type", "vmess").put("tag", "proxy-$index")
            .put("server", j.getString("add")).put("server_port", j.optInt("port", 443))
            .put("uuid", j.getString("id")).put("alter_id", j.optInt("aid", 0))
            .put("security", j.optString("scy", "auto"))
        if (j.optString("tls") == "tls") {
            out.put("tls", JSONObject().put("enabled", true)
                .put("server_name", j.optString("sni", j.optString("host"))))
        }
        when (j.optString("net")) {
            "ws" -> out.put("transport", JSONObject().put("type", "ws")
                .put("path", j.optString("path", "/")).apply {
                    j.optString("host").takeIf { it.isNotBlank() }?.let { put("headers", JSONObject().put("Host", it)) }
                })
            "grpc" -> out.put("transport", JSONObject().put("type", "grpc").put("service_name", j.optString("path")))
            "httpupgrade" -> out.put("transport", JSONObject().put("type", "httpupgrade").put("path", j.optString("path", "/")))
            "xhttp" -> out.put("transport", JSONObject().put("type", "xhttp").put("path", j.optString("path", "/")).put("mode", j.optString("mode", "auto")))
        }
        return Parsed(j.optString("ps", "vmess-$index"), out)
    }

    private fun parseShadowsocks(line: String, index: Int): Parsed {
        val u = URI(line)
        val raw = decode(u.rawUserInfo ?: line.substringAfter("://").substringBefore('@'))
        val decoded = try { decodeBase64(raw) } catch (_: Exception) { raw }
        val pair = decoded.split(':', limit = 2)
        require(pair.size == 2) { "فرمت Shadowsocks باید method:password باشد" }
        val out = JSONObject().put("type", "shadowsocks").put("tag", "proxy-$index")
            .put("server", u.host ?: error("سرور SS نامعتبر است"))
            .put("server_port", u.port.takeIf { it > 0 } ?: error("پورت SS مشخص نشده"))
            .put("method", pair[0]).put("password", pair[1])
        return Parsed(decode(u.rawFragment ?: "shadowsocks-$index"), out)
    }

    private fun query(raw: String?): Map<String, String> = raw.orEmpty().split('&')
        .filter { it.contains('=') }.associate {
            decode(it.substringBefore('=')) to decode(it.substringAfter('='))
        }

    private fun decode(s: String): String = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    private fun decodeBase64(value: String): String {
        val padded = value + "=".repeat((4 - value.length % 4) % 4)
        val bytes = try { Base64.decode(padded, Base64.DEFAULT) }
        catch (_: Exception) { Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP) }
        return String(bytes, StandardCharsets.UTF_8)
    }
}
