package pl.kacperpe.skanerrf

import java.io.DataOutputStream

object RootUtil {
    @Volatile private var cached: Boolean? = null

    fun isRooted(): Boolean {
        cached?.let { return it }
        val paths = listOf("/sbin/su", "/system/bin/su", "/system/xbin/su", "/data/local/xbin/su",
            "/data/local/bin/su", "/system/sd/xbin/su", "/system/bin/failsafe/su", "/data/local/su", "/su/bin/su")
        val found = paths.any { java.io.File(it).exists() } || run(listOf("id")).first
        cached = found
        return found
    }

    /** Uruchamia komendy przez su. Zwraca (sukces, wyjście). */
    fun run(cmds: List<String>): Pair<Boolean, String> = try {
        val p = Runtime.getRuntime().exec("su")
        DataOutputStream(p.outputStream).use { os ->
            cmds.forEach { os.writeBytes(it + "\n") }
            os.writeBytes("exit\n"); os.flush()
        }
        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
        p.waitFor()
        (p.exitValue() == 0) to out.trim()
    } catch (e: Exception) { false to (e.message ?: "brak su") }

    /** Losowy adres MAC typu locally-administered (bit 1 ustawiony, bit 0 = unicast). */
    fun randomMac(): String {
        val b = java.util.Random().let { ByteArray(6) { _ -> (it.nextInt(256)).toByte() } }
        b[0] = ((b[0].toInt() and 0xFC) or 0x02).toByte()
        return b.joinToString(":") { "%02X".format(it) }
    }
}
