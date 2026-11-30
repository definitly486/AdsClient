package ru.definitly.adsclient

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import java.util.concurrent.Executor

/**
 * Detects sustained black content inside the MAX fullscreen window.
 * Uses the same 24x24 sampling, RGB threshold and confirmation period
 * as AdReverseEngineering.
 */
internal class MaxBlackContentDetector(
    private val service: AccessibilityService,
    private val handler: Handler,
    private val beginScreenshot: () -> Boolean,
    private val endScreenshot: () -> Unit,
    private val onBlackContent: (String, Float) -> Unit,
    private val onScreenshot: (Bitmap, Rect) -> Unit,
    private val blackContentDetectionEnabled: Boolean = true
) {
    private var blackSince = 0L
    private var reported = false

    fun scan(roots: List<AccessibilityNodeInfo>, expectedPackage: String) {
        val root = roots.firstOrNull { it.packageName?.toString() == expectedPackage }
            ?: run {
                Log.d(TAG, "SCREENSHOT_SKIP source=black-content reason=no_matching_root package=$expectedPackage roots=${roots.size}")
                return
            }
        val windowRect = Rect().also(root::getBoundsInScreen)
        if (windowRect.isEmpty) {
            Log.d(TAG, "SCREENSHOT_SKIP source=black-content reason=empty_window package=$expectedPackage")
            return
        }
        if (!beginScreenshot()) return

        runCatching {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                Executor { command -> handler.post(command) },
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        try {
                            val hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                ?: run { reset("bitmap_unavailable"); return }
                            val bitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                ?: run {
                                    hardwareBitmap.recycle()
                                    reset("software_bitmap_unavailable")
                                    return
                                }
                            try {
                                val bounds = Rect(
                                    windowRect.left.coerceAtLeast(0),
                                    windowRect.top.coerceAtLeast(0),
                                    windowRect.right.coerceAtMost(bitmap.width),
                                    windowRect.bottom.coerceAtMost(bitmap.height)
                                )
                                if (bounds.width() < MIN_WINDOW_SIZE || bounds.height() < MIN_WINDOW_SIZE) {
                                    reset("window_out_of_screenshot")
                                    return
                                }
                                val columns = minOf(SAMPLE_SIZE, bounds.width()).coerceAtLeast(1)
                                val rows = minOf(SAMPLE_SIZE, bounds.height()).coerceAtLeast(1)
                                val total = columns * rows
                                var blackPixels = 0
                                for (gy in 0 until rows) {
                                    val y = bounds.top + ((gy + 0.5f) * bounds.height() / rows).toInt()
                                    for (gx in 0 until columns) {
                                        val x = bounds.left + ((gx + 0.5f) * bounds.width() / columns).toInt()
                                        val pixel = bitmap.getPixel(x, y)
                                        if (Color.red(pixel) <= CHANNEL_THRESHOLD &&
                                            Color.green(pixel) <= CHANNEL_THRESHOLD &&
                                            Color.blue(pixel) <= CHANNEL_THRESHOLD
                                        ) blackPixels++
                                    }
                                }
                                val ratio = blackPixels.toFloat() / total
                                Log.d(TAG, "SCREENSHOT_OK source=black-content bitmap=${bitmap.width}x${bitmap.height} window=$bounds sampled=${columns}x$rows blackRatio=${String.format(Locale.US, "%.3f", ratio)}")
                                if (ratio < BLACK_RATIO_THRESHOLD) {
                                    onScreenshot(bitmap, bounds)
                                }
                                if (!blackContentDetectionEnabled) {
                                    reset("black_content_detection_disabled")
                                    Log.d(TAG, "BLACK_CONTENT_DETECTION_DISABLED screenshot_visual_scan_retained=true")
                                    return
                                }
                                val now = SystemClock.elapsedRealtime()
                                if (ratio >= BLACK_RATIO_THRESHOLD) {
                                    if (blackSince == 0L) blackSince = now
                                    val duration = now - blackSince
                                    if (!reported && duration >= CONFIRMATION_MS) {
                                        reported = true
                                        service.getSharedPreferences(PREFS, 0).edit()
                                            .putBoolean(KEY_DETECTED, true)
                                            .putFloat(KEY_RATIO, ratio)
                                            .putLong(KEY_DETECTED_AT, now)
                                            .apply()
                                        Log.w(TAG, "BLACK_MAX_CONTENT package=$expectedPackage ratio=${String.format(Locale.US, "%.3f", ratio)} durationMs=$duration window=$bounds")
                                        onBlackContent(expectedPackage, ratio)
                                    } else if (!reported) {
                                        Log.d(TAG, "BLACK_MAX_CANDIDATE ratio=$ratio durationMs=$duration/$CONFIRMATION_MS")
                                    }
                                } else {
                                    if (blackSince != 0L || reported) {
                                        Log.i(TAG, "BLACK_MAX_CLEARED ratio=${String.format(Locale.US, "%.3f", ratio)}")
                                    }
                                    blackSince = 0L
                                    reported = false
                                    service.getSharedPreferences(PREFS, 0).edit()
                                        .putBoolean(KEY_DETECTED, false)
                                        .putFloat(KEY_RATIO, ratio)
                                        .apply()
                                }
                            } finally {
                                bitmap.recycle()
                                hardwareBitmap.recycle()
                            }
                        } finally {
                            buffer.close()
                            endScreenshot()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        endScreenshot()
                        Log.w(TAG, "MAX black-content screenshot unavailable: code=$errorCode")
                    }
                }
            )
        }.onFailure {
            endScreenshot()
            Log.w(TAG, "MAX black-content scan could not start", it)
        }
    }

    fun reset(reason: String) {
        if (blackSince == 0L && !reported) return
        blackSince = 0L
        reported = false
        service.getSharedPreferences(PREFS, 0).edit()
            .putBoolean(KEY_DETECTED, false)
            .apply()
        Log.d(TAG, "MAX black-content candidate reset: $reason")
    }

    companion object {
        const val PREFS = "max_ad_session"
        const val KEY_DETECTED = "black_screen_detected"
        const val KEY_RATIO = "black_screen_ratio"
        const val KEY_DETECTED_AT = "black_screen_detected_at"
        private const val TAG = "AdsClient.MaxBlack"
        private const val SAMPLE_SIZE = 24
        private const val CHANNEL_THRESHOLD = 24
        private const val BLACK_RATIO_THRESHOLD = 0.60f
        private const val CONFIRMATION_MS = 3_000L
        private const val MIN_WINDOW_SIZE = 8
    }
}
