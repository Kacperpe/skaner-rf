package pl.kacperpe.skanerrf

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.GnssMeasurementsEvent
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

object GnssLog {
    val alerts = ArrayList<CellMonitor.Alert>()
    fun alert(level: Ui.Level, text: String) {
        val now = System.currentTimeMillis()
        if (alerts.any { it.text == text && now - it.time < 10 * 60_000 }) return
        alerts += CellMonitor.Alert(now, level, text)
    }
}

class GnssActivity : AppCompatActivity() {

    private lateinit var lm: LocationManager
    private lateinit var bars: BarsView
    private lateinit var graph: LineGraph
    private lateinit var summary: TextView
    private lateinit var alertsBox: LinearLayout
    private var lastLoc: Location? = null
    private var hadFix = 0L
    private var lastStrong = 0L
    private val agcSamples = ArrayList<Double>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val colors = mapOf(
        GnssStatus.CONSTELLATION_GPS to Color.rgb(109, 74, 255), GnssStatus.CONSTELLATION_GALILEO to Color.rgb(30, 168, 133),
        GnssStatus.CONSTELLATION_GLONASS to Color.rgb(220, 50, 81), GnssStatus.CONSTELLATION_BEIDOU to Color.rgb(255, 153, 0),
        GnssStatus.CONSTELLATION_QZSS to Color.rgb(0, 188, 212), GnssStatus.CONSTELLATION_SBAS to Color.GRAY,
    )
    private val names = mapOf(
        GnssStatus.CONSTELLATION_GPS to "GPS", GnssStatus.CONSTELLATION_GALILEO to "Galileo", GnssStatus.CONSTELLATION_GLONASS to "GLONASS",
        GnssStatus.CONSTELLATION_BEIDOU to "BeiDou", GnssStatus.CONSTELLATION_QZSS to "QZSS", GnssStatus.CONSTELLATION_SBAS to "SBAS",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "GPS: zakłócenia i spoofing", "Pokazuje satelity i siłę ich sygnału (C/N0). Najlepiej działa na zewnątrz.")
        summary = Ui.body(this)
        box.addView(Ui.card(this).apply { addView(summary) })
        box.addView(Ui.caption(this, "Siła sygnału satelitów (dB-Hz): fiolet GPS, zielony Galileo, czerwony GLONASS, pomarańcz BeiDou"))
        bars = BarsView(this)
        box.addView(bars, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(170)).apply { bottomMargin = dp(10) })
        box.addView(Ui.caption(this, "Średnia siła sygnału satelitów użytych do pozycji"))
        graph = LineGraph(this, 10f, 55f, 120).apply { unit = "" }
        box.addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(140)).apply { bottomMargin = dp(10) })
        box.addView(Ui.h2(this, "Alerty"))
        alertsBox = Ui.card(this)
        box.addView(alertsBox)
        box.addView(Ui.caption(this, "Spoofing: wszystkie satelity mają podobnie mocny sygnał, pozycja skacze, zegar się rozjeżdża. " +
            "Zagłuszanie: satelity są widoczne, ale ich sygnał nagle słabnie i znika pozycja."))
        lm = getSystemService(LocationManager::class.java)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
        renderAlerts()
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r); start()
    }

    override fun onResume() { super.onResume(); start() }
    override fun onPause() { super.onPause(); stop() }

    private val locListener = LocationListener { l -> onLocation(l) }

    private val statusCb = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) = runOnUiThread { onStatus(s) }
    }

    private val measCb = object : GnssMeasurementsEvent.Callback() {
        override fun onGnssMeasurementsReceived(e: GnssMeasurementsEvent) {
            val agc: Double? = if (Build.VERSION.SDK_INT >= 33 && e.gnssAutomaticGainControls.isNotEmpty())
                e.gnssAutomaticGainControls.map { it.levelDb }.average()
            else {
                @Suppress("DEPRECATION")
                e.measurements.filter { it.hasAutomaticGainControlLevelDb() }.map { it.automaticGainControlLevelDb }.takeIf { it.isNotEmpty() }?.average()
            }
            if (agc != null) runOnUiThread { onAgc(agc) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun start() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, locListener, Looper.getMainLooper())
            lm.registerGnssStatusCallback(mainExecutor, statusCb)
            lm.registerGnssMeasurementsCallback(mainExecutor, measCb)
        } catch (e: Exception) { summary.text = "GPS niedostępny: ${e.message}" }
    }

    private fun stop() {
        try { lm.removeUpdates(locListener); lm.unregisterGnssStatusCallback(statusCb); lm.unregisterGnssMeasurementsCallback(measCb) } catch (_: Exception) {}
    }

    private var used = 0
    private var visible = 0
    private var meanCn0 = 0.0

    private fun onStatus(s: GnssStatus) {
        val sats = (0 until s.satelliteCount).map { i ->
            Triple(s.getConstellationType(i), s.getSvid(i), s.getCn0DbHz(i)) to s.usedInFix(i)
        }.filter { it.first.third > 0 }
        visible = sats.size
        val usedSats = sats.filter { it.second }
        used = usedSats.size
        bars.bars = sats.sortedByDescending { it.first.third }.take(32).map { (t, u) ->
            val col = colors[t.first] ?: Color.LTGRAY
            BarsView.Bar("${t.second}", t.third, if (u) col else Color.argb(110, Color.red(col), Color.green(col), Color.blue(col)))
        }
        val cn = usedSats.map { it.first.third.toDouble() }
        meanCn0 = if (cn.isNotEmpty()) cn.average() else 0.0
        graph.add(meanCn0.toFloat())
        val now = System.currentTimeMillis()
        if (sats.any { it.first.third > 25 }) lastStrong = now

        if (cn.size >= 6) {
            val sd = sqrt(cn.map { (it - meanCn0) * (it - meanCn0) }.average())
            if (sd < 1.5 && meanCn0 > 38) GnssLog.alert(Ui.Level.BAD, "Podejrzanie jednolite sygnały satelitów (odch. %.1f dB przy średniej %.0f dB-Hz) – typowe dla spoofingu.".format(sd, meanCn0))
        }
        if (hadFix > 0 && now - hadFix < 120_000 && visible >= 4 && now - lastStrong > 20_000)
            GnssLog.alert(Ui.Level.WARN, "Satelity widoczne, ale sygnał nagle osłabł – możliwe zagłuszanie (albo wejście do budynku).")
        val byConst = sats.groupBy { names[it.first.first] ?: "inne" }.map { "${it.key} ${it.value.count { s -> s.second }}/${it.value.size}" }
        summary.text = "Satelitów: widocznych $visible, w pozycji $used\nŚredni sygnał: %.1f dB-Hz\n".format(meanCn0) +
            byConst.joinToString(" · ") + (lastLoc?.let { "\nDokładność: %.0f m".format(it.accuracy) } ?: "\nCzekam na pozycję…")
        renderAlerts()
    }

    private fun onLocation(l: Location) {
        val prev = lastLoc
        if (prev != null) {
            val dt = (l.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
            val d = prev.distanceTo(l)
            if (dt > 0 && d / dt > 100 && d > 200) GnssLog.alert(Ui.Level.BAD, "Skok pozycji o %.0f m w %.0f s (%.0f km/h) – możliwy spoofing.".format(d, dt, d / dt * 3.6))
        }
        val skew = abs(l.time - System.currentTimeMillis())
        if (skew > 15_000) GnssLog.alert(Ui.Level.WARN, "Czas z GPS różni się od zegara telefonu o ${skew / 1000} s.")
        lastLoc = l
        hadFix = System.currentTimeMillis()
    }

    private fun onAgc(agc: Double) {
        agcSamples += agc
        if (agcSamples.size > 30) {
            val base = agcSamples.take(30).sorted()[15]
            if (abs(agc - base) > 8) GnssLog.alert(Ui.Level.WARN, "Duża zmiana wzmocnienia odbiornika (AGC %.1f → %.1f dB) – możliwe zakłócenia w paśmie GPS.".format(base, agc))
        }
    }

    private fun renderAlerts() {
        alertsBox.removeAllViews()
        val a = GnssLog.alerts.takeLast(8).reversed()
        if (a.isEmpty()) alertsBox.addView(Ui.check(this, Ui.Level.OK, "Brak oznak zakłóceń", if (agcSamples.isEmpty()) "AGC: telefon nie raportuje" else "AGC: %.1f dB".format(agcSamples.last())))
        a.forEach { alertsBox.addView(Ui.check(this, it.level, it.text, fmt.format(Date(it.time)))) }
    }
}
