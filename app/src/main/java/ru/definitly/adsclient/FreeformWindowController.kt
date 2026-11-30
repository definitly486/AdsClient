package ru.definitly.adsclient

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku

/**
 * Starts AdsClient in Android Freeform mode and places the MAX fullscreen
 * Activity in a separate, resizable task. Shizuku permission is requested
 * by MainActivity before these methods are called.
 */
object FreeformWindowController {
    private const val TAG = "AdsClient.Freeform"

    fun launchApp(context: Context, onResult: (Boolean, String) -> Unit) {
        if (!hasShizukuPermission()) {
            onResult(false, "Shizuku недоступен или разрешение не выдано")
            return
        }

        Thread {
            val command = """
                settings put global enable_freeform_support 1
                settings put global force_resizable_activities 1
                am start --windowingMode 5 --activity-reorder-to-front --ez freeform_relaunch true -n ${context.packageName}/.MainActivity
                sleep 1
                SIZE=$(wm size | tail -n 1 | sed 's/.*: //')
                WIDTH=${'$'}{SIZE%x*}
                HEIGHT=${'$'}{SIZE#*x}
                LEFT=${'$'}((WIDTH * 5 / 100))
                RIGHT=${'$'}((WIDTH * 55 / 100))
                BOTTOM=${'$'}((HEIGHT * 90 / 100))
                TASK_ID=$(dumpsys activity activities | awk '
                    /Task(Record)?[{]/ {
                        taskId = ""
                        if (match(${'$'}0, /#[0-9]+/)) taskId = substr(${'$'}0, RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient[.]MainActivity/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "${'$'}TASK_ID" ]; then
                    am task resize "${'$'}TASK_ID" "${'$'}LEFT,0,${'$'}RIGHT,${'$'}BOTTOM"
                else
                    echo MAIN_TASK_NOT_FOUND
                    exit 2
                fi
            """.trimIndent()
            execute(command, onResult)
        }.start()
    }

    fun moveMaxToSeparateWindow() {
        if (!hasShizukuPermission()) {
            Log.w(TAG, "Shizuku permission unavailable; MAX will use its separate task without custom bounds")
            return
        }
        Thread {
            val command = """
                settings put global enable_freeform_support 1
                settings put global force_resizable_activities 1
                SIZE=$(wm size | tail -n 1 | sed 's/.*: //')
                WIDTH=${'$'}{SIZE%x*}
                HEIGHT=${'$'}{SIZE#*x}
                LEFT=${'$'}((WIDTH * 8 / 100))
                RIGHT=${'$'}((WIDTH * 92 / 100))
                BOTTOM=${'$'}((HEIGHT * 88 / 100))

                TASK_ID=""
                ATTEMPT=0
                while [ "${'$'}ATTEMPT" -lt 12 ]; do
                    TASK_ID=$(dumpsys activity activities | awk '
                        /Task(Record)?[{]/ {
                            taskId = ""
                            if (match(${'$'}0, /#[0-9]+/)) taskId = substr(${'$'}0, RSTART + 1, RLENGTH - 1)
                        }
                        /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                            print taskId
                            exit
                        }
                    ')
                    if [ -n "${'$'}TASK_ID" ]; then break; fi
                    ATTEMPT=$((ATTEMPT + 1))
                    sleep 0.25
                done

                if [ -n "${'$'}TASK_ID" ]; then
                    echo "MAX_TASK_FOUND id=${'$'}TASK_ID attempt=${'$'}ATTEMPT"
                    # First give Android a tiny non-fullscreen bound. This forces
                    # the newly-created MAX task into Freeform on devices that
                    # ignore a direct large resize while the task is fullscreen.
                    am task resize "${'$'}TASK_ID" "0,0,60,30"
                    sleep 0.35
                    am task resize "${'$'}TASK_ID" "${'$'}LEFT,0,${'$'}RIGHT,${'$'}BOTTOM"
                    sleep 0.2
                    dumpsys activity activities | awk -v id="#"${'$'}TASK_ID '
                        index(${'$'}0, id) { print; found=1; next }
                        found && /mBounds=|windowingMode|WindowingMode/ { print; count++; if (count >= 5) exit }
                    '
                else
                    echo MAX_TASK_NOT_FOUND
                    exit 3
                fi
            """.trimIndent()
            execute(command) { success, output ->
                if (success) Log.i(TAG, "MAX Freeform placement command completed: $output")
                else Log.w(TAG, "MAX Freeform placement failed: $output")
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean =
        runCatching {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun execute(command: String, callback: (Boolean, String) -> Unit) {
        try {
            val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
            val stdout = process.inputStream.bufferedReader().use { it.readText() }
            val stderr = process.errorStream.bufferedReader().use { it.readText() }
            val exit = process.waitFor()
            val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
            callback(exit == 0, output.ifBlank { "exit=$exit" })
        } catch (error: Exception) {
            Log.e(TAG, "Shizuku command failed", error)
            callback(false, "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
        }
    }
}
