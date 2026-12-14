package pl.kacperpe.skanerrf

import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Wykrywa, kiedy cokolwiek na telefonie używa mikrofonu albo kamery – obrona przed podsłuchem. */
class MicCamActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var am: AudioManager
    private lateinit var cm: CameraManager
    private lateinit var micCard: LinearLayout
    private lateinit var camCard: LinearLayout
    private lateinit var logCard: LinearLayout
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private data class Ev(val time: Long, val text: String, val level: Ui.Level)
    private val log = ArrayList<Ev>()
    private val camerasInUse = HashSet<String>()
    @Volatile private var camPackage: String? = null

    private fun addLog(level: Ui.Level, text: String) {
        if (log.lastOrNull()?.text == text) return
        log += Ev(System.currentTimeMillis(), text, level)
        if (log.size > 100) log.removeAt(0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = Ui.screen(this, "Mikrofon i kamera", "Pokazuje na żywo, kiedy coś na telefonie nagrywa dźwięk albo używa aparatu. " +
            "Jeśli zapala się, gdy nic sam nie robisz, to sygnał ostrzegawczy. Nie podsłuchuje – tylko wykrywa użycie.")
        micCard = Ui.card(this); box.addView(Ui.h2(this, "Mikrofon")); box.addView(micCard)
        camCard = Ui.card(this); box.addView(Ui.h2(this, "Kamera")); box.addView(camCard)
        box.addView(Ui.caption(this, "Android ${if (Build.VERSION.SDK_INT >= 34) "pokazuje nazwę aplikacji używającej kamery" else "na tej wersji nie podaje nazwy aplikacji – zobaczysz sam fakt użycia"}."))
        box.addView(Ui.h2(this, "Historia"))
        logCard = Ui.card(this); box.addView(logCard)
        am = getSystemService(AudioManager::class.java)
        cm = getSystemService(CameraManager::class.java)
    }

    private val audioCb = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            runOnUiThread { renderMic(configs) }
        }
    }

    private val camCb = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) { camerasInUse.remove(cameraId); runOnUiThread { renderCam() } }
        override fun onCameraUnavailable(cameraId: String) { camerasInUse.add(cameraId); runOnUiThread { renderCam() } }
        // Android 14+: nazwa aplikacji (na starszych te metody po prostu nie są wywoływane)
        override fun onCameraOpened(cameraId: String, packageId: String) { camPackage = packageId; camerasInUse.add(cameraId); runOnUiThread { renderCam() } }
        override fun onCameraClosed(cameraId: String) { camPackage = null; camerasInUse.remove(cameraId); runOnUiThread { renderCam() } }
    }

    override fun onResume() {
        super.onResume()
        am.registerAudioRecordingCallback(audioCb, handler)
        cm.registerAvailabilityCallback(camCb, handler)
        renderMic(am.activeRecordingConfigurations)
        renderCam()
    }

    override fun onPause() {
        super.onPause()
        try { am.unregisterAudioRecordingCallback(audioCb) } catch (_: Exception) {}
        try { cm.unregisterAvailabilityCallback(camCb) } catch (_: Exception) {}
    }

    private fun sourceName(s: Int): String = when (s) {
        MediaRecorder.AudioSource.MIC -> "mikrofon"
        MediaRecorder.AudioSource.VOICE_CALL -> "rozmowa telefoniczna"
        MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "połączenie VoIP"
        MediaRecorder.AudioSource.CAMCORDER -> "nagrywanie wideo"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "rozpoznawanie mowy / asystent"
        MediaRecorder.AudioSource.UNPROCESSED -> "surowy mikrofon"
        MediaRecorder.AudioSource.VOICE_PERFORMANCE -> "nagrywanie (performance)"
        else -> "źródło $s"
    }

    private fun renderMic(configs: List<AudioRecordingConfiguration>) {
        micCard.removeAllViews()
        if (configs.isEmpty()) {
            micCard.addView(Ui.check(this, Ui.Level.OK, "Mikrofon nieużywany", "Nic teraz nie nagrywa dźwięku."))
        } else {
            val sources = configs.map { sourceName(it.clientAudioSource) }
            micCard.addView(Ui.check(this, Ui.Level.BAD, "Mikrofon W UŻYCIU (${configs.size})", "Źródła: ${sources.joinToString(", ")}"))
            addLog(Ui.Level.WARN, "Mikrofon: " + sources.joinToString(", "))
            renderLog()
        }
    }

    private fun renderCam() {
        camCard.removeAllViews()
        if (camerasInUse.isEmpty()) {
            camCard.addView(Ui.check(this, Ui.Level.OK, "Kamera nieużywana", "Żaden aparat nie jest teraz otwarty."))
        } else {
            camCard.addView(Ui.check(this, Ui.Level.BAD, "Kamera W UŻYCIU",
                "Aparat(y): ${camerasInUse.joinToString(", ")}" + (camPackage?.let { "\nAplikacja: $it" } ?: "")))
            addLog(Ui.Level.WARN, "Kamera w użyciu" + (camPackage?.let { " – $it" } ?: ""))
            renderLog()
        }
    }

    private fun renderLog() {
        logCard.removeAllViews()
        if (log.isEmpty()) { logCard.addView(Ui.caption(this, "Zdarzenia pojawią się, gdy coś sięgnie po mikrofon lub kamerę.")); return }
        log.takeLast(20).reversed().forEach { logCard.addView(Ui.check(this, it.level, it.text, fmt.format(Date(it.time)))) }
    }
}
