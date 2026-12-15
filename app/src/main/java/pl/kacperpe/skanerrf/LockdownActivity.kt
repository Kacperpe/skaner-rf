package pl.kacperpe.skanerrf

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity

/** Szybka blokada awaryjna + wprowadzenie do systemowego trybu Lockdown. */
class LockdownActivity : AppCompatActivity() {

    private lateinit var dpm: DevicePolicyManager
    private lateinit var admin: ComponentName
    private lateinit var dyn: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        admin = ComponentName(this, AdminReceiver::class.java)
        dyn = Ui.screen(this, "Blokada awaryjna", "Tryb Lockdown to szybka blokada telefonu, która wyłącza odblokowanie odciskiem i twarzą oraz ukrywa powiadomienia – do następnego PIN-u. " +
            "Chroni, gdy ktoś mógłby Ci przyłożyć telefon do palca albo twarzy (tłum, kontrola, oddajesz telefon z ręki).")
        render()
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        while (dyn.childCount > 1) dyn.removeViewAt(1)

        // ---- systemowy Lockdown (pełny) ----
        dyn.addView(Ui.h2(this, "Pełny Lockdown (systemowy)"))
        dyn.addView(Ui.card(this).apply {
            addView(Ui.check(this@LockdownActivity, Ui.Level.OK, "Jak go uruchomić", "Przytrzymaj przycisk zasilania i w menu wybierz „Blokada”. Wtedy do PIN-u nie zadziała biometria, a powiadomienia znikną."))
            addView(Ui.check(this@LockdownActivity, Ui.Level.INFO, "Najpierw włącz opcję w ustawieniach", "Ekran blokady → „Pokaż opcję blokady / Lockdown”. Potem pojawia się w menu zasilania."))
            addView(Ui.button(this@LockdownActivity, "Ustawienia ekranu blokady", false) {
                try { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }.apply { layoutParams = fw() })
            addView(Ui.caption(this@LockdownActivity, "To jedyny tryb, który naprawdę wyłącza biometrię. Żadna apka nie może go odpalić za Ciebie – Android na to nie pozwala."))
        })

        // ---- szybka blokada z apki ----
        val active = dpm.isAdminActive(admin)
        dyn.addView(Ui.h2(this, "Szybka blokada z apki"))
        dyn.addView(Ui.card(this).apply {
            addView(Ui.caption(this@LockdownActivity, "Apka może natychmiast zablokować ekran jednym przyciskiem (odcisk nadal działa – to nie zastępuje pełnego Lockdown, tylko daje szybkie zaryglowanie)."))
            if (!active) {
                addView(Ui.check(this@LockdownActivity, Ui.Level.WARN, "Funkcja wyłączona", "Włącz uprawnienie administratora, żeby apka mogła blokować ekran. Wyłączysz je w każdej chwili."))
                addView(Ui.button(this@LockdownActivity, "Włącz szybką blokadę", true) {
                    val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Pozwala Skaner RF natychmiast zablokować ekran (blokada awaryjna).")
                    startActivity(i)
                }.apply { layoutParams = fw() })
            } else {
                addView(Ui.check(this@LockdownActivity, Ui.Level.OK, "Gotowe", "Przycisk niżej blokuje ekran od razu."))
                addView(Ui.button(this@LockdownActivity, "🔒 Zablokuj teraz", true) {
                    try { dpm.lockNow() } catch (_: Exception) {}
                }.apply { layoutParams = fw() })
                addView(Ui.button(this@LockdownActivity, "Wyłącz uprawnienie", false) {
                    try { dpm.removeActiveAdmin(admin) } catch (_: Exception) {}; render()
                }.apply { layoutParams = fw() })
            }
        })

        dyn.addView(Ui.caption(this, "W tłumie, na granicy albo gdy oddajesz telefon: pełny Lockdown z przycisku zasilania to najszybsza obrona przed wyciągnięciem danych i podejrzeniem powiadomień."))
    }

    private fun fw() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
}
