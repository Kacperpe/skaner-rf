package pl.kacperpe.skanerrf

import android.content.Intent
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
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Pełne przechwytywanie ruchu TWOJEGO telefonu (IPv4) przez VPN, jak PCAPdroid.
 * Loguje pakiety do PCAP i zarazem je przekazuje, żeby internet działał dalej.
 * Własny, uproszczony stos TCP/UDP w Kotlinie – wersja beta.
 */
object CaptureLog {
    data class Flow(
        val key: String, val proto: String, val app: String, val dst: String, val port: Int,
        @Volatile var host: String = "", @Volatile var up: Long = 0, @Volatile var down: Long = 0,
        val start: Long = System.currentTimeMillis(), @Volatile var last: Long = start,
    )

    val flows = ConcurrentHashMap<String, Flow>()
    val dnsNames = ConcurrentHashMap<String, String>()   // ip -> nazwa z DNS
    @Volatile var running = false
    @Volatile var packets = 0L
    @Volatile var bytes = 0L
    private val pcap = ByteArrayOutputStream()
    private const val PCAP_MAX = 60 * 1024 * 1024

    fun clear() { flows.clear(); packets = 0; bytes = 0; synchronized(pcap) { pcap.reset() } }

    fun record(pkt: ByteArray, len: Int) {
        packets++; bytes += len
        synchronized(pcap) {
            if (pcap.size() > PCAP_MAX) return
            val now = System.currentTimeMillis()
            val h = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt((now / 1000).toInt()); h.putInt(((now % 1000) * 1000).toInt()); h.putInt(len); h.putInt(len)
            pcap.write(h.array()); pcap.write(pkt, 0, len)
        }
    }

    fun pcapBytes(): ByteArray {
        val g = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        g.putInt(0xa1b2c3d4.toInt()); g.putShort(2); g.putShort(4); g.putInt(0); g.putInt(0); g.putInt(65535); g.putInt(101)
        synchronized(pcap) { return g.array() + pcap.toByteArray() }
    }
}

class CaptureVpnService : VpnService() {

    companion object { const val ACTION_STOP = "stop"; const val MTU = 16384 }

    private var tun: ParcelFileDescriptor? = null
    private lateinit var out: FileOutputStream
    private var reader: Thread? = null
    private val tcp = ConcurrentHashMap<String, TcpConn>()
    private val udp = ConcurrentHashMap<String, UdpConn>()
    private val pool = Executors.newCachedThreadPool()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopCapture(); stopSelf(); return START_NOT_STICKY }
        if (tun != null) return START_STICKY
        tun = Builder().setSession("Skaner RF – pełny ruch")
            .addAddress("10.215.0.1", 32)
            .addRoute("0.0.0.0", 0)                 // tylko IPv4; IPv6 idzie normalnie (nie jest łapany)
            .addDnsServer("1.1.1.1")
            .addDisallowedApplication(packageName)
            .setMtu(MTU).setBlocking(true).establish() ?: run { stopSelf(); return START_NOT_STICKY }
        CaptureLog.running = true
        out = FileOutputStream(tun!!.fileDescriptor)
        val input = FileInputStream(tun!!.fileDescriptor)
        reader = thread(name = "cap-tun") {
            val buf = ByteArray(MTU)
            while (CaptureLog.running) {
                val n = try { input.read(buf) } catch (e: Exception) { if (!CaptureLog.running) break else continue }
                if (n <= 0) continue
                val pkt = buf.copyOf(n)
                CaptureLog.record(pkt, n)
                try { handle(pkt, n) } catch (_: Exception) {}
            }
        }
        return START_STICKY
    }

    override fun onRevoke() { stopCapture(); super.onRevoke() }
    override fun onDestroy() { stopCapture(); super.onDestroy() }

    private fun stopCapture() {
        CaptureLog.running = false
        tcp.values.forEach { it.close() }; tcp.clear()
        udp.values.forEach { it.close() }; udp.clear()
        try { tun?.close() } catch (_: Exception) {}
        tun = null; reader?.interrupt()
        try { pool.shutdownNow() } catch (_: Exception) {}
    }

    fun writeToTun(pkt: ByteArray) { synchronized(out) { try { out.write(pkt); CaptureLog.record(pkt, pkt.size) } catch (_: Exception) {} } }

    private fun appName(srcIp: ByteArray, srcPort: Int, dstIp: ByteArray, dstPort: Int, proto: Int): String {
        return try {
            val cm = getSystemService(ConnectivityManager::class.java)
            val uid = cm.getConnectionOwnerUid(proto,
                InetSocketAddress(InetAddress.getByAddress(srcIp), srcPort),
                InetSocketAddress(InetAddress.getByAddress(dstIp), dstPort))
            when {
                uid == 1000 -> "System Android"
                uid < 0 -> "?"
                else -> packageManager.getPackagesForUid(uid)?.firstOrNull()?.let { pkg ->
                    try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
                } ?: "uid $uid"
            }
        } catch (_: Exception) { "?" }
    }

    // ---------- rozdział pakietów ----------

    private fun handle(p: ByteArray, len: Int) {
        if (len < 20 || (p[0].toInt() shr 4) != 4) return
        val ihl = (p[0].toInt() and 0x0F) * 4
        val proto = p[9].toInt() and 0xFF
        val srcIp = p.copyOfRange(12, 16); val dstIp = p.copyOfRange(16, 20)
        when (proto) {
            6 -> handleTcp(p, ihl, len, srcIp, dstIp)
            17 -> handleUdp(p, ihl, len, srcIp, dstIp)
        }
    }

    // ---------- UDP ----------

    private fun handleUdp(p: ByteArray, ihl: Int, len: Int, srcIp: ByteArray, dstIp: ByteArray) {
        val srcPort = u16(p, ihl); val dstPort = u16(p, ihl + 2)
        val payloadOff = ihl + 8
        val payload = p.copyOfRange(payloadOff, len)
        val key = "UDP ${srcIp.ip()}:$srcPort>${dstIp.ip()}:$dstPort"
        val flow = CaptureLog.flows.getOrPut(key) {
            CaptureLog.Flow(key, "UDP", appName(srcIp, srcPort, dstIp, dstPort, OsConstants.IPPROTO_UDP), dstIp.ip(), dstPort,
                host = if (dstPort == 53) "DNS" else CaptureLog.dnsNames[dstIp.ip()] ?: "")
        }
        flow.up += payload.size; flow.last = System.currentTimeMillis()
        if (dstPort == 53) parseDnsQuery(payload)

        val conn = udp.getOrPut(key) {
            UdpConn(srcIp, srcPort, dstIp, dstPort).also { c ->
                protect(c.sock)
                c.reader = thread(name = "udp") {
                    val rb = ByteArray(32767)
                    while (CaptureLog.running && !c.sock.isClosed) {
                        val dp = DatagramPacket(rb, rb.size)
                        try { c.sock.receive(dp) } catch (_: Exception) { break }
                        val data = rb.copyOf(dp.length)
                        flow.down += data.size; flow.last = System.currentTimeMillis()
                        if (srcPort != 53 && dstPort == 53) parseDnsAnswer(data)
                        if (dstPort == 53) parseDnsAnswer(data)
                        writeToTun(buildUdp(dstIp, srcIp, dstPort, srcPort, data))
                    }
                }
            }
        }
        try { conn.sock.send(DatagramPacket(payload, payload.size, InetAddress.getByAddress(dstIp), dstPort)) } catch (_: Exception) {}
    }

    inner class UdpConn(val srcIp: ByteArray, val srcPort: Int, val dstIp: ByteArray, val dstPort: Int) {
        val sock = DatagramSocket().apply { soTimeout = 30000 }
        var reader: Thread? = null
        fun close() { try { sock.close() } catch (_: Exception) {} }
    }

    // ---------- TCP ----------

    private fun handleTcp(p: ByteArray, ihl: Int, len: Int, srcIp: ByteArray, dstIp: ByteArray) {
        val srcPort = u16(p, ihl); val dstPort = u16(p, ihl + 2)
        val seq = u32(p, ihl + 4); val ack = u32(p, ihl + 8)
        val dataOff = ((p[ihl + 12].toInt() and 0xF0) shr 4) * 4
        val flags = p[ihl + 13].toInt() and 0xFF
        val fin = flags and 0x01 != 0; val syn = flags and 0x02 != 0; val rst = flags and 0x04 != 0
        val payloadOff = ihl + dataOff
        val payload = if (len > payloadOff) p.copyOfRange(payloadOff, len) else ByteArray(0)
        val key = "TCP ${srcIp.ip()}:$srcPort>${dstIp.ip()}:$dstPort"

        if (rst) { tcp.remove(key)?.close(); return }

        if (syn && flags and 0x10 == 0) { // SYN (nowe połączenie)
            if (tcp.size > 300) { tcp.entries.firstOrNull()?.let { it.value.close(); tcp.remove(it.key) } }
            val flow = CaptureLog.flows.getOrPut(key) {
                CaptureLog.Flow(key, "TCP", appName(srcIp, srcPort, dstIp, dstPort, OsConstants.IPPROTO_TCP), dstIp.ip(), dstPort,
                    host = CaptureLog.dnsNames[dstIp.ip()] ?: "")
            }
            val conn = TcpConn(srcIp, srcPort, dstIp, dstPort, flow)
            tcp[key] = conn
            conn.onSyn(seq)
            return
        }

        val conn = tcp[key] ?: return
        conn.flow.last = System.currentTimeMillis()
        if (payload.isNotEmpty()) {
            conn.flow.up += payload.size
            if (dstPort == 443) sniffSni(payload, conn.flow)
            else if (dstPort == 80) sniffHttpHost(payload, conn.flow)
            conn.onData(seq, payload)
        }
        if (fin) conn.onFin(seq)
    }

    inner class TcpConn(val srcIp: ByteArray, val srcPort: Int, val dstIp: ByteArray, val dstPort: Int, val flow: CaptureLog.Flow) {
        private var sock: Socket? = null
        private var myseq = (Math.random() * 0xFFFFFFFFL).toLong() and 0xFFFFFFFFL  // seq, który wysyłamy do apki
        private var theirseq = 0L                                                   // seq, którego oczekujemy od apki (ack)
        @Volatile private var established = false
        @Volatile private var closed = false

        fun onSyn(clientSeq: Long) {
            theirseq = (clientSeq + 1) and 0xFFFFFFFFL
            pool.execute {
                try {
                    val s = Socket()
                    protect(s)
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(InetAddress.getByAddress(dstIp), dstPort), 10000)
                    sock = s
                    // SYN-ACK do apki
                    sendSeg(0x12, ByteArray(0))     // SYN+ACK
                    myseq = (myseq + 1) and 0xFFFFFFFFL
                    established = true
                    // czytanie z serwera -> do apki
                    thread(name = "tcp-rd") {
                        val rb = ByteArray(MTU - 40)
                        try {
                            val input = s.getInputStream()
                            while (!closed) {
                                val n = input.read(rb)
                                if (n < 0) break
                                flow.down += n; flow.last = System.currentTimeMillis()
                                sendSeg(0x18, rb.copyOf(n))   // PSH+ACK
                                myseq = (myseq + n) and 0xFFFFFFFFL
                            }
                            sendSeg(0x11, ByteArray(0))       // FIN+ACK
                            myseq = (myseq + 1) and 0xFFFFFFFFL
                        } catch (_: Exception) { try { sendRst() } catch (_: Exception) {} }
                    }
                } catch (e: Exception) { sendRst(); tcp.remove(flow.key) }
            }
        }

        fun onData(seq: Long, data: ByteArray) {
            if (!established) return
            if (seq != theirseq) { sendSeg(0x10, ByteArray(0)); return } // retransmisja/niespójność -> ACK stanu
            try { sock?.getOutputStream()?.apply { write(data); flush() } } catch (_: Exception) { close(); return }
            theirseq = (theirseq + data.size) and 0xFFFFFFFFL
            sendSeg(0x10, ByteArray(0)) // ACK
        }

        fun onFin(seq: Long) {
            theirseq = (theirseq + 1) and 0xFFFFFFFFL
            sendSeg(0x10, ByteArray(0))
            try { sock?.shutdownOutput() } catch (_: Exception) {}
        }

        private fun sendRst() { sendSeg(0x14, ByteArray(0)); closed = true }

        private fun sendSeg(flags: Int, data: ByteArray) {
            if (closed && flags != 0x14) return
            writeToTun(buildTcp(dstIp, srcIp, dstPort, srcPort, myseq, theirseq, flags, data))
        }

        fun close() {
            closed = true
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    // ---------- budowanie pakietów ----------

    private fun buildUdp(srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int, data: ByteArray): ByteArray {
        val total = 20 + 8 + data.size
        val r = ByteArray(total)
        r[0] = 0x45; put16(r, 2, total); put16(r, 6, 0x4000); r[8] = 64; r[9] = 17
        System.arraycopy(srcIp, 0, r, 12, 4); System.arraycopy(dstIp, 0, r, 16, 4)
        put16(r, 10, ipChecksum(r, 20))
        put16(r, 20, srcPort); put16(r, 22, dstPort); put16(r, 24, 8 + data.size); put16(r, 26, 0)
        System.arraycopy(data, 0, r, 28, data.size)
        return r
    }

    private fun buildTcp(srcIp: ByteArray, dstIp: ByteArray, srcPort: Int, dstPort: Int, seq: Long, ack: Long, flags: Int, data: ByteArray): ByteArray {
        val total = 20 + 20 + data.size
        val r = ByteArray(total)
        r[0] = 0x45; put16(r, 2, total); put16(r, 6, 0x4000); r[8] = 64; r[9] = 6
        System.arraycopy(srcIp, 0, r, 12, 4); System.arraycopy(dstIp, 0, r, 16, 4)
        put16(r, 10, ipChecksum(r, 20))
        put16(r, 20, srcPort); put16(r, 22, dstPort)
        put32(r, 24, seq); put32(r, 28, ack)
        r[32] = 0x50                       // data offset 5 (20 B)
        r[33] = flags.toByte()
        put16(r, 34, 65535)                // okno
        System.arraycopy(data, 0, r, 40, data.size)
        put16(r, 36, tcpChecksum(r, srcIp, dstIp, 20 + data.size))
        return r
    }

    // ---------- analiza nazw hostów ----------

    private fun sniffSni(data: ByteArray, flow: CaptureLog.Flow) {
        try {
            if (data.size < 43 || data[0].toInt() != 22) return   // TLS handshake
            if (data[5].toInt() != 1) return                      // ClientHello
            var i = 43
            val sidLen = data[i].toInt() and 0xFF; i += 1 + sidLen
            val csLen = u16(data, i); i += 2 + csLen
            val compLen = data[i].toInt() and 0xFF; i += 1 + compLen
            if (i + 2 > data.size) return
            val extTotal = u16(data, i); i += 2
            val end = minOf(data.size, i + extTotal)
            while (i + 4 <= end) {
                val type = u16(data, i); val l = u16(data, i + 2); i += 4
                if (type == 0) {                                  // server_name
                    val nameLen = u16(data, i + 3)
                    flow.host = String(data, i + 5, minOf(nameLen, data.size - i - 5))
                    return
                }
                i += l
            }
        } catch (_: Exception) {}
    }

    private fun sniffHttpHost(data: ByteArray, flow: CaptureLog.Flow) {
        try {
            val s = String(data, 0, minOf(data.size, 800), Charsets.ISO_8859_1)
            Regex("(?im)^Host:\\s*(.+)$").find(s)?.let { flow.host = it.groupValues[1].trim() }
        } catch (_: Exception) {}
    }

    private fun parseDnsQuery(b: ByteArray) {}
    private fun parseDnsAnswer(b: ByteArray) {
        try {
            if (b.size < 12) return
            val qd = u16(b, 4); val an = u16(b, 6)
            var o = 12; var name = ""
            repeat(qd) { val (nm, no) = readName(b, o); name = nm; o = no + 4 }
            repeat(an) {
                val no = skipName(b, o)
                val type = u16(b, no); val rdl = u16(b, no + 8); val rd = no + 10
                if (type == 1 && rdl == 4) CaptureLog.dnsNames[b.copyOfRange(rd, rd + 4).ip()] = name
                o = rd + rdl
            }
        } catch (_: Exception) {}
    }

    private fun readName(b: ByteArray, start: Int): Pair<String, Int> {
        val parts = ArrayList<String>(); var o = start; var jumps = 0
        while (o < b.size) {
            val l = b[o].toInt() and 0xFF
            if (l == 0) { o++; break }
            if (l and 0xC0 == 0xC0) { o += 2; if (++jumps > 10) break; return parts.joinToString(".") to o }
            parts += String(b, o + 1, l, Charsets.US_ASCII); o += l + 1
        }
        return parts.joinToString(".") to o
    }
    private fun skipName(b: ByteArray, start: Int): Int {
        var o = start
        while (o < b.size) { val l = b[o].toInt() and 0xFF; if (l == 0) return o + 1; if (l and 0xC0 == 0xC0) return o + 2; o += l + 1 }
        return o
    }

    // ---------- narzędzia ----------

    private fun ByteArray.ip() = "${this[0].toInt() and 0xFF}.${this[1].toInt() and 0xFF}.${this[2].toInt() and 0xFF}.${this[3].toInt() and 0xFF}"
    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, o: Int) = ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)
    private fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }
    private fun put32(b: ByteArray, o: Int, v: Long) { b[o] = (v shr 24).toByte(); b[o + 1] = (v shr 16).toByte(); b[o + 2] = (v shr 8).toByte(); b[o + 3] = v.toByte() }

    private fun ipChecksum(b: ByteArray, len: Int): Int {
        var sum = 0L; var i = 0
        while (i < len) { sum += u16(b, i); i += 2 }
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun tcpChecksum(b: ByteArray, srcIp: ByteArray, dstIp: ByteArray, tcpLen: Int): Int {
        var sum = 0L
        for (j in 0 until 4 step 2) sum += ((srcIp[j].toInt() and 0xFF) shl 8) or (srcIp[j + 1].toInt() and 0xFF)
        for (j in 0 until 4 step 2) sum += ((dstIp[j].toInt() and 0xFF) shl 8) or (dstIp[j + 1].toInt() and 0xFF)
        sum += 6; sum += tcpLen
        var i = 20
        while (i < 20 + tcpLen - 1) { sum += u16(b, i); i += 2 }
        if (tcpLen % 2 == 1) sum += (b[20 + tcpLen - 1].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }
}
