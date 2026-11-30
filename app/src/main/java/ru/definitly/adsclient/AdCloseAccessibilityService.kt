package ru.definitly.adsclient

import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import rikka.shizuku.Shizuku

/**
 * Accessibility helper for mediated MAX fullscreen ads.
 * Black-content screenshots are serialized and limited to one every 10 seconds.
 */
class AdCloseAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var blackDetector: MaxBlackContentDetector? = null
    private var screenshotInFlight = false
    private var lastScreenshotAt = 0L
    private var lastTaskRemovalAt = 0L

    private val scanRunnable = object : Runnable {
        override fun run() {
            if (!isMaxAdSessionActive()) {
                blackDetector?.reset("session_inactive")
                handler.postDelayed(this, SCREENSHOT_MIN_INTERVAL_MS)
                return
            }
            val roots = ArrayList<AccessibilityNodeInfo>()
            runCatching {
                rootInActiveWindow?.let(roots::add)
                windows.forEach { window ->
                    val root = window.root
                    if (root != null && roots.none { it === root }) roots.add(root)
                }
            }.onFailure { Log.w(TAG, "Unable to collect accessibility roots", it) }
            blackDetector?.scan(roots, packageName)
            handler.postDelayed(this, SCREENSHOT_MIN_INTERVAL_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        blackDetector = MaxBlackContentDetector(
            service = this,
            handler = handler,
            beginScreenshot = ::beginScreenshot,
            endScreenshot = ::endScreenshot,
            onBlackContent = ::onBlackContentDetected
        )
        handler.removeCallbacks(scanRunnable)
        handler.postDelayed(scanRunnable, FIRST_SCAN_DELAY_MS)
        Log.i(TAG, "Accessibility service connected; MAX black-content scan enabled")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (!isMaxAdSessionActive()) return

        val eventPackage = event.packageName?.toString().orEmpty()
        val eventText = buildString {
            append(event.className?.toString().orEmpty())
            event.text?.forEach { append(' ').append(it) }
            append(' ').append(event.contentDescription?.toString().orEmpty())
        }
        if (isGooglePlayLabel(eventText) || eventPackage == "com.android.vending") {
            Log.i(TAG, "GOOGLE_PLAY_DETECTED package=$eventPackage text=$eventText (no click performed)")
        }

        if (eventPackage != packageName) return
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != packageName) return
        val windowBounds = Rect().also(root::getBoundsInScreen)
        if (windowBounds.isEmpty) return

        val candidate = findCloseControl(root, windowBounds) ?: return
        val clicked = clickNodeOrParent(candidate)
        val bounds = Rect().also(candidate::getBoundsInScreen)
        Log.i(TAG, "MAX_CLOSE_X candidate bounds=$bounds clicked=$clicked")
    }

    private fun beginScreenshot(): Boolean = synchronized(this) {
        val now = SystemClock.elapsedRealtime()
        if (screenshotInFlight || now - lastScreenshotAt < SCREENSHOT_MIN_INTERVAL_MS) {
            false
        } else {
            screenshotInFlight = true
            lastScreenshotAt = now
            true
        }
    }

    private fun endScreenshot() {
        synchronized(this) { screenshotInFlight = false }
    }

    private fun isMaxAdSessionActive(): Boolean =
        getSharedPreferences(SESSION_PREFS, MODE_PRIVATE).getBoolean(KEY_MAX_AD_ACTIVE, false)

    private fun onBlackContentDetected(detectedPackage: String, ratio: Float) {
        if (detectedPackage != packageName || !isMaxAdSessionActive()) {
            Log.w(TAG, "BLACK_MAX_REMOVE_SKIPPED package=$detectedPackage sessionActive=${isMaxAdSessionActive()}")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastTaskRemovalAt < TASK_REMOVAL_COOLDOWN_MS) {
            Log.d(TAG, "BLACK_MAX_REMOVE_SKIPPED cooldown")
            return
        }
        lastTaskRemovalAt = now
        if (!hasShizukuPermission()) {
            Log.w(TAG, "BLACK_MAX_TASK_REMOVE_FAILED Shizuku permission unavailable")
            return
        }

        Thread {
            val command = """
                TASK_ID=$(dumpsys activity activities | awk '
                    /Task[{]/ {
                        taskId = ""
                        if (match(__DOLLAR__0, /#[0-9]+/)) taskId = substr(__DOLLAR__0, RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "__DOLLAR__TASK_ID" ]; then
                    am stack remove "__DOLLAR__TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent().replace("__DOLLAR__", 36.toChar().toString())
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, /#[0-9]+/)) taskId = substr(${', RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "\$TASK_ID" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "\$TASK_ID" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}TASK_ID" ]; then
                    am stack remove "${'"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, /#[0-9]+/)) taskId = substr(${', RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "\$TASK_ID" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "\$TASK_ID" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, /#[0-9]+/)) taskId = substr(${', RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "${'" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "\$TASK_ID" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}TASK_ID" ]; then
                    am stack remove "${'"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "\$TASK_ID" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}0, RSTART + 1, RLENGTH - 1)
                    }
                    /ru[.]definitly[.]adsclient/ && /AppLovinFullscreen(Activity|ImmersiveActivity)/ && taskId != "" {
                        print taskId
                        exit
                    }
                ')
                if [ -n "${'" ]; then
                    am stack remove "\$TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}TASK_ID" ]; then
                    am stack remove "${'"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
}TASK_ID"
                else
                    echo MAX_TASK_NOT_MATCHED
                    exit 4
                fi
            """.trimIndent()
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val stdout = process.inputStream.bufferedReader().use { it.readText() }
                val stderr = process.errorStream.bufferedReader().use { it.readText() }
                val exit = process.waitFor()
                val output = listOf(stdout.trim(), stderr.trim()).filter { it.isNotBlank() }.joinToString("\n")
                if (exit == 0) {
                    Log.w(TAG, "BLACK_MAX_TASK_REMOVED package=$detectedPackage ratio=$ratio output=$output")
                } else {
                    Log.e(TAG, "BLACK_MAX_TASK_REMOVE_FAILED exit=$exit output=$output")
                }
            } catch (error: Exception) {
                Log.e(TAG, "BLACK_MAX_TASK_REMOVE_EXCEPTION", error)
            }
        }.start()
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::add)
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button").any { resource.contains(it) }
        val closeDescription = description in setOf("close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad")
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в").any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        handler.removeCallbacks(scanRunnable)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
    }
}
