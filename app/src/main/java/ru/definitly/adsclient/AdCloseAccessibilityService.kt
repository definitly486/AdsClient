package ru.definitly.adsclient

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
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
 *
 * It retains the conservative accessibility close-button path and adds:
 * - 60% sustained black-content detection;
 * - screenshot-based graphic X detection;
 * - Shizuku removal of only the matching MAX fullscreen task.
 *
 * All screenshot work shares one in-flight lock and a 10-second rate limit.
 */
class AdCloseAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var blackDetector: MaxBlackContentDetector? = null
    private var screenshotInFlight = false
    private var lastScreenshotAt = 0L
    private var lastTaskRemovalAt = 0L
    private var lastVisualTapAt = 0L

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
                    window.root?.let(roots::add)
                }
            }.onFailure {
                Log.w(TAG, "Unable to collect accessibility roots", it)
            }

            val expectedPackage = getSharedPreferences(AdAutoCloser.PREFS, MODE_PRIVATE)
                .getString(AdAutoCloser.KEY_AD_PACKAGE, null)
                ?.takeIf { it.isNotBlank() }
                ?: packageName
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                blackDetector?.scan(roots, expectedPackage)
            }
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
            onBlackContent = ::onBlackContentDetected,
            onScreenshot = ::scanForGraphicCloseX
        )
        handler.removeCallbacks(scanRunnable)
        handler.postDelayed(scanRunnable, FIRST_SCAN_DELAY_MS)
        Log.i(TAG, "Accessibility service connected; MAX visual and black-content scans enabled")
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

        // MAX is embedded in this application, but its ad can be exposed through
        // a separate accessibility window in Freeform. Inspect every MAX root.
        val expectedPackage = getSharedPreferences(AdAutoCloser.PREFS, MODE_PRIVATE)
            .getString(AdAutoCloser.KEY_AD_PACKAGE, null)
            ?.takeIf { it.isNotBlank() }
            ?: packageName
        val roots = ArrayList<AccessibilityNodeInfo>()
        runCatching {
            rootInActiveWindow?.let { root ->
                if (root.packageName?.toString() == expectedPackage) roots.add(root)
            }
            windows.forEach { window ->
                window.root?.let { root ->
                    if (root.packageName?.toString() == expectedPackage &&
                        roots.none { it.windowId == root.windowId }
                    ) roots.add(root)
                }
            }
        }.onFailure {
            Log.w(TAG, "Unable to collect MAX accessibility roots", it)
        }

        if (roots.isEmpty()) {
            Log.d(TAG, "BUTTON_SCAN_SKIP package=$expectedPackage eventPackage=$eventPackage reason=no_matching_roots")
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastTreeDumpAt >= TREE_DUMP_INTERVAL_MS) {
            lastTreeDumpAt = now
            roots.forEach { dumpTree(it) }
        }

        for (root in roots) {
            val windowBounds = Rect().also(root::getBoundsInScreen)
            if (windowBounds.isEmpty) continue
            val candidate = findCloseControl(root, windowBounds) ?: continue
            val bounds = Rect().also(candidate::getBoundsInScreen)
            val label = describeNode(candidate)
            val clicked = clickNodeOrParent(candidate)
            Log.i(TAG, "MAX_CLOSE_BUTTON_FOUND label=$label bounds=$bounds clicked=$clicked")
            if (clicked) {
                getSharedPreferences(AdAutoCloser.PREFS, MODE_PRIVATE).edit()
                    .putLong(AdAutoCloser.KEY_LAST_CLICK, now)
                    .putString(AdAutoCloser.KEY_LAST_RESULT, "type=ACCESSIBILITY_CLOSE label=$label bounds=$bounds")
                    .apply()
                return
            }
        }
        Log.d(TAG, "BUTTON_SCAN_COMPLETE package=$expectedPackage roots=${roots.size} result=not_found")
    }

    private var lastTreeDumpAt = 0L

    private fun dumpTree(root: AccessibilityNodeInfo) {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var count = 0
        while (queue.isNotEmpty() && count < MAX_DIAGNOSTIC_NODES) {
            val (node, depth) = queue.removeFirst()
            val bounds = Rect().also(node::getBoundsInScreen)
            Log.d(TAG, "MAX_TREE_NODE depth=$depth text=${node.text} desc=${node.contentDescription} id=${node.viewIdResourceName} class=${node.className} click=${node.isClickable} enabled=${node.isEnabled} visible=${node.isVisibleToUser} bounds=$bounds")
            count++
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it to depth + 1) }
            }
        }
        Log.d(TAG, "MAX_TREE_DIAG_END nodes=$count")
    }

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0
        var shapeFallback: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEnabled) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val label = describeNode(node)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                val clickable = node.isClickable || hasClickableParent(node)

                // Never click Install / Play CTAs as a close-button fallback.
                val isInstall = INSTALL_WORDS.any { label.contains(it) }
                if (clickable && !isInstall && inUpperRight) {
                    if (CLOSE_WORDS.any { label.contains(it) } || hasXGlyph(node)) return node
                    if (node.isClickable && looksLikeCloseControl(node, root, window)) {
                        shapeFallback = shapeFallback ?: node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let(queue::add)
            }
        }
        return shapeFallback
    }

    private fun looksLikeCloseControl(
        node: AccessibilityNodeInfo,
        root: AccessibilityNodeInfo,
        window: Rect
    ): Boolean {
        val rect = Rect().also(node::getBoundsInScreen)
        if (rect.isEmpty || window.isEmpty) return false
        val width = rect.width()
        val height = rect.height()
        if (width < 10 || height < 10 ||
            width > window.width() * 0.42f || height > window.height() * 0.42f
        ) return false

        val cls = node.className?.toString().orEmpty()
        val id = node.viewIdResourceName.orEmpty().lowercase()
        val resourceLooksLikeClose = listOf("close", "dismiss", "skip", "ad_x")
            .any { id.contains(it) }
        if (resourceLooksLikeClose) return true

        // MAX often exposes the clickable container while the X itself is a child ImageView.
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it to 1) }
        while (queue.isNotEmpty()) {
            val (child, depth) = queue.removeFirst()
            val childClass = child.className?.toString().orEmpty()
            if (child.isVisibleToUser && childClass.contains("Image", ignoreCase = true)) {
                val imageBounds = Rect().also(child::getBoundsInScreen)
                if (!imageBounds.isEmpty &&
                    imageBounds.width() >= 5 && imageBounds.height() >= 5 &&
                    imageBounds.width() <= window.width() * 0.30f &&
                    imageBounds.height() <= window.height() * 0.30f &&
                    rect.contains(imageBounds.centerX(), imageBounds.centerY())
                ) return true
            }
            if (depth < 3) {
                for (i in 0 until child.childCount) {
                    child.getChild(i)?.let { queue.add(it to depth + 1) }
                }
            }
        }

        // Generic button/image class alone is not enough: require a small control
        // anchored at the upper-right edge of the MAX window.
        val imageOrButton = cls.contains("Image", true) || cls.contains("Button", true) ||
            id.contains("close") || id.contains("dismiss")
        val nearRight = rect.right >= window.right - window.width() * 0.28f
        val nearTop = rect.top <= window.top + window.height() * 0.32f
        return imageOrButton && nearRight && nearTop
    }

    private fun hasXGlyph(node: AccessibilityNodeInfo): Boolean {
        val values = listOf(node.text?.toString(), node.contentDescription?.toString(), node.viewIdResourceName)
        return values.any { value -> value?.trim()?.lowercase()?.let(X_GLYPHS::contains) == true }
    }

    private fun describeNode(node: AccessibilityNodeInfo): String =
        listOfNotNull(
            node.text?.toString(),
            node.contentDescription?.toString(),
            node.viewIdResourceName,
            node.className?.toString()
        ).joinToString(" ").lowercase().replace('_', ' ')

    private fun hasClickableParent(node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        repeat(5) {
            if (parent == null) return false
            if (parent.isClickable && parent.isEnabled) return true
            parent = parent.parent
        }
        return false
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
        synchronized(this) {
            screenshotInFlight = false
        }
    }

    private fun isMaxAdSessionActive(): Boolean =
        getSharedPreferences(SESSION_PREFS, MODE_PRIVATE)
            .getBoolean(KEY_MAX_AD_ACTIVE, false)

    private fun onBlackContentDetected(detectedPackage: String, ratio: Float) {
        if (detectedPackage != packageName || !isMaxAdSessionActive()) {
            Log.w(TAG, "BLACK_MAX_REMOVE_SKIPPED package=$detectedPackage sessionActive=" + isMaxAdSessionActive())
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
                exec 2>&1
                echo MAX_CLOSE_DIAG_BEGIN
                id
                EXPECTED_PACKAGE='__EXPECTED_PACKAGE__'
                DUMP_OUTPUT=__DOLLAR__(dumpsys activity activities 2>&1)
                DUMP_STATUS=__DOLLAR__?
                if [ "__DOLLAR__{DUMP_STATUS}" -ne 0 ]; then
                    echo "DUMPSYS_FAILED exit=__DOLLAR__{DUMP_STATUS}"
                    echo "__DOLLAR__{DUMP_OUTPUT}"
                    exit 20
                fi
                TASK_ID=__DOLLAR__(printf '%s\n' "__DOLLAR__{DUMP_OUTPUT}" | awk -v pkg="__DOLLAR__{EXPECTED_PACKAGE}" '
                    /Task[{]/ {
                        taskId = ""
                        if (match(__DOLLAR__0, /#[0-9]+/)) {
                            taskId = substr(__DOLLAR__0, RSTART + 1, RLENGTH - 1)
                        }
                    }
                    taskId != "" && index(__DOLLAR__0, pkg) && /AppLovinFullscreen(Activity|ImmersiveActivity)/ {
                        print taskId
                        exit
                    }
                ')
                if [ -z "__DOLLAR__{TASK_ID}" ]; then
                    echo "MAX_TASK_NOT_FOUND package=__DOLLAR__{EXPECTED_PACKAGE}"
                    printf '%s\n' "__DOLLAR__{DUMP_OUTPUT}" | grep -E -C 3 "Task\{| __DOLLAR__{EXPECTED_PACKAGE}|AppLovinFullscreen" | head -n 100
                    exit 3
                fi
                echo "MAX_TASK_MATCHED taskId=__DOLLAR__{TASK_ID} package=__DOLLAR__{EXPECTED_PACKAGE}"
                am stack remove "__DOLLAR__{TASK_ID}"
                AM_STATUS=__DOLLAR__?
                echo "MAX_TASK_REMOVE_EXIT=__DOLLAR__{AM_STATUS} taskId=__DOLLAR__{TASK_ID}"
                exit "__DOLLAR__{AM_STATUS}"
            """.trimIndent()
                .replace("__EXPECTED_PACKAGE__", detectedPackage)
                .replace("__DOLLAR__", 36.toChar().toString())

            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val exit = process.waitFor()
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

    /**
     * Supplemental close path for creatives whose X is drawn into a WebView or
     * Surface and is absent from the Accessibility tree. Reuses the screenshot
     * captured for black-content detection; it does not request another screenshot.
     */
    private fun scanForGraphicCloseX(bitmap: Bitmap, window: Rect) {
        if (!isMaxAdSessionActive()) return
        val center = findGraphicX(bitmap, window) ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastVisualTapAt < VISUAL_TAP_COOLDOWN_MS) return

        lastVisualTapAt = now
        Log.i(TAG, "VISUAL_X_FOUND center=$center window=$window")
        dispatchVisualTap(center.first.toFloat(), center.second.toFloat())
    }

    private fun findGraphicX(bitmap: Bitmap, window: Rect): Pair<Int, Int>? {
        val left = window.left.coerceAtLeast(0)
        val top = window.top.coerceAtLeast(0)
        val right = window.right.coerceAtMost(bitmap.width)
        val bottom = window.bottom.coerceAtMost(bitmap.height)
        val width = right - left
        val height = bottom - top
        if (width < 80 || height < 80) return null

        val minRadius = 7
        val maxRadius = (minOf(width, height) * 0.12f).toInt().coerceAtMost(34)
        if (maxRadius < minRadius) return null

        // Search the top-right portion relative to the MAX window, not the display.
        val startX = left + (width * 0.55f).toInt()
        val endX = right - maxRadius - 2
        val startY = top + maxRadius + 2
        val endY = top + (height * 0.40f).toInt()
        if (endX <= startX || endY <= startY) return null

        for (radius in minRadius..maxRadius step 2) {
            var cy = startY
            while (cy <= endY) {
                var cx = startX
                while (cx <= endX) {
                    if (matchesBrightX(bitmap, cx, cy, radius)) return cx to cy
                    cx += 3
                }
                cy += 3
            }
        }
        return null
    }

    private fun matchesBrightX(bitmap: Bitmap, cx: Int, cy: Int, radius: Int): Boolean {
        var diagA = 0
        var diagB = 0
        val samples = 7
        for (i in 0 until samples) {
            val t = (i - (samples - 1) / 2f) / ((samples - 1) / 2f) * 0.72f
            if (isBright(bitmap.getPixel(cx + (t * radius).toInt(), cy + (t * radius).toInt()))) diagA++
            if (isBright(bitmap.getPixel(cx + (t * radius).toInt(), cy - (t * radius).toInt()))) diagB++
        }
        if (diagA < 5 || diagB < 5) return false

        // Reject bright squares/circles: a thin X has darker cardinal points.
        val offset = (radius * 0.68f).toInt().coerceAtLeast(3)
        val darkPoints = listOf(
            bitmap.getPixel(cx - offset, cy),
            bitmap.getPixel(cx + offset, cy),
            bitmap.getPixel(cx, cy - offset),
            bitmap.getPixel(cx, cy + offset)
        ).count { !isBright(it) }
        return darkPoints >= 3
    }

    private fun isBright(pixel: Int): Boolean =
        Color.red(pixel) > 155 && Color.green(pixel) > 155 && Color.blue(pixel) > 155

    private fun dispatchVisualTap(x: Float, y: Float) {
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y + 1f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 70L))
            .build()

        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Log.i(TAG, "VISUAL_X_TAP_COMPLETED x=$x y=$y")
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "VISUAL_X_TAP_CANCELLED x=$x y=$y")
            }
        }, handler)
        Log.i(TAG, "VISUAL_X_TAP_DISPATCH accepted=$accepted x=$x y=$y")
    }

    private fun hasShizukuPermission(): Boolean = runCatching {
        Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun findCloseControl(root: AccessibilityNodeInfo, window: Rect): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var inspected = 0

        while (queue.isNotEmpty() && inspected++ < MAX_NODES) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isEnabled) {
                val bounds = Rect().also(node::getBoundsInScreen)
                val inUpperRight = !bounds.isEmpty &&
                    bounds.centerX() >= window.left + window.width() * 0.55f &&
                    bounds.centerY() <= window.top + window.height() * 0.42f
                if (inUpperRight && isStrongCloseLabel(node)) return node
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(queue::add)
            }
        }
        return null
    }

    private fun isStrongCloseLabel(node: AccessibilityNodeInfo): Boolean {
        val resource = node.viewIdResourceName.orEmpty().lowercase()
        val description = node.contentDescription?.toString().orEmpty().trim().lowercase()
        val text = node.text?.toString().orEmpty().trim().lowercase()
        val closeResource = listOf("close", "dismiss", "ad_close", "close_button")
            .any { resource.contains(it) }
        val closeDescription = description in setOf(
            "close", "dismiss", "закрыть", "закрыть рекламу", "close ad", "dismiss ad"
        )
        val closeGlyph = text in setOf("×", "✕", "✖")
        return closeResource || closeDescription || closeGlyph
    }

    private fun isGooglePlayLabel(value: String): Boolean {
        val text = value.lowercase()
        return listOf("google play", "play store", "install", "установить", "открыть в")
            .any { text.contains(it) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = node.parent
        repeat(3) {
            if (parent == null) return false
            if (parent.isClickable && parent.isEnabled && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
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
        private const val MAX_NODES = 1600
        private const val MAX_DIAGNOSTIC_NODES = 100
        private const val TREE_DUMP_INTERVAL_MS = 2_000L
        private val INSTALL_WORDS = listOf("install", "установить")
        private val CLOSE_WORDS = listOf("close", "dismiss", "закрыть", "закрыть рекламу", "skip", "пропустить", "close ad")
        private val X_GLYPHS = setOf("x", "×", "✕", "✖", "✗", "ｘ")
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
        private const val FIRST_SCAN_DELAY_MS = 1_000L
        private const val SCREENSHOT_MIN_INTERVAL_MS = 10_000L
        private const val TASK_REMOVAL_COOLDOWN_MS = 15_000L
        private const val VISUAL_TAP_COOLDOWN_MS = 2_000L
    }
}
