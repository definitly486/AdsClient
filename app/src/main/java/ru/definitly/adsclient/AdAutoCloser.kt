package ru.definitly.adsclient

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Tracks the AppLovin MAX fullscreen Activity while a CAS rewarded ad is active.
 *
 * Ported from AdReverseEngineering. It never finishes the Activity itself:
 * the Accessibility service decides whether a sustained black screen warrants
 * removing the MAX task.
 */
internal class AdAutoCloser(
    private val app: Application,
    private val onLog: (String) -> Unit = {}
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var adActivity: Activity? = null
    @Volatile private var adPackageName: String? = null
    private var timeout: Runnable? = null

    private val prefs get() = app.getSharedPreferences(PREFS, 0)

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (!activity.javaClass.name.startsWith(MAX_ACTIVITY_PREFIX)) return
            adActivity = activity
            if (!prefs.getBoolean(KEY_ACTIVE, false)) return

            val expected = adPackageName
            if (expected == null || activity.packageName == expected) {
                if (adPackageName == null) {
                    adPackageName = activity.packageName
                    prefs.edit().putString(KEY_AD_PACKAGE, adPackageName).apply()
                }
                Log.i(TAG, "MAX Activity observed: ${activity.javaClass.name} package=${activity.packageName}")
            } else {
                Log.i(TAG, "Ignored MAX Activity package=${activity.packageName}; expected=$expected")
            }
        }

        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (activity === adActivity) adActivity = null
        }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    }

    init {
        app.registerActivityLifecycleCallbacks(lifecycle)
    }

    fun startWatchingForClose(timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        stop()
        adPackageName = adActivity?.packageName
        prefs.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putLong(KEY_ARMED_AT, SystemClock.elapsedRealtime())
            .putLong(KEY_LAST_CLICK, 0L)
            .putString(KEY_AD_PACKAGE, adPackageName)
            .putString(KEY_LAST_RESULT, "MAX ad shown; waiting for black-content detection")
            .apply()

        onLog("CAS rewarded показано; включено наблюдение за MAX.")
        Log.i(TAG, "MAX ad observation started; package=${adPackageName ?: "pending"}")
        val startedAt = SystemClock.elapsedRealtime()
        val watcher = object : Runnable {
            override fun run() {
                if (!prefs.getBoolean(KEY_ACTIVE, false)) return
                if (SystemClock.elapsedRealtime() - startedAt >= timeoutMs) {
                    onLog("Истекло время наблюдения за MAX.")
                    stop()
                    return
                }
                main.postDelayed(this, WATCH_INTERVAL_MS)
            }
        }
        timeout = watcher
        main.postDelayed(watcher, WATCH_INTERVAL_MS)
    }

    fun stop() {
        timeout?.let(main::removeCallbacks)
        timeout = null
        prefs.edit()
            .putBoolean(KEY_ACTIVE, false)
            .remove(KEY_AD_PACKAGE)
            .putString(KEY_LAST_RESULT, "MAX observation stopped")
            .apply()
        adPackageName = null
    }

    fun dispose() {
        stop()
        app.unregisterActivityLifecycleCallbacks(lifecycle)
    }

    companion object {
        const val PREFS = "max_ad_session"
        const val KEY_ACTIVE = "active"
        const val KEY_LAST_CLICK = "last_accessibility_click"
        const val KEY_LAST_RESULT = "last_result"
        const val KEY_AD_PACKAGE = "ad_package"
        const val KEY_ARMED_AT = "armed_at"
        private const val TAG = "AdsClient.AutoClose"
        private const val MAX_ACTIVITY_PREFIX = "com.applovin.adview.AppLovinFullscreen"
        private const val WATCH_INTERVAL_MS = 1_000L
        private const val DEFAULT_TIMEOUT_MS = 180_000L
    }
}
