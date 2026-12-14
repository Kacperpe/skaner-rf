package pl.kacperpe.skanerrf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import kotlin.concurrent.thread

class MapActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var info: TextView
    private var mode = 0 // 0 = bieżąca sesja, 1 = cała historia
    private val icons = HashMap<Int, BitmapDrawable>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().userAgentValue = packageName
        Configuration.getInstance().osmdroidBasePath = cacheDir
        Configuration.getInstance().osmdroidTileCache = cacheDir.resolve("tiles")

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnMode = com.google.android.material.button.MaterialButton(this).apply { text = "Bieżąca sesja" }
        btnMode.setOnClickListener {
            mode = 1 - mode
            btnMode.text = if (mode == 0) "Bieżąca sesja" else "Cała historia"
            load()
        }
        row.addView(btnMode)
        info = TextView(this).apply { textSize = 12f; setPadding(dp(8), 0, 0, 0) }
        row.addView(info)
        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(16.0)
        }
        col.addView(row)
        col.addView(map, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        col.addView(TextView(this).apply {
            text = "🟢 Wi-Fi  🔵 BLE  🟣 tracker  🟠 obserwowane  ⚫ Ty · pozycja = miejsce najsilniejszego sygnału · © OpenStreetMap"
            textSize = 11f; setPadding(dp(8), dp(4), dp(8), dp(4))
        })
        col.fitsSystemWindows = false
        Ui.screen(this, "Mapa", scroll = false).addView(col, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        load()
    }

    override fun onResume() { super.onResume(); map.onResume() }
    override fun onPause() { super.onPause(); map.onPause() }

    private fun dot(color: Int): BitmapDrawable = icons.getOrPut(color) {
        val s = dp(14)
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE; c.drawCircle(s / 2f, s / 2f, s / 2f, p)
        p.color = color; c.drawCircle(s / 2f, s / 2f, s / 2f - dp(2), p)
        BitmapDrawable(resources, b)
    }

    private data class Pt(val title: String, val sub: String, val lat: Double, val lon: Double, val color: Int)

    private fun load() {
        thread {
            val pts = ArrayList<Pt>()
            if (mode == 0) {
                for (d in Store.devices.values) {
                    val la = d.lat ?: continue; val lo = d.lon ?: continue
                    pts += Pt(d.name.ifBlank { d.mac }, "${d.type} ${d.mac} ${d.vendor}\nmax ${d.bestRssi} dBm ${d.extra}", la, lo, colorFor(d.type, d.tracker, d.match))
                }
            } else {
                for (r in HistoryDb.get(this).devices("", 1500, onlyWithPosition = true)) {
                    pts += Pt(r.name.ifBlank { r.mac }, "${r.type} ${r.mac} ${r.vendor}\nmax ${r.bestRssi} dBm · sesji ${r.sessions}", r.lat!!, r.lon!!, colorFor(r.type, r.tracker, null))
                }
            }
            runOnUiThread { show(pts) }
        }
    }

    private fun colorFor(type: String, tracker: String?, match: String?) = when {
        match != null -> Color.rgb(255, 152, 0)
        tracker != null -> Color.rgb(156, 39, 176)
        type == "WIFI" -> Color.rgb(76, 175, 80)
        else -> Color.rgb(33, 150, 243)
    }

    private fun show(pts: List<Pt>) {
        map.overlays.clear()
        for (p in pts) {
            map.overlays += Marker(map).apply {
                position = GeoPoint(p.lat, p.lon)
                title = p.title
                snippet = p.sub
                icon = dot(p.color)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            }
        }
        val me = Store.lat?.let { GeoPoint(it, Store.lon!!) }
        if (me != null) map.overlays += Marker(map).apply {
            position = me; title = "Ty"; icon = dot(Color.BLACK); setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        }
        info.text = "Punktów: ${pts.size}" + if (pts.isEmpty()) " (urządzenia dostają pozycję, gdy działa GPS)" else ""
        val center = me ?: pts.firstOrNull()?.let { GeoPoint(it.lat, it.lon) } ?: GeoPoint(52.2297, 21.0122)
        map.controller.setCenter(center)
        map.invalidate()
    }
}
