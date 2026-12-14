package com.hosein.gasvpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import java.io.File

/** Starts the previously configured Xray VPN after boot only when the user explicitly enabled it. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("xray_connect_on_boot", false)) return
        if (!File(context.filesDir, "xray-config.json").isFile) {
            VpnState.status(context, "اتصال خودکار: ابتدا یک‌بار به سرور متصل شو تا پیکربندی ذخیره شود")
            return
        }
        if (VpnService.prepare(context) != null) {
            VpnState.status(context, "اتصال خودکار انجام نشد: مجوز VPN دوباره لازم است")
            return
        }
        val service = Intent(context, XrayVpnService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(service)
            else context.startService(service)
        } catch (e: Exception) {
            VpnState.status(context, "اتصال خودکار Xray ناموفق بود: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
