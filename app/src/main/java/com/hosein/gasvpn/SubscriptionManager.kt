package com.hosein.gasvpn

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Shared subscription updater used by the UI and periodic background worker. */
object SubscriptionManager {
    private val lock = Any()

    fun update(context: Context, prefs: SharedPreferences, id: String): String = synchronized(lock) {
        val subscriptions = readSubscriptions(prefs)
        val item = (0 until subscriptions.length()).mapNotNull { subscriptions.optJSONObject(it) }
            .firstOrNull { it.optString("id") == id } ?: error("اشتراک پیدا نشد")
        val url = item.getString("url")
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 25_000
        connection.instanceFollowRedirects = true
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", prefs.getString("xray_subscription_user_agent", "GasRelayVPN/1.3") ?: "GasRelayVPN/1.3")
        val raw = try {
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            connection.inputStream.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= 5 * 1024 * 1024) { "فایل اشتراک از ۵ مگابایت بزرگ‌تر است" }
                    output.write(buffer, 0, count)
                }
                String(output.toByteArray(), Charsets.UTF_8)
            }
        } finally { connection.disconnect() }

        val text = decodeSubscription(raw)
        val parsed = XrayLinkParser.parse(text)
        val compatible = parsed.filter { XrayProfile.supports(it.outbound.optString("type")) }
        require(compatible.isNotEmpty()) { "اشتراک پروفایل قابل‌استفاده با Xray ندارد" }

        val allProfiles = Profiles.load(prefs)
        val priorSubscriptionProfiles = allProfiles.filter { it.data.optString("subscription_id") == id }.toMutableList()
        val mergedProfiles = allProfiles.filterNot { it.data.optString("subscription_id") == id }.toMutableList()
        val groupName = item.optString("name").ifBlank { "اشتراک" }
        compatible.forEach { parsedProfile ->
            val key = outboundIdentity(parsedProfile.outbound)
            val matchIndex = priorSubscriptionProfiles.indexOfFirst { old ->
                outboundIdentity(old.data.optJSONObject("ob") ?: JSONObject()) == key
            }
            val previous = if (matchIndex >= 0) priorSubscriptionProfiles.removeAt(matchIndex) else null
            mergedProfiles += Profile(
                previous?.id ?: Profiles.newId(), "proxy", parsedProfile.name,
                JSONObject().put("ob", parsedProfile.outbound)
                    .put("subscription_id", id)
                    .put("group", groupName)
            )
        }
        // Preserve IDs for unchanged nodes so the user's selected server remains selected after a subscription refresh.
        Profiles.save(prefs, mergedProfiles)
        val selected = prefs.getString("selected", "").orEmpty()
        if (selected.isNotBlank() && mergedProfiles.none { it.id == selected }) {
            prefs.edit().putString("selected", mergedProfiles.firstOrNull()?.id ?: "").apply()
        }

        val now = System.currentTimeMillis()
        item.put("updated", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault()).format(Date(now)))
            .put("last_updated_at", now)
        val updated = JSONArray()
        for (i in 0 until subscriptions.length()) {
            val entry = subscriptions.optJSONObject(i)
            updated.put(if (entry?.optString("id") == id) item else subscriptions.get(i))
        }
        prefs.edit().putString("xray_subscriptions", updated.toString()).apply()
        val skipped = parsed.size - compatible.size
        val subscriptionName = item.optString("name", "اشتراک")
        "${compatible.size} سرور از اشتراک «$subscriptionName» دریافت شد" +
            if (skipped > 0) "؛ $skipped پروفایل ناسازگار با Xray نادیده گرفته شد" else ""
    }

    private fun outboundIdentity(outbound: JSONObject): String {
        if (outbound.optBoolean("xray_raw")) {
            val raw = outbound.optJSONObject("raw") ?: JSONObject()
            val protocol = raw.optString("protocol")
            val settings = raw.optJSONObject("settings") ?: JSONObject()
            val node = when (protocol) {
                "vless", "vmess" -> settings.optJSONArray("vnext")?.optJSONObject(0) ?: JSONObject()
                "trojan", "shadowsocks", "socks", "http" -> settings.optJSONArray("servers")?.optJSONObject(0) ?: JSONObject()
                else -> JSONObject()
            }
            val user = node.optJSONArray("users")?.optJSONObject(0) ?: JSONObject()
            val endpoint = if (protocol == "wireguard") {
                settings.optJSONArray("peers")?.optJSONObject(0)?.optString("endpoint").orEmpty()
            } else "${node.optString("address")}:${node.optInt("port")}"
            return listOf(protocol, endpoint, user.optString("id"), user.optString("email"),
                node.optString("password"), node.optString("method"), node.optString("user"),
                raw.optJSONObject("streamSettings")?.toString().orEmpty()).joinToString("|")
        }
        val fields = listOf("type", "server", "server_port", "uuid", "password", "method", "username", "flow")
        return fields.joinToString("|") { outbound.optString(it) }
    }

    fun readSubscriptions(prefs: SharedPreferences): JSONArray = try {
        JSONArray(prefs.getString("xray_subscriptions", "[]"))
    } catch (_: Exception) { JSONArray() }

    private fun decodeSubscription(value: String): String {
        val text = value.trim()
        if (text.contains("://") || text.startsWith("{") || text.startsWith("[")) return text
        val compact = text.filterNot { it.isWhitespace() }
        return try {
            val decoded = String(Base64.decode(compact, Base64.DEFAULT), Charsets.UTF_8).trim()
            if (decoded.contains("://") || decoded.startsWith("{") || decoded.startsWith("[")) decoded else text
        } catch (_: Exception) { text }
    }
}
