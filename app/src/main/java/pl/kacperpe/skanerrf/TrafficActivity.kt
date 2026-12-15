package pl.kacperpe.skanerrf

import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Podgląd ruchu TWOJEGO telefonu – jak Wireshark/PCAPdroid. Nie pokazuje innych urządzeń w sieci. */
class TrafficActivity : AppCompatActivity() {

    private val PCAPDROID = "com.emanuelef.remote_capture"
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var capBtn: MaterialButton
    private lateinit var capStatus: android.widget.TextView
    private val flowAdapter = TwoLineAdapter()
    private val fmtHost = { f: CaptureLog.Flow -> f.host.ifBlank { CaptureLog.dnsNames[f.dst] ?: f.dst } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Pełny ruch (jak Wireshark)", "Ruch TWOJEGO telefonu – które aplikacje z jakimi serwerami gadają, aż po pełne pakiety do Wiresharka. " +
            "Nie pokazuje innych urządzeń w sieci (to byłoby przechwytywanie cudzej komunikacji).")

        // ---- silnik w apce (beta) ----
        box.addView(Ui.h2(this, "Przechwytywanie w apce (beta)"))
        box.addView(Ui.card(this).apply {
            addView(Ui.caption(this@TrafficActivity, "Własny silnik VPN: łapie cały ruch IPv4 telefonu, wyciąga nazwy hostów z TLS (SNI) i zapisuje .pcap. Działa też, gdy masz Prywatny DNS. Beta – jak coś nie działa, wyłącz."))
            capStatus = Ui.body(this@TrafficActivity, "")
            addView(capStatus)
            capBtn = Ui.button(this@TrafficActivity, "Start", true) { toggleCapture() }
            capBtn.layoutParams = fw(); addView(capBtn)
            val row = LinearLayout(this@TrafficActivity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Ui.button(this@TrafficActivity, "Eksport .pcap", false) { exportCapture() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(5) })
            row.addView(Ui.button(this@TrafficActivity, "Wyczyść", false) { CaptureLog.clear() }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(5) })
            row.layoutParams = fw(); addView(row)
        })
        box.addView(RecyclerView(this).apply { layoutManager = LinearLayoutManager(this@TrafficActivity); adapter = flowAdapter; isNestedScrollingEnabled = false },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(360)))

        // ---- alternatywy ----
        box.addView(Ui.h2(this, "Sprawdzone narzędzia"))
        box.addView(Ui.card(this).apply {
            addView(Ui.check(this@TrafficActivity, Ui.Level.OK, "Log DNS", "Lżejszy podgląd domen (działa, gdy DNS idzie portem 53)."))
            addView(Ui.button(this@TrafficActivity, "Otwórz log DNS", false) { startActivity(Intent(this@TrafficActivity, DnsActivity::class.java)) }.apply { layoutParams = fw() })
            addView(Ui.check(this@TrafficActivity, Ui.Level.INFO, "PCAPdroid", "Dojrzała, otwartoźródłowa apka z natywnym stosem – najbardziej niezawodna. Wireshark umie się z nią łączyć zdalnie."))
            addView(Ui.button(this@TrafficActivity, if (isInstalled(PCAPDROID)) "Otwórz PCAPdroid" else "Zainstaluj PCAPdroid", false) {
                if (isInstalled(PCAPDROID)) packageManager.getLaunchIntentForPackage(PCAPDROID)?.let { startActivity(it) }
                else try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PCAPDROID"))) } catch (_: Exception) {}
            }.apply { layoutParams = fw() })
        })

        // ---- root tcpdump ----
        box.addView(Ui.h2(this, "Z rootem – tcpdump"))
        val rootCard = Ui.card(this).apply { addView(Ui.caption(this@TrafficActivity, "Sprawdzam root i tcpdump…")) }
        box.addView(rootCard)
        thread {
            val rooted = RootUtil.isRooted()
            val hasTcpdump = rooted && RootUtil.run(listOf("which tcpdump || ls /system/bin/tcpdump /system/xbin/tcpdump 2>/dev/null")).let { it.first && it.second.contains("tcpdump") }
            runOnUiThread {
                rootCard.removeAllViews()
                when {
                    !rooted -> rootCard.addView(Ui.check(this, Ui.Level.INFO, "Brak roota", "Użyj silnika w apce albo PCAPdroid."))
                    !hasTcpdump -> rootCard.addView(Ui.check(this, Ui.Level.WARN, "Root jest, brak tcpdump", "Doinstaluj moduł tcpdump (Magisk)."))
                    else -> {
                        rootCard.addView(Ui.check(this, Ui.Level.OK, "Root + tcpdump", "Pełne pakiety interfejsu do .pcap."))
                        rootCard.addView(Ui.button(this, "Nagraj 30 s", true) { tcpdump(30) }.apply { layoutParams = fw() })
                    }
                }
            }
        }
    }

    private val tick = object : Runnable { override fun run() { renderFlows(); handler.postDelayed(this, 1500) } }
    override fun onResume() { super.onResume(); handler.post(tick) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(tick) }

    private fun renderFlows() {
        capBtn.text = if (CaptureLog.running) "Stop" else "Start"
        capBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(if (CaptureLog.running) Ui.SURFACE2 else Ui.ACCENT)
        capStatus.text = if (CaptureLog.running)
            "Nagrywa · pakietów ${CaptureLog.packets} · ${CaptureLog.bytes / 1024} KB · połączeń ${CaptureLog.flows.size}"
        else if (CaptureLog.flows.isEmpty()) "Zatrzymane" else "Zatrzymane · połączeń ${CaptureLog.flows.size}"
        flowAdapter.items = CaptureLog.flows.values.sortedByDescending { it.last }.take(60).map { f ->
            val host = fmtHost(f)
            TwoLineAdapter.Item("${f.proto} · $host", "${f.app} · ${f.dst}:${f.port} · ↑${f.up / 1024}KB ↓${f.down / 1024}KB",
                highlight = host.let { h -> listOf("doubleclick", "google-analytics", "googlesyndication", "facebook.com/tr", "adnxs", "criteo", "appsflyer").any { h.contains(it) } })
        }
    }

    private fun toggleCapture() {
        if (CaptureLog.running) {
            startService(Intent(this, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_STOP))
            CaptureLog.running = false
            return
        }
        val prep = VpnService.prepare(this)
        if (prep != null) startActivityForResult(prep, 9) else onActivityResult(9, RESULT_OK, null)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 9 && resultCode == RESULT_OK) {
            CaptureLog.clear()
            startService(Intent(this, CaptureVpnService::class.java))
        }
    }

    private fun exportCapture() {
        val name = "ruch_" + stamp() + ".pcap"
        val data = CaptureLog.pcapBytes()
        if (data.size <= 24) { toast("Najpierw nagraj trochę ruchu"); return }
        Downloads.save(this, name, "application/vnd.tcpdump.pcap", data)?.let { toast("Zapisano $name w Pobranych") } ?: toast("Błąd zapisu")
    }

    private fun tcpdump(seconds: Int) {
        val out = File(filesDir, "capture.pcap"); out.delete()
        val d = MaterialAlertDialogBuilder(this).setTitle("Nagrywanie ${seconds}s…").setCancelable(false).show()
        thread {
            RootUtil.run(listOf("tcpdump -i any -s 0 -w ${out.absolutePath} >/dev/null 2>&1 &", "P=\$!", "sleep $seconds", "kill \$P", "sleep 1", "chmod 644 ${out.absolutePath}"))
            val ok = out.exists() && out.length() > 24
            val name = if (ok) ("ruch_" + stamp() + ".pcap").also { Downloads.save(this, it, "application/vnd.tcpdump.pcap", out.readBytes()) } else null
            runOnUiThread {
                d.dismiss()
                MaterialAlertDialogBuilder(this).setTitle(if (ok) "Zapisano" else "Nie udało się")
                    .setMessage(if (ok) "$name jest w Pobranych. Otwórz w Wiresharku." else "tcpdump nic nie zapisał.").setPositiveButton("OK", null).show()
            }
        }
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    private fun isInstalled(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
    private fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()
    private fun fw() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
}
