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

            val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfg.absolutePath)
                .redirectErrorStream(true).directory(filesDir)
            pb.environment()["XRAY_LOCATION_ASSET"] = assets.absolutePath
            val p = pb.start()
            synchronized(lock) { proc = p }

            val tail = java.util.ArrayDeque<String>()
            Thread {
                try {
                    p.inputStream.bufferedReader().forEachLine {
                        synchronized(tail) { tail.addLast(it); if (tail.size > 30) tail.removeFirst() }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true; start() }

            var ready = false
            val end = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < end && p.isAlive) {
                try {
                    Socket().use { it.connect(InetSocketAddress("127.0.0.1", XrayProfile.SOCKS_PORT), 300) }
                    ready = true; break
                } catch (_: Exception) { Thread.sleep(200) }
            }
            if (!ready) {
                val log = synchronized(tail) { tail.toList() }.takeLast(5).joinToString(" | ")
                error("Xray اجرا نشد: $log")
            }

            val fd = Builder().setSession("Xray").setMtu(8500)
                .addAddress("198.18.0.1", 32).addRoute("0.0.0.0", 0)
                .addAddress("fc00::1", 128).addRoute("::", 0)
                .addDnsServer("198.18.0.2")               // answered by hev's mapdns
                .addDisallowedApplication(packageName)    // Xray's own sockets (same UID) bypass the VPN
                .setBlocking(false).establish() ?: error("اجازه VPN داده نشد")
            tun = fd

            val conf = File(filesDir, "hev-xray.yml")
            conf.writeText("""
tunnel:
  mtu: 8500
  ipv4: 198.18.0.1
  ipv6: 'fc00::1'
socks5:
  port: ${XrayProfile.SOCKS_PORT}
  address: 127.0.0.1
  udp: 'udp'
mapdns:
  address: 198.18.0.2
  port: 53
  network: 100.64.0.0
  netmask: 255.192.0.0
  cache-size: 10000
misc:
  task-stack-size: 81920
  log-level: warn
""".trimIndent())
            TProxyService.TProxyStartService(conf.absolutePath, fd.fd)
            tunnelOn = true
            VpnState.setActive(this, "xray", "Xray متصل است")
            getSystemService(NotificationManager::class.java).notify(3,
                Notification.Builder(this, "vpn").setContentTitle("Xray فعال است")
                    .setSmallIcon(android.R.drawable.ic_lock_lock).build())
        } catch (e: Throwable) {
            VpnState.status(this, "خطا در راه‌اندازی Xray: ${e.message ?: e.javaClass.simpleName}")
            shutdown(keepStatus = true)
        } finally {
            synchronized(lock) { starting = false }
        }
    }

    private fun shutdown(keepStatus: Boolean = false) {
        if (tunnelOn) { try { TProxyService.TProxyStopService() } catch (_: Throwable) {}; tunnelOn = false }
        val p = synchronized(lock) { val x = proc; proc = null; x }
        try { p?.destroy(); p?.destroyForcibly() } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        VpnState.clearActive(this, "xray", if (keepStatus) null else "قطع شد")
        stopForeground(true); stopSelf()
    }

    override fun onRevoke() { shutdown() }
    override fun onDestroy() { shutdown(); super.onDestroy() }
}
