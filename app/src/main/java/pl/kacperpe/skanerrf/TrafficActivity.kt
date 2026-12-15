package pl.kacperpe.skanerrf

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Podgląd ruchu TWOJEGO telefonu – jak Wireshark/PCAPdroid. Pełne pakiety przez root (tcpdump) albo przez PCAPdroid. */
class TrafficActivity : AppCompatActivity() {

    private lateinit var dyn: LinearLayout
    private val PCAPDROID = "com.emanuelef.remote_capture"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dyn = Ui.screen(this, "Pełny ruch (jak Wireshark)", "Pokazuje ruch TWOJEGO telefonu – które aplikacje z jakimi serwerami gadają, aż do pełnych pakietów do Wiresharka. " +
            "Podgląd cudzych urządzeń w sieci to przechwytywanie komunikacji i tego tu nie ma.")

        dyn.addView(Ui.h2(this, "Bez roota"))
        dyn.addView(Ui.card(this).apply {
            addView(Ui.check(this@TrafficActivity, Ui.Level.OK, "Log DNS w tej apce", "Pokazuje domeny i aplikacje bez roota (lokalny VPN). Eksport do .pcap otworzysz w Wiresharku."))
            addView(Ui.button(this@TrafficActivity, "Otwórz log DNS", false) { startActivity(Intent(this@TrafficActivity, DnsActivity::class.java)) }.apply { layoutParams = fw() })
            addView(Ui.check(this@TrafficActivity, Ui.Level.INFO, "PCAPdroid – pełne pakiety bez roota", "Otwartoźródłowa apka: przechwytuje cały ruch telefonu z nazwami hostów (SNI). Wireshark potrafi nawet łączyć się z nią zdalnie."))
            addView(Ui.button(this@TrafficActivity, if (isInstalled(PCAPDROID)) "Otwórz PCAPdroid" else "Zainstaluj PCAPdroid", false) {
                if (isInstalled(PCAPDROID)) packageManager.getLaunchIntentForPackage(PCAPDROID)?.let { startActivity(it) }
                else try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PCAPDROID"))) } catch (_: Exception) {}
            }.apply { layoutParams = fw() })
        })

        dyn.addView(Ui.h2(this, "Z rootem – prawdziwy tcpdump"))
        val rootCard = Ui.card(this).apply { addView(Ui.caption(this@TrafficActivity, "Sprawdzam roota i tcpdump…")) }
        dyn.addView(rootCard)
        thread {
            val rooted = RootUtil.isRooted()
            val hasTcpdump = rooted && RootUtil.run(listOf("which tcpdump || ls /system/bin/tcpdump /system/xbin/tcpdump")).let { it.first && it.second.contains("tcpdump") }
            runOnUiThread {
                rootCard.removeAllViews()
                when {
                    !rooted -> rootCard.addView(Ui.check(this, Ui.Level.INFO, "Brak roota", "Pełne przechwytywanie interfejsu wymaga roota. Bez niego użyj PCAPdroid wyżej."))
                    !hasTcpdump -> {
                        rootCard.addView(Ui.check(this, Ui.Level.WARN, "Root jest, brak tcpdump", "Doinstaluj tcpdump (moduł Magisk albo binarkę w /system/bin). Potem wróć tutaj."))
                    }
                    else -> {
                        rootCard.addView(Ui.check(this, Ui.Level.OK, "Root + tcpdump gotowe", "Nagram pełny ruch interfejsu do pliku .pcap i zapiszę w Pobranych."))
                        rootCard.addView(Ui.button(this, "Nagraj 30 s pełnego ruchu", true) { capture(30) }.apply { layoutParams = fw() })
                        rootCard.addView(Ui.button(this, "Nagraj 2 min", false) { capture(120) }.apply { layoutParams = fw() })
                    }
                }
            }
        }

        dyn.addView(Ui.caption(this, "Plik .pcap otwierasz w Wiresharku na komputerze. HTTPS zobaczysz tylko jako metadane (host, rozmiar) – treść jest zaszyfrowana, i tak ma być."))
    }

    private lateinit var progress: TextView

    private fun capture(seconds: Int) {
        val out = File(filesDir, "capture.pcap")
        out.delete()
        val dialog = MaterialAlertDialogBuilder(this).setTitle("Nagrywanie ${seconds}s…").setMessage("Trwa przechwytywanie ruchu.").setCancelable(false).show()
        thread {
            RootUtil.run(listOf(
                "tcpdump -i any -s 0 -w ${out.absolutePath} > /dev/null 2>&1 &",
                "TPID=\$!",
                "sleep $seconds",
                "kill \$TPID",
                "sleep 1",
                "chmod 644 ${out.absolutePath}",
            ))
            val uri = if (out.exists() && out.length() > 24) {
                val name = "ruch_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".pcap"
                Downloads.save(this, name, "application/vnd.tcpdump.pcap", out.readBytes())?.let { name }
            } else null
            runOnUiThread {
                dialog.dismiss()
                MaterialAlertDialogBuilder(this).setTitle(if (uri != null) "Zapisano" else "Nie udało się")
                    .setMessage(if (uri != null) "Plik $uri jest w Pobranych (${out.length() / 1024} KB). Otwórz go w Wiresharku." else "tcpdump nic nie zapisał. Sprawdź, czy root działa i czy tcpdump ma uprawnienia.")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun isInstalled(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
    private fun fw() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
}
