package pl.kacperpe.skanerrf

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/** Strażnik w tle: ostrzega, gdy mikrofon albo kamera włączą się, gdy nie korzystasz z telefonu. */
class GuardService : Service() {

    companion object {
        const val CH = "guard"
        const val CH_ALERT = "guard_alert"
        const val NID = 42
        @Volatile var running = false

        fun isOn(ctx: Context) = ctx.getSharedPreferences("skaner", MODE_PRIVATE).getBoolean("guard", false)

        fun setOn(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences("skaner", MODE_PRIVATE).edit().putBoolean("guard", on).apply()
            val i = Intent(ctx, GuardService::class.java)
            if (on) androidx.core.content.ContextCompat.startForegroundService(ctx, i) else ctx.stopService(i)
        }
    }

    private lateinit var am: AudioManager
    private lateinit var cm: CameraManager
    private lateinit var pm: PowerManager
    private val handler = Handler(Looper.getMainLooper())
    private val camsInUse = HashSet<String>()
    private var micActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_STICKY
        createChannels()
        startFg()
        running = true
        am = getSystemService(AudioManager::class.java)
        cm = getSystemService(CameraManager::class.java)
        pm = getSystemService(POWER_SERVICE) as PowerManager
        am.registerAudioRecordingCallback(audioCb, handler)
        cm.registerAvailabilityCallback(camCb, handler)
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        try { am.unregisterAudioRecordingCallback(audioCb) } catch (_: Exception) {}
        try { cm.unregisterAvailabilityCallback(camCb) } catch (_: Exception) {}
        super.onDestroy()
    }

    private val audioCb = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            val active = configs.isNotEmpty()
            if (active && !micActive && !pm.isInteractive) {
                val src = configs.map { srcName(it.clientAudioSource) }.distinct().joinToString(", ")
                alert("Mikrofon włączył się przy wygaszonym ekranie", "Coś nagrywa dźwięk ($src), choć nie korzystasz z telefonu. Sprawdź, co jest otwarte.")
            }
            micActive = active
        }
    }

    private val camCb = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(cameraId: String) {
            val wasEmpty = camsInUse.isEmpty()
            camsInUse.add(cameraId)
            if (wasEmpty && !pm.isInteractive)
                alert("Kamera włączyła się przy wygaszonym ekranie", "Aparat został otwarty, choć nie korzystasz z telefonu. Sprawdź, co jest otwarte.")
        }
        override fun onCameraAvailable(cameraId: String) { camsInUse.remove(cameraId) }
    }

    private fun srcName(s: Int) = when (s) {
        MediaRecorder.AudioSource.VOICE_CALL, MediaRecorder.AudioSource.VOICE_COMMUNICATION -> "rozmowa"
        MediaRecorder.AudioSource.CAMCORDER -> "wideo"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "asystent"
        else -> "mikrofon"
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Strażnik", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Alerty strażnika", NotificationManager.IMPORTANCE_HIGH))
    }

    private fun startFg() {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("Strażnik mikrofonu i kamery aktywny")
            .setContentText("Ostrzegę, gdy coś włączy je przy wygaszonym ekranie.")
            .setOngoing(true).setContentIntent(pi).build()
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NID, n)
    }

    private fun alert(title: String, text: String) {
        val pi = PendingIntent.getActivity(this, 1, Intent(this, MicCamActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setContentIntent(pi).build()
        getSystemService(NotificationManager::class.java).notify((System.currentTimeMillis() and 0xFFFF).toInt(), n)
    }
}
