package pl.kacperpe.skanerrf

import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.MifareClassic
import android.nfc.tech.MifareUltralight
import android.nfc.tech.Ndef
import android.nfc.tech.NfcA
import android.nfc.tech.NfcB
import android.nfc.tech.NfcF
import android.nfc.tech.NfcV
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NfcActivity : AppCompatActivity() {

    private var nfc: NfcAdapter? = null
    private lateinit var state: TextView
    private lateinit var list: LinearLayout
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "NFC", "Przyłóż kartę, brelok, naklejkę lub tag do tyłu telefonu. Apka pokazuje, co dany chip ujawnia każdemu czytnikowi. Danych kart płatniczych nie odczytuje.")
        state = Ui.body(this)
        box.addView(Ui.card(this).apply { addView(state) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(list)
        nfc = NfcAdapter.getDefaultAdapter(this)
        state.text = when {
            nfc == null -> "Ten telefon nie ma NFC."
            nfc?.isEnabled != true -> "NFC jest wyłączone – włącz je w szybkich ustawieniach."
            else -> "Czekam na tag…"
        }
    }

    override fun onResume() {
        super.onResume()
        nfc?.enableReaderMode(this, { tag -> runOnUiThread { show(tag) } },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V, null)
    }

    override fun onPause() { super.onPause(); nfc?.disableReaderMode(this) }

    private fun show(tag: Tag) {
        val lines = mutableListOf<String>()
        val uid = tag.id.hex(":")
        lines += "UID: $uid (${tag.id.size} B)" + if (tag.id.size == 4 && (tag.id[0].toInt() and 0xFF) == 0x08) " – losowy UID" else ""
        lines += "Technologie: " + tag.techList.joinToString(", ") { it.substringAfterLast('.') }
        var kind = "Tag NFC"

        NfcA.get(tag)?.let { a ->
            lines += "NFC-A: ATQA ${a.atqa.hex()} · SAK 0x%02X".format(a.sak.toInt() and 0xFF)
        }
        NfcB.get(tag)?.let { b -> lines += "NFC-B: dane aplikacji ${b.applicationData.hex()} · protokół ${b.protocolInfo.hex()}" }
        NfcF.get(tag)?.let { f -> lines += "FeliCa: producent ${f.manufacturer.hex()} · kod systemu ${f.systemCode.hex()}"; kind = "FeliCa" }
        NfcV.get(tag)?.let { v -> lines += "NFC-V (ISO 15693): DSFID 0x%02X · flagi 0x%02X".format(v.dsfId.toInt() and 0xFF, v.responseFlags.toInt() and 0xFF); kind = "ISO 15693 (np. biblioteka, narty)" }
        MifareClassic.get(tag)?.let { m ->
            val t = when (m.type) { MifareClassic.TYPE_CLASSIC -> "Classic"; MifareClassic.TYPE_PLUS -> "Plus"; MifareClassic.TYPE_PRO -> "Pro"; else -> "?" }
            lines += "MIFARE $t · ${m.size} B · sektorów ${m.sectorCount}"
            lines += "Uwaga: MIFARE Classic ma złamane szyfrowanie – karty z nim łatwo skopiować."
            kind = "MIFARE Classic (karty dostępu, stare karty miejskie)"
        }
        MifareUltralight.get(tag)?.let { u ->
            lines += "MIFARE Ultralight " + when (u.type) { MifareUltralight.TYPE_ULTRALIGHT -> ""; MifareUltralight.TYPE_ULTRALIGHT_C -> "C"; else -> "(lub NTAG)" }
            kind = "Ultralight / NTAG (naklejki, bilety)"
        }
        IsoDep.get(tag)?.let { d ->
            lines += "ISO 14443-4: maks. ramka ${d.maxTransceiveLength} B" +
                (d.historicalBytes?.let { " · historical ${it.hex()}" } ?: "") + (d.hiLayerResponse?.let { " · HLR ${it.hex()}" } ?: "")
            if (kind == "Tag NFC") kind = "Karta procesorowa (płatnicza, legitymacja, dowód, karta miejska)"
        }
        Ndef.get(tag)?.let { n ->
            lines += "NDEF: ${n.type.substringAfterLast('.')} · ${n.maxSize} B · " + if (n.isWritable) "zapisywalny" else "tylko odczyt"
            n.cachedNdefMessage?.records?.forEach { r -> lines += "  • " + record(r) }
            if (n.isWritable) lines += "Wskazówka: zapisywalny tag ktoś może nadpisać (np. podmienić link). Zablokuj go, jeśli wisi publicznie."
        }

        state.text = "Ostatni odczyt: ${fmt.format(Date())}"
        list.addView(Ui.card(this).apply {
            addView(Ui.h2(this@NfcActivity, kind).apply { setPadding(0, 0, 0, dp(4)) })
            addView(Ui.mono(this@NfcActivity, lines.joinToString("\n")))
        }, 0)
    }

    private fun record(r: NdefRecord): String {
        val type = String(r.type)
        return when {
            r.tnf == NdefRecord.TNF_WELL_KNOWN && type == "U" -> "Link: ${r.toUri()}"
            r.tnf == NdefRecord.TNF_WELL_KNOWN && type == "T" -> {
                val p = r.payload; val langLen = p[0].toInt() and 0x3F
                "Tekst: " + String(p, 1 + langLen, p.size - 1 - langLen, if (p[0].toInt() and 0x80 != 0) Charsets.UTF_16 else Charsets.UTF_8)
            }
            r.tnf == NdefRecord.TNF_MIME_MEDIA -> "MIME $type: " + (r.payload.printable() ?: r.payload.hex(" ").take(120))
            r.tnf == NdefRecord.TNF_EXTERNAL_TYPE -> "Zewn. $type: " + (r.payload.printable() ?: r.payload.hex(" ").take(120))
            else -> "TNF ${r.tnf} $type: ${r.payload.hex(" ").take(120)}"
        }
    }
}
