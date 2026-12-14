package com.hosein.gasvpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Xray-core engine (the core used by v2rayNG). The Xray binary is bundled as libxray.so and runs as a
 * child process with a local SOCKS inbound; hev-socks5-tunnel feeds the VPN interface into that inbound.
 */
class XrayVpnService : VpnService() {
    private val lock = Any()
    private var tun: ParcelFileDescriptor? = null
    private var proc: Process? = null
    private var tunnelOn = false
    private var starting = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { shutdown(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("vpn", "VPN", NotificationManager.IMPORTANCE_LOW))
        startForeground(3, Notification.Builder(this, "vpn").setContentTitle("Xray در حال اتصال است")
            .setSmallIcon(android.R.drawable.ic_lock_lock).build())
        synchronized(lock) {
            if (starting || proc != null) return START_NOT_STICKY
            starting = true
        }
        VpnState.status(this, "در حال راه‌اندازی Xray…")
        Thread({ startEngine() }, "xray-start").start()
        return START_NOT_STICKY
    }

    private fun startEngine() {
        try {
            val cfg = File(filesDir, "xray-config.json")
            check(cfg.exists()) { "پیکربندی Xray ساخته نشده است" }
            val bin = File(applicationInfo.nativeLibraryDir, "libxray.so")
            check(bin.exists()) { "باینری Xray برای این معماری (${Build.SUPPORTED_ABIS.firstOrNull()}) داخل برنامه نیست" }
            val assets = File(filesDir, "xray-assets").apply { mkdirs() }
            listOf("geoip.dat", "geosite.dat").forEach { name ->
                val destination = File(assets, name)
                if (!destination.exists()) {
                    runCatching {
                        this@XrayVpnService.assets.open("xray-assets/$name").use { input ->
                            destination.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            }

            val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfg.absolutePath)
                .redirectErrorStream(true).directory(filesDir)
            pb.environment()["XRAY_LOCATION_ASSET"] = assets.absolutePath
            val p = pb.start()
            synchronized(lock) { proc = p }
            Thread({
                val exitCode = try { p.waitFor() } catch (_: InterruptedException) { return@Thread }
                val stillOwned = synchronized(lock) { proc === p }
                if (stillOwned) {
                    XrayLogStore.append(this@XrayVpnService, "ERROR: Xray process ended unexpectedly (exit=$exitCode)")
                    VpnState.status(this@XrayVpnService, "موتور Xray متوقف شد (کد خروج: $exitCode)")
                    shutdown(keepStatus = true)
                }
            }, "xray-process-watch").apply { isDaemon = true; start() }
            val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
            val socksPort = prefs.getInt("xray_active_socks_port", XrayProfile.SOCKS_PORT)

            val tail = java.util.ArrayDeque<String>()
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine {
                        synchronized(tail) { tail.addLast(it); if (tail.size > 30) tail.removeFirst() }
                        XrayLogStore.append(this@XrayVpnService, it)
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }

            var ready = false
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end && p.isAlive) {
                try {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", socksPort), 300) }
                    ready = true; break
                } catch (_: Exception) { Thread.sleep(200) }
            }
            if (!ready) {
                val log = synchronized(tail) { tail.toList() }.takeLast(5).joinToString(" | ")
                error("Xray اجرا نشد: $log")
            }

            val mtu = prefs.getInt("xray_mtu", 1500).coerceIn(576, 9000)
            val tunAddress = prefs.getString("xray_tun_address", "198.18.0.1")?.trim()
                ?.takeIf { address ->
                    val parts = address.split('.')
                    parts.size == 4 && parts.all { part -> val value = part.toIntOrNull(); value != null && value in 0..255 }
                } ?: "198.18.0.1"
            val ipv6Enabled = prefs.getBoolean("xray_ipv6", false)
            val builder = Builder().setSession("GasRelay Xray").setMtu(mtu)
                .addAddress(tunAddress, 32).addRoute("0.0.0.0", 0)
            if (ipv6Enabled) builder.addAddress("fc00::1", 128).addRoute("::", 0)
            // HEV's mapdns endpoint must remain the Android VPN resolver; Xray's upstream DNS is configured separately.
            builder.addDnsServer("198.18.0.2")
            val selectedApps = prefs.getStringSet("xray_bypass_apps", emptySet()).orEmpty()
            if (prefs.getString("xray_app_mode", "bypass") == "only") {
                check(selectedApps.isNotEmpty()) { "حالت فقط برنامه‌های انتخابی فعال است اما برنامه‌ای انتخاب نشده" }
                selectedApps.forEach { app -> builder.addAllowedApplication(app) }
            } else {
                builder.addDisallowedApplication(packageName)
                selectedApps.forEach { app -> try { builder.addDisallowedApplication(app) } catch (_: Exception) {} }
            }
            val fd = builder.setBlocking(false).establish() ?: error("اجازه VPN داده نشد")
            tun = fd

            val conf = File(filesDir, "hev-xray.yml")
            val socksUser = prefs.getString("xray_socks_username", "").orEmpty()
            val socksPass = prefs.getString("xray_socks_password", "").orEmpty()
            val socksUdp = prefs.getBoolean("xray_socks_udp", true)
            val proxySharing = prefs.getBoolean("xray_proxy_sharing", false)
            check(!proxySharing || (socksUser.isNotBlank() && socksPass.isNotBlank())) {
                "برای اشتراک‌گذاری پروکسی در شبکه محلی، نام کاربری و رمز عبور تنظیم کن"
            }
            val hevLog = prefs.getString("hev_log_level", "warn")?.takeIf { it in setOf("debug", "info", "warn", "error") } ?: "warn"
            val rwTimeout = prefs.getString("hev_rw_timeout", "")?.toLongOrNull()?.takeIf { it in 1..3600 }?.times(1000L)
            conf.writeText(buildString {
                appendLine("tunnel:")
                appendLine("  mtu: $mtu")
                appendLine("  ipv4: $tunAddress")
                if (ipv6Enabled) appendLine("  ipv6: 'fc00::1'")
                appendLine("socks5:")
                appendLine("  port: $socksPort")
                appendLine("  address: 127.0.0.1")
                appendLine("  udp: '${if (socksUdp) "udp" else "tcp"}'")
                if (socksUser.isNotBlank() && socksPass.isNotBlank()) {
                    appendLine("  username: '${socksUser.replace("'", "''")}'")
                    appendLine("  password: '${socksPass.replace("'", "''")}'")
                }
                appendLine("mapdns:")
                appendLine("  address: 198.18.0.2")
                appendLine("  port: 53")
                appendLine("  network: 100.64.0.0")
                appendLine("  netmask: 255.192.0.0")
                appendLine("  cache-size: 10000")
                appendLine("misc:")
                appendLine("  task-stack-size: 81920")
                appendLine("  log-level: $hevLog")
                if (rwTimeout != null) {
                    appendLine("  tcp-read-write-timeout: $rwTimeout")
                    appendLine("  udp-read-write-timeout: $rwTimeout")
                }
            })
            check(TProxyService.TProxyStartService(conf.absolutePath, fd.fd)) {
                "راه‌اندازی پل HEV موفق نبود"
            }
            tunnelOn = true
            VpnState.setActive(this, "xray", "Xray متصل است")
            getSystemService(NotificationManager::class.java).notify(3,
                Notification.Builder(this, "vpn").setContentTitle("Xray فعال است")
                    .setSmallIcon(android.R.drawable.ic_lock_lock).build())
        } catch (e: Throwable) {
            VpnState.status(this, "خطا در راه‌اندازی Xray: ${e.message ?: e.javaClass.simpleName}")
            XrayLogStore.append(this, "ERROR: ${e.stackTraceToString()}")
            shutdown(keepStatus = true)
        } finally {
            synchronized(lock) { starting = false }
        }
    }

    private fun shutdown(keepStatus: Boolean = false) {
        if (tunnelOn) {
            try {
                if (!TProxyService.TProxyStopService()) XrayLogStore.append(this, "WARN: HEV tunnel stop reported failure")
            } catch (_: Throwable) { }
            tunnelOn = false
        }
        val p = synchronized(lock) { val x = proc; proc = null; x }
        try {
            p?.destroy()
            if (p != null && p.isAlive) {
                try { if (!p.waitFor(700, java.util.concurrent.TimeUnit.MILLISECONDS)) p.destroyForcibly() }
                catch (_: InterruptedException) { Thread.currentThread().interrupt(); p.destroyForcibly() }
            }
        } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        VpnState.clearActive(this, "xray", if (keepStatus) null else "قطع شد")
        stopForeground(true); stopSelf()
    }

    override fun onRevoke() { shutdown() }
    override fun onDestroy() { shutdown(); super.onDestroy() }
}
