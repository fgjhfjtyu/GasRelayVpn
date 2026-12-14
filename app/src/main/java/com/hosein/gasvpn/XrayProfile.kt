package com.hosein.gasvpn

import org.json.JSONArray
import org.json.JSONObject

/** Builds an Xray-core configuration (local SOCKS inbound) from a sing-box style outbound. */
object XrayProfile {
    const val SOCKS_PORT = 10808

    fun config(ob: JSONObject): String {
        val type = ob.getString("type")
        val host = ob.getString("server")
        val port = ob.getInt("server_port")
        val proxy = JSONObject().put("tag", "proxy")
        when (type) {
            "vless" -> {
                val user = JSONObject().put("id", ob.getString("uuid")).put("encryption", "none")
                ob.optString("flow").takeIf { it.isNotEmpty() }?.let { user.put("flow", it) }
                proxy.put("protocol", "vless").put("settings", JSONObject().put("vnext",
                    JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().put(user)))))
            }
            "vmess" -> {
                val user = JSONObject().put("id", ob.getString("uuid")).put("alterId", ob.optInt("alter_id", 0))
                    .put("security", ob.optString("security", "auto"))
                proxy.put("protocol", "vmess").put("settings", JSONObject().put("vnext",
                    JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().put(user)))))
            }
            "trojan" -> proxy.put("protocol", "trojan").put("settings", JSONObject().put("servers",
                JSONArray().put(JSONObject().put("address", host).put("port", port).put("password", ob.getString("password")))))
            "shadowsocks" -> proxy.put("protocol", "shadowsocks").put("settings", JSONObject().put("servers",
                JSONArray().put(JSONObject().put("address", host).put("port", port)
                    .put("method", ob.getString("method")).put("password", ob.getString("password")))))
            else -> error("پروتکل $type را موتور Xray پشتیبانی نمی‌کند؛ موتور را روی sing-box بگذار")
        }
        proxy.put("streamSettings", stream(ob))

        val inbound = JSONObject().put("tag", "socks").put("listen", "127.0.0.1").put("port", SOCKS_PORT)
            .put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
            .put("sniffing", JSONObject().put("enabled", true).put("destOverride", JSONArray().put("http").put("tls")))

        val privateRule = JSONObject().put("type", "field").put("outboundTag", "direct").put("ip", JSONArray()
            .put("10.0.0.0/8").put("172.16.0.0/12").put("192.168.0.0/16").put("127.0.0.0/8").put("169.254.0.0/16"))

        val root = JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("dns", JSONObject().put("servers", JSONArray().put("1.1.1.1").put("8.8.8.8")))
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(proxy)
                .put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
                .put(JSONObject().put("tag", "block").put("protocol", "blackhole")))
            .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", JSONArray().put(privateRule)))
        return root.toString(2)
    }

    private fun stream(ob: JSONObject): JSONObject {
        // UseIP makes Xray resolve the proxy server's domain itself (no /etc/resolv.conf on Android).
        val s = JSONObject().put("sockopt", JSONObject().put("domainStrategy", "UseIP"))
        val t = ob.optJSONObject("transport")
        val net = when (t?.optString("type")) { "ws" -> "ws"; "grpc" -> "grpc"; "httpupgrade" -> "httpupgrade"; else -> "tcp" }
        s.put("network", net)
        when (net) {
            "ws" -> {
                val ws = JSONObject().put("path", t!!.optString("path", "/"))
                t.optJSONObject("headers")?.optString("Host")?.takeIf { it.isNotEmpty() }
                    ?.let { ws.put("headers", JSONObject().put("Host", it)) }
                s.put("wsSettings", ws)
            }
            "grpc" -> s.put("grpcSettings", JSONObject().put("serviceName", t!!.optString("service_name")))
            "httpupgrade" -> s.put("httpupgradeSettings",
                JSONObject().put("path", t!!.optString("path", "/")).put("host", t.optString("host")))
        }
        val tls = ob.optJSONObject("tls")
        if (tls != null && tls.optBoolean("enabled")) {
            val sni = tls.optString("server_name")
            val fp = tls.optJSONObject("utls")?.optString("fingerprint").orEmpty()
            val reality = tls.optJSONObject("reality")
            if (reality != null && reality.optBoolean("enabled")) {
                s.put("security", "reality").put("realitySettings", JSONObject()
                    .put("serverName", sni).put("fingerprint", fp.ifEmpty { "chrome" })
                    .put("publicKey", reality.optString("public_key")).put("shortId", reality.optString("short_id"))
                    .put("spiderX", "/"))
            } else {
                val ts = JSONObject()
                if (sni.isNotEmpty()) ts.put("serverName", sni)
                tls.optJSONArray("alpn")?.let { ts.put("alpn", it) }
                if (tls.optBoolean("insecure")) ts.put("allowInsecure", true)
                if (fp.isNotEmpty()) ts.put("fingerprint", fp)
                s.put("security", "tls").put("tlsSettings", ts)
            }
        }
        return s
    }
}
