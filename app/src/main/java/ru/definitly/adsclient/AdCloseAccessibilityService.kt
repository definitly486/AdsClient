package ru.definitly.adsclient

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * Optional accessibility helper for MAX fullscreen ads.
 *
 * Google Play / install controls are diagnostic-only and are never clicked.
 * The service clicks only a strongly identified close/dismiss control located
 * in the upper-right area of the active app window.
 */
class AdCloseAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val sessionActive = getSharedPreferences(SESSION_PREFS, MODE_PRIVATE)
            .getBoolean(KEY_MAX_AD_ACTIVE, false)
        if (!sessionActive) return

        val eventPackage = event.packageName?.toString().orEmpty()
        val eventText = buildString {
            append(event.className?.toString().orEmpty())
            event.text?.forEach { append(' ').append(it) }
            append(' ').append(event.contentDescription?.toString().orEmpty())
        }

        if (isGooglePlayLabel(eventText) || eventPackage == "com.android.vending") {
            Log.i(TAG, "GOOGLE_PLAY_DETECTED package=$eventPackage text=$eventText (no click performed)")
        }

        // Do not inspect unrelated apps' windows for close controls.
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

    private fun findCloseControl(
        root: AccessibilityNodeInfo,
        window: Rect
    ): AccessibilityNodeInfo? {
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

    companion object {
        private const val TAG = "AdsClient.AdClose"
        private const val MAX_NODES = 1200
        private const val SESSION_PREFS = "max_ad_session"
        private const val KEY_MAX_AD_ACTIVE = "active"
    }
}
