package com.hosein.gasvpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import java.io.File

class RelayVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var proxy: ProxyServer? = null
    private var engineOn = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { shutdown(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("vpn", "VPN", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "vpn").setContentTitle("GAS Relay VPN فعال است")
            .setSmallIcon(android.R.drawable.ic_lock_lock).build())

        val p = getSharedPreferences("cfg", MODE_PRIVATE)
        val cfg = Cfg(Relay.normalizeId(p.getString("id", "")!!), p.getString("key", "")!!.trim(),
            p.getString("ip", "216.239.38.120")!!, p.getString("sni", "www.google.com")!!)
        if (cfg.deployId.isEmpty()) { shutdown(); return START_NOT_STICKY }

        val srv = ProxyServer(cfg, CertManager(File(filesDir, "ca")))
        srv.start(); proxy = srv

        val fd = Builder().setSession("GAS Relay").setMtu(8500)
            .addAddress("198.18.0.1", 32).addRoute("0.0.0.0", 0)
            .addAddress("fc00::1", 128).addRoute("::", 0)
            .addDnsServer("198.18.0.2")                 // answered by the engine's mapdns
            .addDisallowedApplication(packageName)      // our own relay sockets bypass the VPN
            .setBlocking(false).establish()
        if (fd == null) { shutdown(); return START_NOT_STICKY }
        tun = fd

        val conf = File(filesDir, "hev.yml")
        conf.writeText("""
tunnel:
  mtu: 8500
  ipv4: 198.18.0.1
  ipv6: 'fc00::1'
socks5:
  port: ${srv.port}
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
        engineOn = true
        VpnState.setActive(this, "relay", "رله Google Apps Script متصل است")
        return START_NOT_STICKY
    }

    private fun shutdown() {
        if (engineOn) { try { TProxyService.TProxyStopService() } catch (_: Throwable) {}; engineOn = false }
        proxy?.stop(); proxy = null
        Relay.reset()
        try { tun?.close() } catch (_: Exception) {}; tun = null
        VpnState.clearActive(this, "relay", "قطع شد")
        stopForeground(true); stopSelf()
    }

    override fun onDestroy() { shutdown(); super.onDestroy() }
}
