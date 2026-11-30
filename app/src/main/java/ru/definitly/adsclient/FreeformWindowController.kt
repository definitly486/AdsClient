package ru.definitly.adsclient

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Starts AdsClient itself in Android Freeform mode.
 * It deliberately does not alter AppLovin MAX activities or their task configuration.
 */
object FreeformWindowController {
    private const val TAG = "AdsClient.Freeform"

    fun launchApp(context: Context, onResult: (Boolean, String) -> Unit) {
        val hasPermission = runCatching {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (!hasPermission) {
            onResult(false, "Shizuku недоступен или разрешение не выдано")
            return
        }

        val component = "${context.packageName}/.MainActivity"
        val command = """
            settings put global enable_freeform_support 1 >/dev/null 2>&1 || true
            am start --windowingMode 5 --activity-reorder-to-front -n $component 2>&1
        """.trimIndent()

        Thread {
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val exitCode = process.waitFor()
                val success = exitCode == 0 && !output.contains("Error:", ignoreCase = true)
                Log.i(TAG, "Freeform launch exit=$exitCode output=$output")
                onResult(success, output.ifBlank { "exit=$exitCode" })
            } catch (error: Exception) {
                Log.e(TAG, "Freeform launch failed", error)
                onResult(false, "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
            }
        }.start()
    }
}
