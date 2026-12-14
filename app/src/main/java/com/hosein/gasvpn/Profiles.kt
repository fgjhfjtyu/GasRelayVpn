package com.hosein.gasvpn

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * One entry in the server list.
 *  type "proxy"  : data = { ob: <sing-box style outbound>, uri?: original share link }
 *  type "gas"    : data = { id, key, ip, sni }  (Google Apps Script relay)
 *  type "sbjson" : data = { cfg: <complete sing-box configuration as text> }
 */
class Profile(val id: String, var type: String, var name: String, var data: JSONObject) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("type", type).put("name", name).put("data", data)

    /** Short label shown on the card (protocol). */
    fun tag(): String = when (type) {
        "gas" -> "GAS"
        "sbjson" -> "JSON"
        else -> data.optJSONObject("ob")?.optString("type", "")?.uppercase().orEmpty().ifEmpty { "PROXY" }
    }

    fun subtitle(): String = when (type) {
        "gas" -> "Google Apps Script · " + data.optString("id").let { if (it.length > 14) it.take(14) + "…" else it }
        "sbjson" -> "پیکربندی کامل sing-box"
        else -> data.optJSONObject("ob")?.let { "${it.optString("server")}:${it.optInt("server_port")}" } ?: ""
    }

    companion object {
        fun fromJson(j: JSONObject) = Profile(j.getString("id"), j.getString("type"), j.optString("name", "?"), j.optJSONObject("data") ?: JSONObject())
    }
}

object Profiles {
    private const val KEY = "profiles"
    fun newId(): String = java.util.UUID.randomUUID().toString().take(8)
    fun exists(p: SharedPreferences) = p.contains(KEY)

    fun load(p: SharedPreferences): MutableList<Profile> {
        val out = mutableListOf<Profile>()
        val arr = try { JSONArray(p.getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until arr.length()) runCatching { out.add(Profile.fromJson(arr.getJSONObject(i))) }
        return out
    }

    fun save(p: SharedPreferences, list: List<Profile>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        p.edit().putString(KEY, arr.toString()).apply()
    }
}

/** Connection state shared between the three VpnServices and the UI (through SharedPreferences). */
object VpnState {
    const val ACTIVE = "active"
    const val STATUS = "sb_status"
    private fun p(c: Context) = c.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    fun setActive(c: Context, engine: String, status: String) {
        p(c).edit().putString(ACTIVE, engine).putString(STATUS, status).apply()
    }
    /** Clears the flag only if [engine] still owns it (a newer engine may already have started). */
    fun clearActive(c: Context, engine: String, status: String? = null) {
        val sp = p(c)
        if (sp.getString(ACTIVE, "") == engine) {
            val e = sp.edit().putString(ACTIVE, "")
            if (status != null) e.putString(STATUS, status)
            e.apply()
        }
    }
    fun status(c: Context, s: String) { p(c).edit().putString(STATUS, s).apply() }
}
