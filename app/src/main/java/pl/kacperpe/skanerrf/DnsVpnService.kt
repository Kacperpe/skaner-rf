package pl.kacperpe.skanerrf

import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** Log zapytań DNS + zapis pakietów do PCAP. */
object DnsLog {
    data class Entry(val time: Long, val app: String, val domain: String, val qtype: String, val answers: List<String>, val rcode: Int)

    val entries = CopyOnWriteArrayList<Entry>()
    @Volatile var running = false
    @Volatile var upstream = "1.1.1.1"
    private val pcap = ByteArrayOutputStream()
    private const val PCAP_MAX = 30 * 1024 * 1024

    fun clear() { entries.clear(); synchronized(pcap) { pcap.reset() } }

    fun addPacket(pkt: ByteArray, len: Int) {
        synchronized(pcap) {
            if (pcap.size() > PCAP_MAX) return
            val now = System.currentTimeMillis()
            val h = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt((now / 1000).toInt()); h.putInt(((now % 1000) * 1000).toInt()); h.putInt(len); h.putInt(len)
            pcap.write(h.array()); pcap.write(pkt, 0, len)
        }
    }

    /** Plik PCAP (LINKTYPE_RAW = 101) – otwiera się w Wiresharku. */
    fun pcapBytes(): ByteArray {
        val g = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        g.putInt(0xa1b2c3d4.toInt()); g.putShort(2); g.putShort(4); g.putInt(0); g.putInt(0); g.putInt(65535); g.putInt(101)
        synchronized(pcap) { return g.array() + pcap.toByteArray() }
    }
}

class DnsVpnService : VpnService() {

    companion object {
        const val ACTION_STOP = "stop"
        const val TUN_ADDR = "10.111.222.1"
        const val DNS_ADDR = "10.111.222.2"
    }

    private var tun: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private var pool = Executors.newFixedThreadPool(8)
    private val dnsIp = InetAddress.getByName(DNS_ADDR).address

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopVpn(); stopSelf(); return START_NOT_STICKY }
        if (tun != null) return START_STICKY
        if (pool.isShutdown) pool = Executors.newFixedThreadPool(8)
        tun = Builder()
            .setSession("Skaner RF – log DNS")
            .addAddress(TUN_ADDR, 32)
            .addDnsServer(DNS_ADDR)
            .addRoute(DNS_ADDR, 32)       // do tunelu trafia TYLKO ruch DNS, reszta idzie normalnie
            .addDisallowedApplication(packageName)
            .setBlocking(true)
            .setMtu(1500)
            .establish()
        if (tun == null) { stopSelf(); return START_NOT_STICKY }
        DnsLog.running = true
        val fd = tun!!.fileDescriptor
        val out = FileOutputStream(fd)
        reader = Thread {
            val input = FileInputStream(fd)
            val buf = ByteArray(32767)
            while (DnsLog.running) {
                val n = try { input.read(buf) } catch (e: Exception) { -1 }
                if (n <= 0) { if (!DnsLog.running) break else continue }
                val pkt = buf.copyOf(n)
                pool.execute { handle(pkt, out) }
            }
        }.apply { name = "dns-tun"; start() }
        return START_STICKY
    }

    override fun onRevoke() { stopVpn(); super.onRevoke() }
    override fun onDestroy() { stopVpn(); super.onDestroy() }

    private fun stopVpn() {
        DnsLog.running = false
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        reader?.interrupt()
        pool.shutdownNow()
    }

    private fun handle(p: ByteArray, out: FileOutputStream) {
        if (p.size < 28 || (p[0].toInt() shr 4) != 4 || p[9].toInt() != 17) return
        val ihl = (p[0].toInt() and 0x0F) * 4
        val dstPort = u16(p, ihl + 2)
        if (dstPort != 53) return
        val srcIp = p.copyOfRange(12, 16)
        val dstIp = p.copyOfRange(16, 20)
        val srcPort = u16(p, ihl)
        val query = p.copyOfRange(ihl + 8, p.size)
        DnsLog.addPacket(p, p.size)

        val app = appFor(srcIp, srcPort, dstIp)
        val resp: ByteArray = try {
            DatagramSocket().use { s ->
                protect(s)
                s.soTimeout = 5000
                val up = InetAddress.getByName(DnsLog.upstream)
                s.send(DatagramPacket(query, query.size, up, 53))
                val rb = ByteArray(4096)
                val dp = DatagramPacket(rb, rb.size)
                s.receive(dp)
                rb.copyOf(dp.length)
            }
        } catch (e: Exception) {
            log(app, query, null); return
        }
        log(app, query, resp)

        val total = 20 + 8 + resp.size
        val r = ByteArray(total)
        r[0] = 0x45; put16(r, 2, total); put16(r, 6, 0x4000); r[8] = 64; r[9] = 17
        System.arraycopy(dnsIp, 0, r, 12, 4); System.arraycopy(srcIp, 0, r, 16, 4)
        put16(r, 10, ipChecksum(r, 20))
        put16(r, 20, 53); put16(r, 22, srcPort); put16(r, 24, 8 + resp.size); put16(r, 26, 0)
        System.arraycopy(resp, 0, r, 28, resp.size)
        DnsLog.addPacket(r, total)
        synchronized(out) { try { out.write(r) } catch (_: Exception) {} }
    }

    private val labelCache = HashMap<Int, String>()

    private fun appFor(srcIp: ByteArray, srcPort: Int, dstIp: ByteArray): String {
        return try {
            val cm = getSystemService(ConnectivityManager::class.java)
            val uid = cm.getConnectionOwnerUid(OsConstants.IPPROTO_UDP,
                InetSocketAddress(InetAddress.getByAddress(srcIp), srcPort), InetSocketAddress(InetAddress.getByAddress(dstIp), 53))
            if (uid < 0) return "?"
            synchronized(labelCache) {
                labelCache.getOrPut(uid) {
                    val pkgs = packageManager.getPackagesForUid(uid)
                    when {
                        uid == 1000 -> "System Android"
                        pkgs.isNullOrEmpty() -> "uid $uid"
                        else -> try {
                            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkgs[0], 0)).toString() +
                                if (pkgs.size > 1) " (+${pkgs.size - 1})" else ""
                        } catch (_: PackageManager.NameNotFoundException) { pkgs[0] }
                    }
                }
            }
        } catch (_: Exception) { "?" }
    }

    private fun log(app: String, q: ByteArray, r: ByteArray?) {
        try {
            var off = 12
            val (name, after) = readName(q, off); off = after
            val qtype = u16(q, off)
            val answers = mutableListOf<String>()
            var rcode = -1
            if (r != null && r.size >= 12) {
                rcode = r[3].toInt() and 0x0F
                val qd = u16(r, 4); val an = u16(r, 6)
                var o = 12
                repeat(qd) { o = readName(r, o).second + 4 }
                repeat(an) {
                    o = readName(r, o).second
                    val type = u16(r, o); val rdl = u16(r, o + 8); val rd = o + 10
                    when (type) {
                        1 -> if (rdl == 4) answers += InetAddress.getByAddress(r.copyOfRange(rd, rd + 4)).hostAddress ?: ""
                        28 -> if (rdl == 16) answers += InetAddress.getByAddress(r.copyOfRange(rd, rd + 16)).hostAddress ?: ""
                        5 -> answers += "→ " + readName(r, rd).first
                    }
                    o = rd + rdl
                }
            }
            DnsLog.entries += DnsLog.Entry(System.currentTimeMillis(), app, name, qtypeName(qtype), answers, rcode)
            if (DnsLog.entries.size > 5000) DnsLog.entries.removeAt(0)
        } catch (_: Exception) { }
    }

    private fun qtypeName(t: Int) = when (t) {
        1 -> "A"; 28 -> "AAAA"; 5 -> "CNAME"; 12 -> "PTR"; 15 -> "MX"; 16 -> "TXT"; 33 -> "SRV"; 65 -> "HTTPS"; 64 -> "SVCB"
        else -> "typ $t"
    }

    /** Czyta nazwę domeny z obsługą kompresji; zwraca (nazwa, offset za nazwą). */
    private fun readName(b: ByteArray, start: Int): Pair<String, Int> {
        val parts = mutableListOf<String>()
        var o = start
        var end = -1
        var jumps = 0
        while (o < b.size) {
            val len = b[o].toInt() and 0xFF
            when {
                len == 0 -> { o++; break }
                len and 0xC0 == 0xC0 -> {
                    if (end < 0) end = o + 2
                    o = ((len and 0x3F) shl 8) or (b[o + 1].toInt() and 0xFF)
                    if (++jumps > 20) break
                }
                else -> { parts += String(b, o + 1, len, Charsets.US_ASCII); o += len + 1 }
            }
        }
        return parts.joinToString(".") to (if (end >= 0) end else o)
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }

    private fun ipChecksum(b: ByteArray, len: Int): Int {
        var sum = 0
        var i = 0
        while (i < len) { sum += u16(b, i); i += 2 }
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }
}
