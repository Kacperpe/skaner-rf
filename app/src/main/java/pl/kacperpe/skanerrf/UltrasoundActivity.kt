package pl.kacperpe.skanerrf

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

object UltraLog {
    val detections = ArrayList<CellMonitor.Alert>()
}

object Fft {
    /** FFT radix-2 w miejscu; n musi być potęgą 2. */
    fun transform(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang); val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0; var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}

class UltrasoundActivity : AppCompatActivity() {

    private lateinit var spec: SpectrogramView
    private lateinit var info: TextView
    private lateinit var list: LinearLayout
    @Volatile private var running = false
    private var worker: Thread? = null
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val N = 4096
    private var rate = 48000

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Ultradźwięki", "Nasłuchuje sygnałów 17,5–22 kHz, których niektóre reklamy, sklepy i apki używają do śledzenia telefonów. " +
            "Część mikrofonów obcina pasmo powyżej ~20 kHz. Nic nie jest nagrywane ani zapisywane.")
        spec = SpectrogramView(this).apply { minHz = 0f; maxHz = 24000f; markFrom = 17500f }
        box.addView(spec, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(260)).apply { bottomMargin = dp(10) })
        info = Ui.body(this, "Naciśnij Start")
        box.addView(Ui.card(this).apply { addView(info) })
        box.addView(Ui.button(this, "Start / Stop") { if (running) stopRec() else startRec() })
        box.addView(Ui.h2(this, "Wykryte sygnały"))
        list = Ui.card(this)
        box.addView(list)
        renderList()
    }

    override fun onPause() { super.onPause(); stopRec() }

    @SuppressLint("MissingPermission")
    private fun startRec() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 3); return
        }
        val am = getSystemService(AudioManager::class.java)
        val unprocessed = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val src = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.MIC
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try { AudioRecord(src, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, N * 4)) }
        catch (e: Exception) { info.text = "Mikrofon niedostępny: ${e.message}"; return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { info.text = "Nie udało się uruchomić mikrofonu"; return }
        running = true
        rec.startRecording()
        info.text = "Nasłuch… (źródło: ${if (unprocessed) "surowe" else "mikrofon"})"
        worker = Thread {
            val buf = ShortArray(N)
            val win = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
            val re = DoubleArray(N); val im = DoubleArray(N)
            val db = FloatArray(N / 2)
            val hits = HashMap<Int, Int>()
            var frames = 0
            while (running) {
                var got = 0
                while (got < N && running) { val r = rec.read(buf, got, N - got); if (r <= 0) break; got += r }
                if (got < N) continue
                for (i in 0 until N) { re[i] = buf[i] / 32768.0 * win[i]; im[i] = 0.0 }
                Fft.transform(re, im)
                for (k in 0 until N / 2) {
                    val m = (re[k] * re[k] + im[k] * im[k]) / (N * N)
                    db[k] = (10 * log10(m + 1e-14)).toFloat()
                }
                val hz = rate.toFloat() / N
                val lo = (17500 / hz).toInt(); val hi = minOf((22000 / hz).toInt(), N / 2 - 3)
                val band = db.copyOfRange(lo, hi).sorted()
                val median = band[band.size / 2]
                var peakBin = -1; var peak = -999f
                for (k in lo until hi) if (db[k] > peak) { peak = db[k]; peakBin = k }
                val prominent = peak - median > 22 && peak > -95
                val keys = hits.keys.toList()
                for (k in keys) if (abs(k - peakBin) > 2 || !prominent) hits[k] = 0
                if (prominent) {
                    val key = hits.keys.firstOrNull { abs(it - peakBin) <= 2 } ?: peakBin
                    val c = (hits[key] ?: 0) + 1
                    hits[key] = c
                    if (c == 4) {
                        val f = peakBin * hz
                        runOnUiThread { detected(f, peak - median) }
                    }
                }
                frames++
                if (frames % 2 == 0) {
                    val snap = db.copyOf()
                    val pk = if (peakBin >= 0) peakBin * hz else 0f
                    val prom = peak - median
                    runOnUiThread {
                        spec.push(snap, rate)
                        info.text = "Nasłuch… najsilniejszy ton w paśmie 17,5–22 kHz: %.0f Hz (%.0f dB ponad tło)".format(pk, prom)
                    }
                }
            }
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
        }.apply { start() }
    }

    private fun stopRec() {
        running = false
        worker = null
        if (::info.isInitialized && info.text.startsWith("Nasłuch")) info.text = "Zatrzymano"
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) startRec()
    }

    private fun detected(f: Float, prom: Float) {
        val now = System.currentTimeMillis()
        val text = "Ton %.0f Hz, %.0f dB ponad tło".format(f, prom)
        if (UltraLog.detections.lastOrNull()?.let { now - it.time < 5000 } == true) return
        UltraLog.detections += CellMonitor.Alert(now, Ui.Level.WARN, text)
        renderList()
    }

    private fun renderList() {
        list.removeAllViews()
        val d = UltraLog.detections.takeLast(15).reversed()
        if (d.isEmpty()) list.addView(Ui.check(this, Ui.Level.OK, "Nic nie wykryto", "Stały ton trwający ponad ~0,3 s pojawi się tutaj."))
        d.forEach { list.addView(Ui.check(this, it.level, it.text, fmt.format(Date(it.time)))) }
    }
}
