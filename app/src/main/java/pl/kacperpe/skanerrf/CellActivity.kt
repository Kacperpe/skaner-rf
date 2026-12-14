package pl.kacperpe.skanerrf

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthNr
import android.telephony.TelephonyManager
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Stan monitoringu stacji bazowych (wspólny dla ekranu i raportu). */
object CellMonitor {
    data class Cell(val gen: String, val mcc: String, val mnc: String, val area: Int, val id: Long, val pci: Int, val arfcn: Int, val dbm: Int, val registered: Boolean) {
        val key get() = "$gen|$mcc|$mnc|$area|$id"
        val op get() = operator(mcc, mnc)
    }
    data class Seen(val first: Long, var count: Int, var best: Int)
    data class Alert(val time: Long, val level: Ui.Level, val text: String)

    val history = HashMap<String, Seen>()
    val alerts = ArrayList<Alert>()
    val areaChanges = ArrayDeque<Long>()
    val cidLac = HashMap<Long, Int>()      // ta sama komórka powinna mieć stały obszar (LAC/TAC)
    var noNeighCount = 0
    var lastServing: Cell? = null
    var current: List<Cell> = emptyList()

    fun operator(mcc: String, mnc: String): String = if (mcc == "260") when (mnc) {
        "01" -> "Plus"; "02" -> "T-Mobile"; "03" -> "Orange"; "06" -> "Play"; "10", "11" -> "Sferia/Nordisk"
        "15", "16", "17" -> "Aero2/Plus"; "34" -> "NetWorkS!"; "35" -> "PKP PLK"; "45" -> "Virgin"; "98" -> "Play (test)"
        else -> "nieznany PL ($mnc)"
    } else if (mcc.isBlank()) "?" else "$mcc-$mnc"

    fun alert(level: Ui.Level, text: String) {
        val now = System.currentTimeMillis()
        if (alerts.any { it.text == text && now - it.time < 10 * 60_000 }) return
        alerts += Alert(now, level, text)
    }

    fun analyze(cells: List<Cell>) {
        current = cells
        val now = System.currentTimeMillis()
        val serving = cells.firstOrNull { it.registered } ?: return
        val isNewCell = serving.key !in history
        for (c in cells) {
            val s = history.getOrPut(c.key) { Seen(now, 0, c.dbm) }
            s.count++; if (c.dbm > s.best) s.best = c.dbm
        }
        if (serving.gen == "2G") {
            val better = cells.filter { !it.registered && (it.gen == "4G" || it.gen == "5G") && it.dbm > -110 }
            if (better.isNotEmpty())
                alert(Ui.Level.BAD, "Telefon na 2G, choć w zasięgu jest ${better.size} stacji 4G/5G – możliwe wymuszenie 2G (typowe dla IMSI-catcherów).")
            else alert(Ui.Level.WARN, "Połączenie 2G (GSM) – słabe szyfrowanie. Normalne tylko przy braku zasięgu LTE.")
        }
        val strong = when (serving.gen) { "2G" -> -55; "3G" -> -60; else -> -70 }
        if (isNewCell && history.size > 5 && serving.dbm > strong)
            alert(Ui.Level.WARN, "Nowa stacja ${serving.gen} ${serving.op} (ID ${serving.id}) od razu z bardzo silnym sygnałem ${serving.dbm} dBm.")
        if (serving.mcc == "260" && serving.op.startsWith("nieznany"))
            alert(Ui.Level.WARN, "Stacja z nieznanym kodem sieci 260-${serving.mnc}.")
        val last = lastServing
        if (last != null && last.area != serving.area && last.mnc == serving.mnc) {
            areaChanges.addLast(now)
            while (areaChanges.isNotEmpty() && now - areaChanges.first() > 5 * 60_000) areaChanges.removeFirst()
            if (areaChanges.size >= 4) alert(Ui.Level.WARN, "Częste zmiany obszaru (LAC/TAC): ${areaChanges.size} w 5 min – nietypowe, jeśli stoisz w miejscu.")
        }
        if (serving.id == 0L || serving.id == Int.MAX_VALUE.toLong()) alert(Ui.Level.INFO, "Stacja bez identyfikatora – część telefonów tak raportuje 5G NSA.")

        // AIMSICD: ta sama komórka (Cell ID) nie powinna zmieniać obszaru (LAC/TAC)
        if (serving.id > 0) {
            val prevArea = cidLac[serving.id]
            if (prevArea != null && prevArea != serving.area)
                alert(Ui.Level.WARN, "Komórka ID ${serving.id} raportuje inny obszar (LAC/TAC $prevArea → ${serving.area}) – niespójność typowa dla podrobionej stacji.")
            cidLac[serving.id] = serving.area
        }
        // SnoopSnitch/AIMSICD: brak sąsiednich stacji mimo dobrego sygnału (IMSI-catcher ukrywa listę sąsiadów, żeby Cię zatrzymać)
        val neighbors = cells.count { !it.registered }
        if (neighbors == 0 && serving.dbm > -95) {
            noNeighCount++
            if (noNeighCount == 5) alert(Ui.Level.WARN, "Brak sąsiednich stacji mimo sygnału ${serving.dbm} dBm od dłuższej chwili – fałszywe stacje często ukrywają sąsiadów.")
        } else noNeighCount = 0
        // brak szyfrowania na 2G to klasyczny objaw, ale Android nie udostępnia tej informacji bez roota

        lastServing = serving
    }
}

class CellActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var box: LinearLayout
    private lateinit var dyn: LinearLayout
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = Ui.screen(this, "Stacje bazowe", "Monitoruje komórki sieci, do których łączy się telefon, i szuka oznak fałszywych stacji (IMSI-catcherów). " +
            "Bez roota to heurystyka: alert to sygnał do obserwacji, nie dowód.")
        dyn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(dyn)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 1)
    }

    private val tick = object : Runnable { override fun run() { poll(); handler.postDelayed(this, 4000) } }
    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    @SuppressLint("MissingPermission")
    private fun poll() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val tm = getSystemService(TelephonyManager::class.java) ?: return
        try {
            tm.requestCellInfoUpdate(exec, object : TelephonyManager.CellInfoCallback() {
                override fun onCellInfo(list: MutableList<CellInfo>) {
                    val cells = list.mapNotNull { parse(it) }
                    synchronized(CellMonitor) { CellMonitor.analyze(cells) }
                    runOnUiThread { render() }
                }
            })
        } catch (e: Exception) {
            dyn.removeAllViews(); dyn.addView(Ui.caption(this, "Brak dostępu do danych sieci: ${e.message}"))
        }
    }

    private fun parse(ci: CellInfo): CellMonitor.Cell? = when (ci) {
        is CellInfoLte -> ci.cellIdentity.let { id ->
            CellMonitor.Cell("4G", id.mccString ?: "", id.mncString ?: "", id.tac, id.ci.toLong(), id.pci, id.earfcn, ci.cellSignalStrength.rsrp, ci.isRegistered)
        }
        is CellInfoNr -> (ci.cellIdentity as CellIdentityNr).let { id ->
            val s = ci.cellSignalStrength as CellSignalStrengthNr
            CellMonitor.Cell("5G", id.mccString ?: "", id.mncString ?: "", id.tac, id.nci, id.pci, id.nrarfcn, s.ssRsrp, ci.isRegistered)
        }
        is CellInfoWcdma -> ci.cellIdentity.let { id ->
            CellMonitor.Cell("3G", id.mccString ?: "", id.mncString ?: "", id.lac, id.cid.toLong(), id.psc, id.uarfcn, ci.cellSignalStrength.dbm, ci.isRegistered)
        }
        is CellInfoGsm -> ci.cellIdentity.let { id ->
            CellMonitor.Cell("2G", id.mccString ?: "", id.mncString ?: "", id.lac, id.cid.toLong(), id.bsic, id.arfcn, ci.cellSignalStrength.dbm, ci.isRegistered)
        }
        else -> null
    }

    private fun render() {
        dyn.removeAllViews()
        val cells = CellMonitor.current
        val serving = cells.filter { it.registered }
        if (cells.isEmpty()) { dyn.addView(Ui.caption(this, "Czekam na dane z modemu… (wymaga włączonej lokalizacji i karty SIM)")); return }

        dyn.addView(Ui.h2(this, "Obsługująca stacja"))
        serving.forEach { c ->
            dyn.addView(Ui.card(this).apply {
                addView(Ui.h2(this@CellActivity, "${c.gen} · ${c.op}").apply { setPadding(0, 0, 0, 0) })
                addView(Ui.mono(this@CellActivity,
                    "MCC-MNC  ${c.mcc}-${c.mnc}\nObszar   ${c.area}\nCell ID  ${c.id}\nPCI      ${c.pci}\nkanał    ${c.arfcn}\nsygnał   ${c.dbm} dBm\n" +
                        "widziana ${CellMonitor.history[c.key]?.count ?: 0}×"))
            })
        }

        val alerts = CellMonitor.alerts.takeLast(10).reversed()
        dyn.addView(Ui.h2(this, "Alerty"))
        dyn.addView(Ui.card(this).apply {
            if (alerts.isEmpty()) addView(Ui.check(this@CellActivity, Ui.Level.OK, "Brak podejrzanych zdarzeń", "Zostaw ekran otwarty, żeby zbierać historię."))
            alerts.forEach { addView(Ui.check(this@CellActivity, it.level, it.text, fmt.format(Date(it.time)))) }
        })

        val neigh = cells.filter { !it.registered }.sortedByDescending { it.dbm }
        dyn.addView(Ui.h2(this, "Sąsiednie stacje (${neigh.size})"))
        dyn.addView(Ui.card(this).apply {
            addView(Ui.mono(this@CellActivity, if (neigh.isEmpty()) "brak" else neigh.joinToString("\n") {
                "${it.gen}  PCI %-4d kan. %-6d %4d dBm".format(it.pci, it.arfcn, it.dbm)
            }))
        })
        dyn.addView(Ui.caption(this, "Znanych stacji w tej sesji: ${CellMonitor.history.size}"))
    }

    override fun onDestroy() { exec.shutdown(); super.onDestroy() }
}
