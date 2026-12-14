package com.hosein.gasvpn

import org.json.JSONArray
import org.json.JSONObject

/** Builds an Xray-core configuration (local SOCKS inbound) from a intermediate outbound model. */
object XrayProfile {
    const val SOCKS_PORT = 10808
    private val supportedTypes = setOf("vless", "vmess", "trojan", "shadowsocks", "socks", "http", "wireguard")
    fun supports(type: String) = type.lowercase() in supportedTypes

    fun config(
        ob: JSONObject,
        dnsServer: String = "1.1.1.1",
        privateDirect: Boolean = true,
        directDomains: List<String> = emptyList(),
        directIps: List<String> = emptyList(),
        blockedDomains: List<String> = emptyList(),
        blockedIps: List<String> = emptyList(),
        sniffing: Boolean = true,
        logLevel: String = "warning",
        muxEnabled: Boolean = false,
        muxConcurrency: Int = 8,
        ipv6Enabled: Boolean = false,
        preferIpv6: Boolean = false,
        routeOnly: Boolean = false,
        socksPort: Int = SOCKS_PORT,
        socksUdp: Boolean = true,
        socksUsername: String = "",
        socksPassword: String = "",
        socksListen: String = "127.0.0.1",
        domesticDns: String = "",
        dnsHosts: JSONObject = JSONObject(),
        domainStrategy: String = "AsIs",
        muxXudpConcurrency: Int = -1,
        muxXudpQuic: String = "reject"
    ): String {
        val type = ob.getString("type").lowercase()
        require(supports(type)) { "پروتکل $type توسط Xray این نسخه پشتیبانی نمی‌شود" }
        val proxy: JSONObject
        if (ob.optBoolean("xray_raw")) {
            // Preserve a user-imported Xray outbound as-is, changing only its tag for our generated routing table.
            proxy = JSONObject(ob.getJSONObject("raw").toString()).put("tag", "proxy")
        } else {
            val host = ob.getString("server")
            val port = ob.getInt("server_port")
            proxy = JSONObject().put("tag", "proxy")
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
            "socks" -> proxy.put("protocol", "socks").put("settings", JSONObject().put("servers",
                JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().apply {
                    if (ob.optString("username").isNotBlank()) put(JSONObject().put("user", ob.optString("username")).put("pass", ob.optString("password")))
                }))))
            "http" -> proxy.put("protocol", "http").put("settings", JSONObject().put("servers",
                JSONArray().put(JSONObject().put("address", host).put("port", port).put("users", JSONArray().apply {
                    if (ob.optString("username").isNotBlank()) put(JSONObject().put("user", ob.optString("username")).put("pass", ob.optString("password")))
                }))))
            "wireguard" -> {
                val peer = JSONObject().put("publicKey", ob.optString("public_key")).put("endpoint", "$host:$port")
                ob.optJSONArray("allowed_ips")?.let { peer.put("allowedIPs", it) }
                val settings = JSONObject().put("secretKey", ob.getString("secret_key"))
                    .put("address", ob.optJSONArray("local_address") ?: JSONArray().put("10.0.0.2/32"))
                    .put("peers", JSONArray().put(peer))
                ob.optInt("mtu").takeIf { it > 0 }?.let { settings.put("mtu", it) }
                proxy.put("protocol", "wireguard").put("settings", settings)
            }
                else -> error("پروتکل $type در این نسخهٔ Xray پیاده‌سازی نشده است")
            }
            if (type != "wireguard") proxy.put("streamSettings", stream(ob))
        }

        val accounts = JSONArray()
        if (socksUsername.isNotBlank() && socksPassword.isNotBlank()) {
            accounts.put(JSONObject().put("user", socksUsername).put("pass", socksPassword))
        }
        val socksSettings = JSONObject()
            .put("auth", if (accounts.length() > 0) "password" else "noauth")
            .put("udp", socksUdp)
            .put("ip", "127.0.0.1")
        if (accounts.length() > 0) socksSettings.put("accounts", accounts)
        val inbound = JSONObject().put("tag", "socks").put("listen", socksListen).put("port", socksPort)
            .put("protocol", "socks")
            .put("settings", socksSettings)
            .put("sniffing", JSONObject().put("enabled", sniffing).put("routeOnly", routeOnly).put("destOverride", JSONArray().put("http").put("tls")))

        val privateRule = JSONObject().put("type", "field").put("outboundTag", "direct").put("ip", JSONArray()
            .put("10.0.0.0/8").put("172.16.0.0/12").put("192.168.0.0/16").put("127.0.0.0/8").put("169.254.0.0/16"))

        if (ipv6Enabled) privateRule.getJSONArray("ip").put("fc00::/7").put("fe80::/10")
        val rules = JSONArray()
        if (blockedDomains.isNotEmpty()) rules.put(JSONObject().put("type", "field").put("outboundTag", "block").put("domain", JSONArray().apply { blockedDomains.filter { it.isNotBlank() }.forEach { put(if (it.startsWith("geosite:")) it else "domain:$it") } }))
        if (blockedIps.isNotEmpty()) rules.put(JSONObject().put("type", "field").put("outboundTag", "block").put("ip", JSONArray().apply { blockedIps.filter { it.isNotBlank() }.forEach { put(it) } }))
        if (directDomains.isNotEmpty()) rules.put(JSONObject().put("type", "field").put("outboundTag", "direct").put("domain", JSONArray().apply { directDomains.filter { it.isNotBlank() }.forEach { put(if (it.startsWith("geosite:") || it.startsWith("domain:")) it else "domain:$it") } }))
        if (directIps.isNotEmpty()) rules.put(JSONObject().put("type", "field").put("outboundTag", "direct").put("ip", JSONArray().apply { directIps.filter { it.isNotBlank() }.forEach { put(it) } }))
        if (privateDirect) rules.put(privateRule)
        val mux = JSONObject().put("enabled", muxEnabled).put("concurrency", muxConcurrency)
        if (muxXudpConcurrency >= -1) mux.put("xudpConcurrency", muxXudpConcurrency)
        if (muxXudpQuic in setOf("reject", "allow", "skip")) mux.put("xudpProxyUDP443", muxXudpQuic)
        if (muxEnabled && type != "wireguard") proxy.put("mux", mux)

        val dnsServers = JSONArray().put(dnsServer)
        if (domesticDns.isNotBlank() && domesticDns != dnsServer) dnsServers.put(domesticDns)
        val dns = JSONObject().put("servers", dnsServers).put("queryStrategy", if (preferIpv6) "UseIPv6" else "UseIP")
        if (dnsHosts.length() > 0) dns.put("hosts", dnsHosts)

        val root = JSONObject()
            .put("log", JSONObject().put("loglevel", logLevel))
            .put("dns", dns)
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(proxy)
                .put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
                .put(JSONObject().put("tag", "block").put("protocol", "blackhole")))
            .put("routing", JSONObject().put("domainStrategy", domainStrategy).put("rules", rules))
        return root.toString(2)
    }

    private fun stream(ob: JSONObject): JSONObject {
        // UseIP makes Xray resolve the proxy server's domain itself (no /etc/resolv.conf on Android).
        val s = JSONObject().put("sockopt", JSONObject().put("domainStrategy", "UseIP"))
        val t = ob.optJSONObject("transport")
        val net = when (t?.optString("type")) {
            "ws" -> "ws"
            "grpc" -> "grpc"
            "httpupgrade" -> "httpupgrade"
            "xhttp" -> "xhttp"
            "http" -> "http"
            else -> "tcp"
        }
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
            "xhttp" -> s.put("xhttpSettings",
                JSONObject().put("path", t!!.optString("path", "/")).put("host", t.optString("host"))
                    .put("mode", t.optString("mode", "auto")))
            "http" -> s.put("httpSettings", JSONObject()
                .put("path", t!!.optString("path", "/"))
                .put("host", t.optJSONArray("host") ?: JSONArray().put(t.optString("host"))))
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
                    .put("spiderX", reality.optString("spider_x", "/")))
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
