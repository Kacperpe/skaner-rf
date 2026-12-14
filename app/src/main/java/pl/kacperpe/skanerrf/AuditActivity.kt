package pl.kacperpe.skanerrf

import android.Manifest
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import java.security.KeyStore
import java.security.cert.X509Certificate
import kotlin.concurrent.thread

/** Audyt telefonu pod kątem stalkerware i przechwytywania ruchu. */
class AuditActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout

    data class Finding(val level: Ui.Level, val title: String, val detail: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = Ui.screen(this, "Audyt telefonu", "Szuka typowych śladów stalkerware i podsłuchu ruchu. Wynik to wskazówki, nie wyrok – sprawdź każdą pozycję.")
        box.addView(Ui.button(this, "Skanuj ponownie") { run() })
        box.addView(Ui.button(this, "Panel prywatności Androida", false) {
            try { startActivity(Intent("android.intent.action.REVIEW_PERMISSION_USAGE")) }
            catch (_: Exception) { startActivity(Intent(Settings.ACTION_PRIVACY_SETTINGS)) }
        })
        run()
    }

    private fun run() {
        while (box.childCount > 3) box.removeViewAt(3)
        box.addView(Ui.caption(this, "Analizuję…"))
        thread {
            val sys = systemChecks()
            val apps = appChecks()
            AuditResult.last = sys + apps.first
            runOnUiThread { show(sys, apps.first, apps.second) }
        }
    }

    private fun label(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    private fun isSystem(pkg: String): Boolean = try {
        (packageManager.getApplicationInfo(pkg, 0).flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
    } catch (_: Exception) { false }

    private fun componentsFromSetting(key: String): List<String> =
        (Settings.Secure.getString(contentResolver, key) ?: "").split(':').filter { it.isNotBlank() }
            .mapNotNull { ComponentName.unflattenFromString(it)?.packageName }.distinct()

    private val accessibilityPkgs by lazy { componentsFromSetting(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) }
    private val notifPkgs by lazy { componentsFromSetting("enabled_notification_listeners") }
    private val adminPkgs by lazy {
        (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).activeAdmins?.map { it.packageName }?.distinct() ?: emptyList()
    }

    private fun systemChecks(): List<Finding> {
        val f = mutableListOf<Finding>()

        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        f += if (km.isDeviceSecure) Finding(Ui.Level.OK, "Blokada ekranu włączona", "")
        else Finding(Ui.Level.BAD, "Brak blokady ekranu", "Każdy z fizycznym dostępem może zainstalować podsłuch w minutę.")

        val acc = accessibilityPkgs.filter { !isSystem(it) }
        f += if (acc.isEmpty()) Finding(Ui.Level.OK, "Brak zewnętrznych usług ułatwień dostępu", "")
        else Finding(Ui.Level.WARN, "Usługi ułatwień dostępu: ${acc.size}", acc.joinToString(", ") { label(it) } +
            "\nTo główna furtka stalkerware (czytanie ekranu, klawiatury). OK, jeśli znasz te apki (np. menedżer haseł).")

        val nl = notifPkgs.filter { !isSystem(it) }
        f += if (nl.isEmpty()) Finding(Ui.Level.OK, "Nikt obcy nie czyta powiadomień", "")
        else Finding(Ui.Level.WARN, "Dostęp do powiadomień: ${nl.size}", nl.joinToString(", ") { label(it) } + "\nTe apki widzą treść wiadomości z powiadomień.")

        val adm = adminPkgs.filter { !isSystem(it) }
        f += if (adm.isEmpty()) Finding(Ui.Level.OK, "Brak zewnętrznych administratorów urządzenia", "")
        else Finding(Ui.Level.WARN, "Administratorzy urządzenia: ${adm.size}", adm.joinToString(", ") { label(it) } + "\nUtrudniają odinstalowanie.")

        try {
            val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            val user = ks.aliases().toList().filter { it.startsWith("user:") }
            f += if (user.isEmpty()) Finding(Ui.Level.OK, "Brak certyfikatów CA dodanych przez użytkownika", "")
            else Finding(Ui.Level.BAD, "Dodatkowe certyfikaty CA: ${user.size}",
                user.joinToString("\n") { (ks.getCertificate(it) as? X509Certificate)?.subjectX500Principal?.name ?: it } +
                    "\nPozwalają podglądać ruch HTTPS (MITM). Usuń, jeśli ich nie znasz: Ustawienia → Bezpieczeństwo → Dane logowania.")
        } catch (_: Exception) { }

        val cm = getSystemService(ConnectivityManager::class.java)
        val vpn = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        f += if (!vpn) Finding(Ui.Level.OK, "Brak aktywnego VPN", "")
        else Finding(if (DnsLog.running) Ui.Level.INFO else Ui.Level.WARN, "Aktywny VPN",
            if (DnsLog.running) "To log DNS z tej apki." else "Cały ruch idzie przez apkę VPN. Upewnij się, że to Twoja.")

        val dev = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        val adb = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
        f += when {
            adb -> Finding(Ui.Level.WARN, "Debugowanie USB włączone", "Wyłącz, gdy nie programujesz – ułatwia dostęp przez kabel.")
            dev -> Finding(Ui.Level.INFO, "Opcje programisty włączone", "")
            else -> Finding(Ui.Level.OK, "Opcje programisty wyłączone", "")
        }
        return f
    }

    /** Zwraca (podejrzane apki, apki z dostępem do mikrofonu/kamery/lokalizacji). */
    private fun appChecks(): Pair<List<Finding>, List<String>> {
        val out = mutableListOf<Finding>()
        val sensitiveList = mutableListOf<String>()
        @Suppress("DEPRECATION")
        val pkgs: List<PackageInfo> = try { packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS) } catch (_: Exception) { emptyList() }
        val watch = mapOf(
            Manifest.permission.RECORD_AUDIO to "mikrofon", Manifest.permission.CAMERA to "kamera",
            Manifest.permission.ACCESS_BACKGROUND_LOCATION to "lokalizacja w tle", Manifest.permission.ACCESS_FINE_LOCATION to "lokalizacja",
            Manifest.permission.READ_SMS to "SMS", Manifest.permission.READ_CALL_LOG to "rejestr połączeń",
            Manifest.permission.READ_CONTACTS to "kontakty", "android.permission.PROCESS_OUTGOING_CALLS" to "połączenia",
        )
        for (p in pkgs) {
            val ai = p.applicationInfo ?: continue
            if (ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) continue
            if (p.packageName == packageName) continue
            val req = p.requestedPermissions ?: emptyArray()
            val flags = p.requestedPermissionsFlags ?: IntArray(0)
            val granted = req.indices.filter { i -> i < flags.size && flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 }.map { req[it] }
            val g = granted.mapNotNull { watch[it] }.distinct()
            val hidden = packageManager.getLaunchIntentForPackage(p.packageName) == null
            val installer = try { packageManager.getInstallSourceInfo(p.packageName).installingPackageName } catch (_: Exception) { null }
            val sideloaded = installer == null || installer !in setOf("com.android.vending", "com.sec.android.app.samsungapps", "com.huawei.appmarket", "com.amazon.venezia")
            val power = listOfNotNull(
                if (p.packageName in accessibilityPkgs) "ułatwienia dostępu" else null,
                if (p.packageName in notifPkgs) "powiadomienia" else null,
                if (p.packageName in adminPkgs) "administrator" else null,
            )
            val name = ai.loadLabel(packageManager).toString()
            val strong = g.count { it in setOf("mikrofon", "lokalizacja w tle", "SMS", "rejestr połączeń") } + power.size
            when {
                hidden && (strong >= 1 || power.isNotEmpty()) -> out += Finding(Ui.Level.BAD, "Ukryta apka z szerokim dostępem: $name",
                    "${p.packageName}\nBez ikony w menu · ${(g + power).joinToString(", ")}" + if (sideloaded) " · spoza sklepu" else "")
                sideloaded && strong >= 2 -> out += Finding(Ui.Level.WARN, "Apka spoza sklepu z wrażliwym dostępem: $name",
                    "${p.packageName}\n${(g + power).joinToString(", ")} · instalator: ${installer ?: "nieznany (APK)"}")
            }
            if (g.any { it in setOf("mikrofon", "kamera", "lokalizacja w tle") }) sensitiveList += "$name: ${g.filter { it in setOf("mikrofon", "kamera", "lokalizacja w tle") }.joinToString(", ")}"
        }
        if (out.isEmpty()) out += Finding(Ui.Level.OK, "Nie znaleziono podejrzanych apek", "Sprawdzono ${pkgs.size} pakietów.")
        return out to sensitiveList.sorted()
    }

    private fun show(sys: List<Finding>, apps: List<Finding>, sensitive: List<String>) {
        while (box.childCount > 3) box.removeViewAt(3)
        val bad = (sys + apps).count { it.level == Ui.Level.BAD }
        val warn = (sys + apps).count { it.level == Ui.Level.WARN }
        box.addView(Ui.card(this, if (bad > 0) android.graphics.Color.parseColor("#3A1E28") else Ui.SURFACE).apply {
            addView(Ui.h2(this@AuditActivity, when {
                bad > 0 -> "Znaleziono $bad poważne sygnały"
                warn > 0 -> "$warn rzeczy do sprawdzenia"
                else -> "Wszystko wygląda dobrze"
            }).apply { setPadding(0, 0, 0, 0) })
        })
        box.addView(Ui.h2(this, "System"))
        box.addView(Ui.card(this).apply { sys.forEach { addView(Ui.check(this@AuditActivity, it.level, it.title, it.detail)) } })
        box.addView(Ui.h2(this, "Aplikacje"))
        box.addView(Ui.card(this).apply { apps.forEach { addView(Ui.check(this@AuditActivity, it.level, it.title, it.detail)) } })
        box.addView(Ui.h2(this, "Dostęp do mikrofonu, kamery, lokalizacji w tle"))
        box.addView(Ui.card(this).apply {
            addView(Ui.caption(this@AuditActivity, if (sensitive.isEmpty()) "Brak zewnętrznych apek z tymi uprawnieniami." else sensitive.joinToString("\n")))
        })
    }
}

object AuditResult {
    @Volatile var last: List<AuditActivity.Finding> = emptyList()
}
