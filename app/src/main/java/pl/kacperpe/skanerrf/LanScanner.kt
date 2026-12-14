package pl.kacperpe.skanerrf

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Skaner sieci lokalnej: ping/TCP, porty, banery, mDNS, SSDP/UPnP. Tylko Twoja sieć. */
object LanScanner {
    class Host(val ip: String) {
        @Volatile var name = ""
        val ports: MutableSet<Int> = ConcurrentHashMap.newKeySet()
        val banners = ConcurrentHashMap<Int, String>()
        val services: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile var upnp = ""
        @Volatile var igd = false
        @Volatile var gateway = false
        @Volatile var self = false
        val kind: String get() = classify(this)
        val ipNum: Long get() = ip.split('.').fold(0L) { a, p -> a * 256 + (p.toLongOrNull() ?: 0) }
    }

    val hosts = ConcurrentHashMap<String, Host>()
    @Volatile var running = false
    @Volatile var progress = ""
    @Volatile var gateway: String? = null
    @Volatile var selfIp: String? = null
    @Volatile var lastScan = 0L

    val PORTS = intArrayOf(21, 22, 23, 53, 80, 81, 139, 443, 445, 554, 631, 1883, 1900, 3389, 5000, 5001, 7000, 7547, 8000, 8008, 8009,
        8080, 8081, 8443, 8554, 8888, 8899, 9000, 9100, 34567, 37777, 49152, 62078)
    val PORT_NAMES = mapOf(21 to "FTP", 22 to "SSH", 23 to "Telnet", 53 to "DNS", 80 to "HTTP", 81 to "HTTP", 139 to "NetBIOS", 443 to "HTTPS",
        445 to "SMB", 554 to "RTSP", 631 to "IPP", 1883 to "MQTT", 1900 to "UPnP", 3389 to "RDP", 5000 to "UPnP/Synology", 5001 to "Synology",
        7000 to "AirPlay", 7547 to "TR-069", 8000 to "HTTP/kamera", 8008 to "Cast", 8009 to "Cast", 8080 to "HTTP", 8081 to "HTTP",
        8443 to "HTTPS", 8554 to "RTSP", 8888 to "HTTP", 8899 to "ONVIF", 9000 to "HTTP", 9100 to "Drukarka", 34567 to "DVR (XMeye)",
        37777 to "Dahua", 49152 to "UPnP", 62078 to "iPhone")
    private val HTTP_PORTS = setOf(80, 81, 5000, 8000, 8008, 8080, 8081, 8888, 8899, 9000)

    val CAMERA_WORDS = listOf("hikvision", "dahua", "ipcam", "ip camera", "webcam", "onvif", "ezviz", "imou", "reolink", "foscam", "amcrest",
        "uniview", "tapo", "wyze", "yi-", "yicam", "xiaomi camera", "mijia", "imilab", "tuya", "smart life", "dvr", "nvr", "xmeye", "camera", "kamera", "cam_")

    fun network(ctx: Context): Pair<String, Int>? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val lp: LinkProperties = cm.getLinkProperties(cm.activeNetwork) ?: return null
        val la = lp.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        selfIp = la.address.hostAddress
        gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
        return la.address.hostAddress!! to la.prefixLength
    }

    fun classify(h: Host): String {
        val text = (h.name + " " + h.upnp + " " + h.banners.values.joinToString(" ") + " " + h.services.joinToString(" ")).lowercase()
        return when {
            h.self -> "Ten telefon"
            h.gateway || h.igd -> "Router"
            h.ports.any { it in setOf(554, 8554, 37777, 34567, 8899) } || CAMERA_WORDS.any { text.contains(it) } || text.contains("_rtsp") -> "Kamera / rejestrator"
            h.ports.any { it in setOf(9100, 631) } || text.contains("_ipp") || text.contains("_printer") || text.contains("printer") -> "Drukarka"
            h.ports.any { it in setOf(8008, 8009) } || text.contains("_googlecast") || text.contains("chromecast") -> "Chromecast / TV"
            text.contains("tv") || text.contains("bravia") || text.contains("webos") || text.contains("tizen") -> "Telewizor"
            62078 in h.ports || text.contains("_airplay") || text.contains("_companion-link") || text.contains("iphone") || text.contains("ipad") -> "Apple"
            text.contains("synology") || text.contains("qnap") || text.contains("nas") -> "NAS"
            1883 in h.ports || text.contains("_hap") || text.contains("esp") || text.contains("shelly") -> "IoT / smart home"
            3389 in h.ports -> "Komputer Windows"
            h.ports.any { it in setOf(445, 139) } || text.contains("_smb") || text.contains("_workstation") -> "Komputer / udział"
            text.contains("android") -> "Android"
            else -> "Urządzenie"
        }
    }

    private fun tcp(ip: String, port: Int, timeout: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(ip, port), timeout); true }
    } catch (_: Exception) { false }

    private fun readBanner(ip: String, port: Int): String? = try {
        Socket().use { s ->
            s.connect(InetSocketAddress(ip, port), 800); s.soTimeout = 1500
            if (port == 554 || port == 8554) s.getOutputStream().write("OPTIONS rtsp://$ip:$port/ RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray())
            val r = BufferedReader(InputStreamReader(s.getInputStream()))
            val lines = (0 until 6).mapNotNull { try { r.readLine() } catch (_: SocketTimeoutException) { null } }
            lines.firstOrNull { it.startsWith("Server", true) } ?: lines.firstOrNull { it.isNotBlank() }
        }?.take(80)
    } catch (_: Exception) { null }

    private fun httpInfo(ip: String, port: Int): String? = try {
        val c = URL("http://$ip:$port/").openConnection() as HttpURLConnection
        c.connectTimeout = 1200; c.readTimeout = 1500; c.instanceFollowRedirects = false
        val code = c.responseCode
        val server = c.getHeaderField("Server")
        val auth = c.getHeaderField("WWW-Authenticate")
        val body = try { (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText().take(20000) } } catch (_: Exception) { null } ?: ""
        val title = Regex("<title>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(body)?.groupValues?.get(1)?.trim()
        c.disconnect()
        listOfNotNull("HTTP $code", server?.let { "Server: $it" }, title?.takeIf { it.isNotBlank() }?.let { "„${it.take(50)}”" },
            auth?.let { "logowanie: ${it.substringBefore(' ')}" }).joinToString(" · ")
    } catch (_: Exception) { null }

    fun scan(ctx: Context, onUpdate: () -> Unit) {
        if (running) return
        running = true
        hosts.clear()
        Thread {
            try { doScan(ctx.applicationContext, onUpdate) } catch (e: Exception) { progress = "Błąd: ${e.message}" }
            running = false
            lastScan = System.currentTimeMillis()
            onUpdate()
        }.start()
    }

    private fun doScan(ctx: Context, onUpdate: () -> Unit) {
        val (ip, prefix) = network(ctx) ?: run { progress = "Brak połączenia IPv4 (połącz się z Wi-Fi)"; return }
        val parts = ip.split('.').map { it.toInt() }
        val selfNum = parts.fold(0L) { a, p -> a * 256 + p }
        val bits = maxOf(prefix, 24)
        val mask = (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
        val net = selfNum and mask
        val count = (1L shl (32 - bits)) - 2
        val targets = (1..count).map { n ->
            val v = net + n
            "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"
        }
        progress = "Szukam urządzeń w ${targets.first()}–${targets.last()}…"; onUpdate()

        val wifi = ctx.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("skaner-lan").apply { setReferenceCounted(false); acquire() }
        val ssdp = Thread { ssdp(onUpdate) }.apply { start() }
        val mdns = Mdns(ctx, onUpdate).also { it.start() }

        val pool = Executors.newFixedThreadPool(48)
        val quick = intArrayOf(80, 443, 445, 62078, 8080, 22, 554, 7000, 9100, 8008)
        for (t in targets) pool.execute {
            val ping = try { InetAddress.getByName(t).isReachable(500) } catch (_: Exception) { false }
            val alive = t == ip || ping || quick.any { p -> tcp(t, p, 250) }
            if (alive) {
                val h = hosts.getOrPut(t) { Host(t) }
                h.self = t == ip; h.gateway = t == gateway
                onUpdate()
            }
        }
        pool.shutdown(); pool.awaitTermination(90, TimeUnit.SECONDS)

        progress = "Znaleziono ${hosts.size} urządzeń. Sprawdzam porty i nazwy…"; onUpdate()
        val pool2 = Executors.newFixedThreadPool(48)
        for (h in hosts.values) {
            if (h.self) continue
            pool2.execute {
                try {
                    val n = InetAddress.getByName(h.ip).canonicalHostName
                    if (n != h.ip && h.name.isBlank()) h.name = n
                } catch (_: Exception) {}
            }
            for (p in PORTS) pool2.execute { if (tcp(h.ip, p, 450)) { h.ports += p; onUpdate() } }
        }
        pool2.shutdown(); pool2.awaitTermination(120, TimeUnit.SECONDS)

        progress = "Odczytuję banery usług…"; onUpdate()
        val pool3 = Executors.newFixedThreadPool(16)
        for (h in hosts.values) for (p in h.ports.toList()) pool3.execute {
            val b = when {
                p in HTTP_PORTS -> httpInfo(h.ip, p)
                p in setOf(21, 22, 23, 554, 8554) -> readBanner(h.ip, p)
                else -> null
            }
            if (!b.isNullOrBlank()) { h.banners[p] = b; onUpdate() }
        }
        pool3.shutdown(); pool3.awaitTermination(60, TimeUnit.SECONDS)

        ssdp.join(8000)
        mdns.stop()
        lock.release()
        progress = "Gotowe: ${hosts.size} urządzeń"
    }

    /** Szczegółowy skan jednego hosta (np. routera) + SSDP. */
    fun scanSingle(ctx: Context, ip: String): Host {
        val h = hosts.getOrPut(ip) { Host(ip) }
        h.gateway = ip == gateway
        val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("skaner-router").apply { setReferenceCounted(false); acquire() }
        val ssdpThread = Thread { ssdp {} }.apply { start() }
        val pool = Executors.newFixedThreadPool(32)
        for (p in PORTS) pool.execute { if (tcp(ip, p, 700)) h.ports += p }
        pool.shutdown(); pool.awaitTermination(30, TimeUnit.SECONDS)
        for (p in h.ports.toList()) {
            val b = when {
                p in HTTP_PORTS -> httpInfo(ip, p)
                p in setOf(21, 22, 23) -> readBanner(ip, p)
                else -> null
            }
            if (!b.isNullOrBlank()) h.banners[p] = b
        }
        ssdpThread.join(8000)
        lock.release()
        return h
    }

    // ---------- SSDP / UPnP ----------

    private fun ssdp(onUpdate: () -> Unit) {
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 1000
                val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n".toByteArray()
                val dst = InetSocketAddress("239.255.255.250", 1900)
                repeat(2) { s.send(DatagramPacket(msg, msg.size, dst)) }
                val end = System.currentTimeMillis() + 5000
                val locations = HashMap<String, String>()
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    val ip = p.address.hostAddress ?: continue
                    val txt = String(p.data, 0, p.length)
                    val h = hosts.getOrPut(ip) { Host(ip) }
                    if (txt.contains("InternetGatewayDevice", true) || txt.contains("WANIPConnection", true)) h.igd = true
                    Regex("(?im)^SERVER:\\s*(.+)$").find(txt)?.groupValues?.get(1)?.let { if (h.upnp.isBlank()) h.upnp = it.trim().take(80) }
                    Regex("(?im)^LOCATION:\\s*(.+)$").find(txt)?.groupValues?.get(1)?.trim()?.let { locations.putIfAbsent(ip, it) }
                }
                for ((ip, loc) in locations) {
                    try {
                        val c = URL(loc).openConnection() as HttpURLConnection
                        c.connectTimeout = 1500; c.readTimeout = 2000
                        val xml = c.inputStream.bufferedReader().use { it.readText() }
                        fun tag(t: String) = Regex("<$t>(.*?)</$t>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.trim()
                        val desc = listOfNotNull(tag("friendlyName"), tag("manufacturer"), tag("modelName")).distinct().joinToString(" · ")
                        hosts[ip]?.let { h -> if (desc.isNotBlank()) { h.upnp = desc; if (h.name.isBlank()) h.name = tag("friendlyName") ?: "" } }
                    } catch (_: Exception) { }
                }
                onUpdate()
            }
        } catch (_: Exception) { }
    }

    // ---------- mDNS ----------

    private class Mdns(ctx: Context, val onUpdate: () -> Unit) {
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val types = listOf("_http._tcp", "_ipp._tcp", "_printer._tcp", "_googlecast._tcp", "_airplay._tcp", "_raop._tcp",
            "_spotify-connect._tcp", "_hap._tcp", "_smb._tcp", "_ssh._tcp", "_rtsp._tcp", "_workstation._tcp", "_companion-link._tcp",
            "_device-info._tcp", "_androidtvremote2._tcp", "_matter._tcp", "_sonos._tcp")
        val listeners = ArrayList<NsdManager.DiscoveryListener>()
        val queue = ArrayDeque<NsdServiceInfo>()
        @Volatile var resolving = false

        fun start() {
            for (t in types) {
                val l = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(serviceType: String) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onServiceLost(s: NsdServiceInfo) {}
                    override fun onServiceFound(s: NsdServiceInfo) { synchronized(queue) { queue.addLast(s) }; next() }
                }
                try { nsd.discoverServices(t, NsdManager.PROTOCOL_DNS_SD, l); listeners += l } catch (_: Exception) {}
            }
        }

        @Suppress("DEPRECATION")
        fun next() {
            val s = synchronized(queue) {
                if (resolving) return
                queue.removeFirstOrNull()?.also { resolving = true }
            } ?: return
            try {
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) { resolving = false; next() }
                    override fun onServiceResolved(si: NsdServiceInfo) {
                        val ip = (si.host as? Inet4Address)?.hostAddress
                        if (ip != null) {
                            val h = hosts.getOrPut(ip) { Host(ip) }
                            h.services += si.serviceType.trim('.').substringBefore("._tcp") + ": " + si.serviceName
                            if (h.name.isBlank() || h.name == ip) h.name = si.serviceName
                            onUpdate()
                        }
                        resolving = false; next()
                    }
                })
            } catch (_: Exception) { resolving = false }
        }

        fun stop() { listeners.forEach { try { nsd.stopServiceDiscovery(it) } catch (_: Exception) {} } }
    }

    fun describe(h: Host): String = buildString {
        append("Typ: ${h.kind}\n")
        if (h.name.isNotBlank()) append("Nazwa: ${h.name}\n")
        if (h.upnp.isNotBlank()) append("UPnP: ${h.upnp}\n")
        if (h.ports.isNotEmpty()) append("Porty: " + h.ports.sorted().joinToString(", ") { "$it ${PORT_NAMES[it] ?: ""}".trim() } + "\n")
        h.banners.toSortedMap().forEach { (p, b) -> append("[$p] $b\n") }
        if (h.services.isNotEmpty()) append("mDNS: " + h.services.joinToString("; ") + "\n")
    }.trim()
}
