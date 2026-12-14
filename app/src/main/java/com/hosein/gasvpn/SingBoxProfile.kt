package com.hosein.gasvpn

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** Converts common share links into sing-box outbound objects. It never opens sockets. */
object SingBoxProfile {
    data class Parsed(val name: String, val outbound: JSONObject)

    fun parse(raw: String): List<Parsed> {
        val input = raw.trim()
        require(input.isNotEmpty()) { "لینک یا JSON خالی است" }
        if (input.startsWith("{")) return parseJson(input)
        if (input.startsWith("[")) return parseJson(input)
        val links = input.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        return links.mapIndexed { i, line -> parseUri(line, i + 1) }
    }

    private fun parseJson(raw: String): List<Parsed> {
        val root = if (raw.trimStart().startsWith("[")) JSONObject().put("outbounds", JSONArray(raw)) else JSONObject(raw)
        val outs = root.optJSONArray("outbounds") ?: error("JSON باید آرایه outbounds داشته باشد")
        require(outs.length() > 0) { "هیچ outbound در JSON پیدا نشد" }
        return (0 until outs.length()).map { i ->
            val o = outs.getJSONObject(i)
            require(o.has("type")) { "outbound شماره ${i + 1} فاقد type است" }
            Parsed(o.optString("tag", "Profile ${i + 1}"), JSONObject(o.toString()))
        }
    }

    private fun parseUri(line: String, index: Int): Parsed {
        val scheme = line.substringBefore("://", "").lowercase()
        return when (scheme) {
            "vless", "trojan", "hysteria2", "hy2", "tuic" -> parseUriBased(line, scheme, index)
            "vmess" -> parseVmess(line, index)
            "ss" -> parseShadowsocks(line, index)
            else -> error("پروتکل پشتیبانی‌نشده: $scheme")
        }
    }

    private fun parseUriBased(line: String, scheme: String, index: Int): Parsed {
        val u = URI(line)
        val host = u.host ?: error("آدرس سرور نامعتبر است")
        val port = u.port.takeIf { it > 0 } ?: when (scheme) { "hysteria2", "hy2" -> 443; "tuic" -> 443; else -> error("پورت مشخص نشده") }
        val q = query(u.rawQuery)
        val type = when (scheme) { "hy2" -> "hysteria2"; else -> scheme }
        val out = JSONObject().put("type", type).put("tag", "proxy-$index").put("server", host).put("server_port", port)
        when (type) {
            "vless" -> {
                out.put("uuid", decode(u.rawUserInfo?.substringBefore(':') ?: error("UUID موجود نیست")))
                if (q["flow"].isNullOrBlank().not()) out.put("flow", q["flow"])
            }
            "trojan", "hysteria2" -> out.put("password", decode(u.rawUserInfo ?: error("رمز موجود نیست")))
            "tuic" -> {
                val creds = (u.rawUserInfo ?: error("شناسه و رمز موجود نیست")).split(':', limit = 2)
                require(creds.size == 2) { "فرمت TUIC نامعتبر است" }
                out.put("uuid", decode(creds[0])).put("password", decode(creds[1]))
                out.put("congestion_control", q["congestion_control"] ?: "bbr")
                out.put("udp_relay_mode", q["udp_relay_mode"] ?: "native")
            }
        }
        val tlsOn = q["security"] == "tls" || q["security"] == "reality" || type in listOf("trojan", "hysteria2", "tuic") || q["sni"] != null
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
                tls.put("reality", reality)
            }
            out.put("tls", tls)
        }
        val network = q["type"] ?: q["network"]
        when (network) {
            "ws" -> {
                val ws = JSONObject().put("path", q["path"] ?: "/")
                q["host"]?.let { ws.put("headers", JSONObject().put("Host", it)) }
                out.put("transport", JSONObject().put("type", "ws").put("path", ws.optString("path")).apply { if (ws.has("headers")) put("headers", ws.getJSONObject("headers")) })
            }
            "grpc" -> out.put("transport", JSONObject().put("type", "grpc").put("service_name", q["serviceName"] ?: q["service_name"] ?: ""))
            "httpupgrade" -> out.put("transport", JSONObject().put("type", "httpupgrade").put("path", q["path"] ?: "/").put("host", q["host"] ?: ""))
        }
        val name = decode(u.rawFragment ?: "$type-$index")
        return Parsed(name, out)
    }

    private fun parseVmess(line: String, index: Int): Parsed {
        val body = line.substringAfter("://").substringBefore('#')
        val decoded = String(Base64.decode(pad(body), Base64.URL_SAFE or Base64.NO_WRAP), StandardCharsets.UTF_8)
        val j = JSONObject(decoded)
        val out = JSONObject().put("type", "vmess").put("tag", "proxy-$index")
            .put("server", j.getString("add")).put("server_port", j.optInt("port", 443))
            .put("uuid", j.getString("id")).put("alter_id", j.optInt("aid", 0))
            .put("security", j.optString("scy", "auto"))
        if (j.optString("tls") == "tls") out.put("tls", JSONObject().put("enabled", true).put("server_name", j.optString("sni", j.optString("host"))))
        when (j.optString("net")) {
            "ws" -> out.put("transport", JSONObject().put("type", "ws").put("path", j.optString("path", "/")))
            "grpc" -> out.put("transport", JSONObject().put("type", "grpc").put("service_name", j.optString("path")))
        }
        return Parsed(j.optString("ps", "vmess-$index"), out)
    }

    private fun parseShadowsocks(line: String, index: Int): Parsed {
        val u = URI(line)
        val raw = u.rawUserInfo ?: line.substringAfter("://").substringBefore('@')
        val decoded = try { String(Base64.decode(pad(raw), Base64.URL_SAFE or Base64.NO_WRAP), StandardCharsets.UTF_8) } catch (_: Exception) { decode(raw) }
        val pair = decoded.split(':', limit = 2)
        require(pair.size == 2) { "فرمت Shadowsocks باید method:password باشد" }
        val out = JSONObject().put("type", "shadowsocks").put("tag", "proxy-$index")
            .put("server", u.host ?: error("سرور SS نامعتبر است")).put("server_port", u.port.takeIf { it > 0 } ?: error("پورت SS مشخص نشده"))
            .put("method", pair[0]).put("password", pair[1])
        return Parsed(decode(u.rawFragment ?: "shadowsocks-$index"), out)
    }

    /** Builds a complete sing-box 1.15 configuration (TUN inbound driven by the Android VpnService). */
    fun config(outbounds: List<Parsed>, dns: String = "1.1.1.1"): String {
        require(outbounds.isNotEmpty()) { "حداقل یک سرور لازم است" }
        val tag = outbounds.first().outbound.optString("tag", "proxy-1")
        val all = JSONArray()
        outbounds.forEach { all.put(JSONObject(it.outbound.toString())) }
        all.put(JSONObject().put("type", "direct").put("tag", "direct"))
        val servers = JSONArray()
            .put(JSONObject().put("type", "https").put("tag", "dns-remote").put("server", dns).put("detour", tag))
            .put(JSONObject().put("type", "udp").put("tag", "dns-direct").put("server", "223.5.5.5"))
        val tun = JSONObject().put("type", "tun").put("tag", "tun-in")
            .put("address", JSONArray().put("172.19.0.1/30").put("fdfe:dcba:9876::1/126"))
            .put("mtu", 9000).put("auto_route", true).put("strict_route", true)
        val rules = JSONArray()
            .put(JSONObject().put("action", "sniff"))
            .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
            .put(JSONObject().put("ip_is_private", true).put("action", "route").put("outbound", "direct"))
        val route = JSONObject().put("rules", rules).put("auto_detect_interface", true)
            .put("default_domain_resolver", JSONObject().put("server", "dns-direct"))
            .put("final", tag)
        val root = JSONObject()
            .put("log", JSONObject().put("level", "info"))
            .put("dns", JSONObject().put("servers", servers).put("final", "dns-remote"))
            .put("inbounds", JSONArray().put(tun))
            .put("outbounds", all)
            .put("route", route)
        return root.toString(2)
    }

    private fun query(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { it.contains('=') }.associate {
        decode(it.substringBefore('=')) to decode(it.substringAfter('='))
    }
    private fun decode(s: String): String = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    private fun pad(s: String) = s + "=".repeat((4 - s.length % 4) % 4)
}
