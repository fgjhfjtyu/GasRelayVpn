package com.hosein.gasvpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.OsConstants
import io.nekohasekai.libbox.AutoRedirectHandler
import io.nekohasekai.libbox.AutoRedirectSession
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.io.File
import java.net.InetSocketAddress
import io.nekohasekai.libbox.NetworkInterface as BoxNetworkInterface
import io.nekohasekai.libbox.Notification as BoxNotification
import java.net.NetworkInterface as JNetworkInterface

/**
 * Runs the sing-box core (libbox) as an Android VpnService.
 *
 * The core is started from the JSON file `sing-box-config.json` in the app's private files
 * directory (written by MainActivity / SingBoxProfile). All platform callbacks that libbox needs
 * (TUN creation, socket protection, default-network monitor, interface list) are implemented here.
 */
class SingBoxVpnService : VpnService(), PlatformInterface, CommandServerHandler {

    companion object {
        const val ACTION_STOP = "stop"
        const val PREF_STATUS = "sb_status"
        private const val CHANNEL_ID = "singbox"
        @Volatile var running = false
        private var setupDone = false
    }

    private val lock = Any()
    private var server: CommandServer? = null
    private var tun: ParcelFileDescriptor? = null
    private var starting = false

    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private var monitorThread: HandlerThread? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var currentNetwork: Network? = null

    // ---------------------------------------------------------------- lifecycle

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopEngine(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "sing-box", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("sing-box در حال اتصال است")
            .setSmallIcon(android.R.drawable.ic_lock_lock).build())
        synchronized(lock) {
            if (starting || server != null) return START_NOT_STICKY
            starting = true
        }
        setStatus("در حال راه‌اندازی هسته sing-box…")
        Thread({ startEngine() }, "singbox-start").start()
        return START_NOT_STICKY
    }

    private fun startEngine() {
        try {
            val cfg = File(filesDir, "sing-box-config.json")
            if (!cfg.exists()) throw IllegalStateException("ابتدا پیکربندی sing-box را بسازید و ذخیره کنید")
            val content = cfg.readText()

            val base = File(filesDir, "sing-box").apply { mkdirs() }
            synchronized(Companion) {
                if (!setupDone) {
                    val o = SetupOptions()
                    o.setBasePath(base.absolutePath)
                    o.setWorkingPath(base.absolutePath)
                    o.setTempPath(cacheDir.absolutePath)
                    o.setFixAndroidStack(false)
                    o.setCommandServerListenPort(0)
                    o.setCommandServerSecret("")
                    o.setLogMaxLines(3000L)
                    o.setDebug(false)
                    o.setCrashReportSource("GasRelayVpn")
                    o.setOomKillerEnabled(false)
                    o.setOomMemoryLimit(0L)
                    Libbox.setup(o)
                    setupDone = true
                }
            }

            val srv = Libbox.newCommandServer(this, this)
            synchronized(lock) { server = srv }
            srv.startOrReloadService(content, OverrideOptions())

            running = true
            VpnState.setActive(this, "sing-box", "sing-box متصل است")
            getSystemService(NotificationManager::class.java).notify(2,
                Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("sing-box فعال است")
                    .setSmallIcon(android.R.drawable.ic_lock_lock).build())
        } catch (e: Throwable) {
            setStatus("خطا در راه‌اندازی sing-box: ${e.message ?: e.javaClass.simpleName}")
            stopEngine(keepStatus = true)
        } finally {
            synchronized(lock) { starting = false }
        }
    }

    private fun stopEngine(keepStatus: Boolean = false) {
        val srv: CommandServer? = synchronized(lock) { val s = server; server = null; s }
        running = false
        VpnState.clearActive(this, "sing-box")
        try { srv?.closeService() } catch (_: Throwable) {}
        try { srv?.close() } catch (_: Throwable) {}
        stopMonitor()
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        if (!keepStatus) setStatus("قطع شد")
        stopForeground(true)
        stopSelf()
    }

    override fun onRevoke() { stopEngine() }
    override fun onDestroy() { stopEngine(); super.onDestroy() }

    private fun setStatus(s: String) {
        getSharedPreferences("cfg", MODE_PRIVATE).edit().putString(PREF_STATUS, s).apply()
    }

    // ---------------------------------------------------------------- CommandServerHandler

    override fun serviceStop() { Thread({ stopEngine() }, "singbox-stop").start() }
    override fun serviceReload() {
        val srv = server ?: return
        srv.startOrReloadService(File(filesDir, "sing-box-config.json").readText(), OverrideOptions())
    }
    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus()
    override fun setSystemProxyEnabled(enabled: Boolean) {}
    override fun triggerNativeCrash() {}
    override fun writeDebugMessage(message: String) {}
    override fun connectSSHAgent(): Int = throw UnsupportedOperationException("ssh agent")

    // ---------------------------------------------------------------- PlatformInterface: TUN + sockets

    override fun localDNSTransport(): LocalDNSTransport? = null

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!protect(fd)) throw IllegalStateException("android: protect() failed for fd $fd")
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) throw IllegalStateException("android: missing VPN permission")
        val b = Builder().setSession("sing-box").setMtu(options.getMTU()).setMetered(false)

        var hasV4 = false
        var hasV6 = false
        options.getInet4Address().each { b.addAddress(it.address(), it.prefix()); hasV4 = true }
        options.getInet6Address().each { b.addAddress(it.address(), it.prefix()); hasV6 = true }

        if (options.getAutoRoute()) {
            val dns = options.getDNSServerAddress()
            while (dns.hasNext()) b.addDnsServer(dns.next())

            var any4 = false
            var any6 = false
            options.getInet4RouteRange().each { b.addRoute(it.address(), it.prefix()); any4 = true }
            options.getInet6RouteRange().each { b.addRoute(it.address(), it.prefix()); any6 = true }
            if (!any4 && hasV4) b.addRoute("0.0.0.0", 0)
            if (!any6 && hasV6) b.addRoute("::", 0)

            val include = options.getIncludePackage()
            while (include.hasNext()) runCatching { b.addAllowedApplication(include.next()) }
            val exclude = options.getExcludePackage()
            while (exclude.hasNext()) runCatching { b.addDisallowedApplication(exclude.next()) }
        }

        if (options.isHTTPProxyEnabled()) {
            val bypass = ArrayList<String>()
            val it = options.getHTTPProxyBypassDomain()
            while (it.hasNext()) bypass.add(it.next())
            b.setHttpProxy(
                if (bypass.isEmpty()) ProxyInfo.buildDirectProxy(options.getHTTPProxyServer(), options.getHTTPProxyServerPort())
                else ProxyInfo.buildDirectProxy(options.getHTTPProxyServer(), options.getHTTPProxyServerPort(), bypass)
            )
        }

        val pfd = b.establish() ?: throw IllegalStateException("android: VPN not prepared or revoked")
        tun = pfd
        return pfd.fd
    }

    private inline fun RoutePrefixIterator.each(f: (io.nekohasekai.libbox.RoutePrefix) -> Unit) {
        while (hasNext()) f(next())
    }

    override fun registerMyInterface(name: String) {}

    // ---------------------------------------------------------------- PlatformInterface: network monitor

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        stopMonitor()
        val ht = HandlerThread("singbox-net").also { it.start() }
        monitorThread = ht
        val handler = Handler(ht.looper)
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { currentNetwork = network; report(listener, network) }
            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                if (network == currentNetwork) report(listener, network)
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (network == currentNetwork) report(listener, network)
            }
            override fun onLost(network: Network) {
                if (network == currentNetwork) { currentNetwork = null; report(listener, null) }
            }
        }
        netCallback = cb
        if (Build.VERSION.SDK_INT >= 31) cm.registerBestMatchingNetworkCallback(request, cb, handler)
        else cm.requestNetwork(request, cb, handler)
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) { stopMonitor() }

    private fun stopMonitor() {
        netCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        netCallback = null
        monitorThread?.quitSafely()
        monitorThread = null
        currentNetwork = null
    }

    private fun report(listener: InterfaceUpdateListener, network: Network?) {
        try {
            if (network == null) {
                setUnderlyingNetworks(null)
                listener.updateDefaultInterface("", -1, false, false)
                return
            }
            val name = cm.getLinkProperties(network)?.interfaceName
            val index = name?.let { runCatching { JNetworkInterface.getByName(it)?.index }.getOrNull() } ?: -1
            if (name == null || index < 0) {
                listener.updateDefaultInterface("", -1, false, false)
                return
            }
            setUnderlyingNetworks(arrayOf(network))
            val metered = cm.getNetworkCapabilities(network)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
            listener.updateDefaultInterface(name, index, metered, false)
        } catch (_: Throwable) {}
    }

    @Suppress("DEPRECATION")
    override fun getInterfaces(): NetworkInterfaceIterator {
        val javaIfaces = JNetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        val out = ArrayList<BoxNetworkInterface>()
        for (network in cm.allNetworks) {
            val lp = cm.getLinkProperties(network) ?: continue
            val caps = cm.getNetworkCapabilities(network) ?: continue
            val name = lp.interfaceName ?: continue
            val ji = javaIfaces.find { it.name == name } ?: continue
            val bi = BoxNetworkInterface()
            bi.setName(name)
            bi.setIndex(ji.index)
            bi.setMTU(runCatching { ji.mtu }.getOrDefault(1500))
            bi.setAddresses(StringList(ji.interfaceAddresses.map {
                "${it.address.hostAddress?.substringBefore('%')}/${it.networkPrefixLength}"
            }))
            bi.setDNSServer(StringList(lp.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }))
            bi.setDNSSearchDomain(StringList(emptyList()))
            bi.setGateway(StringList(lp.routes.mapNotNull { r ->
                if (r.isDefaultRoute) r.gateway?.hostAddress?.substringBefore('%') else null
            }))
            bi.setType(when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                else -> Libbox.InterfaceTypeOther
            })
            var flags = 0
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
            if (ji.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
            if (ji.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
            if (ji.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
            bi.setFlags(flags)
            bi.setMetered(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
            out.add(bi)
        }
        return InterfaceList(out)
    }

    override fun findConnectionOwner(
        ipProtocol: Int, sourceAddress: String, sourcePort: Int,
        destinationAddress: String, destinationPort: Int,
    ): ConnectionOwner {
        val uid = cm.getConnectionOwnerUid(
            ipProtocol, InetSocketAddress(sourceAddress, sourcePort), InetSocketAddress(destinationAddress, destinationPort))
        if (uid == Process.INVALID_UID) throw IllegalStateException("android: connection owner not found")
        val owner = ConnectionOwner()
        owner.setUserId(uid)
        owner.setAndroidPackageNames(StringList(packageManager.getPackagesForUid(uid)?.toList().orEmpty()))
        return owner
    }

    // ---------------------------------------------------------------- PlatformInterface: unused on Android

    override fun underNetworkExtension(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState? = null
    override fun clearDNSCache() {}
    override fun sendNotification(notification: BoxNotification) {}
    override fun cancelNotification(identifier: String, typeID: Int) {}
    override fun startNeighborMonitor(listener: NeighborUpdateListener) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}
    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() { throw UnsupportedOperationException("shell") }
    override fun openShellSession(
        user: PlatformUser, command: String, environ: StringIterator, term: String, rows: Int, cols: Int,
    ): ShellSession = throw UnsupportedOperationException("shell")
    override fun lookupUser(username: String): PlatformUser = throw UnsupportedOperationException("lookup user")
    override fun lookupSFTPServer(): String = throw UnsupportedOperationException("sftp")
    override fun readSystemSSHHostKey(): String = throw UnsupportedOperationException("ssh host key")
    override fun tailscaleHostname(): String = ""
    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions): BridgeSession = throw UnsupportedOperationException("bridge")
    override fun usePlatformAutoRedirect(): Boolean = false
    override fun createAutoRedirect(options: ByteArray, handler: AutoRedirectHandler): AutoRedirectSession =
        throw UnsupportedOperationException("auto redirect")

    // ---------------------------------------------------------------- iterator helpers

    private class StringList(private val items: List<String>) : StringIterator {
        private var i = 0
        override fun len(): Int = items.size
        override fun hasNext(): Boolean = i < items.size
        override fun next(): String = items[i++]
    }

    private class InterfaceList(private val items: List<BoxNetworkInterface>) : NetworkInterfaceIterator {
        private var i = 0
        override fun hasNext(): Boolean = i < items.size
        override fun next(): BoxNetworkInterface = items[i++]
    }
}
