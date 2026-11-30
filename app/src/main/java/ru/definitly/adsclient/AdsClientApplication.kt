package ru.definitly.adsclient

import android.app.Activity
import android.app.Application
import android.content.Context
import android.util.Log
import android.view.WindowManager
import java.util.WeakHashMap

/**
 * Applies the selected screen-power mode to AdsClient and MAX fullscreen windows.
 * Ported from AdReverseEngineering with AdsClient-specific preference names.
 */
class AdsClientApplication : Application(), Application.ActivityLifecycleCallbacks {

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityResumed(activity: Activity) {
        ScreenPowerController.onResumed(activity, this)

        if (activity.javaClass.name in MAX_FULLSCREEN_ACTIVITIES) {
            activity.window.decorView.post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                ScreenPowerController.applyToActivity(activity, this)
                Log.i(
                    TAG,
                    "MAX Activity resumed: ${activity.javaClass.name}, " +
                        "multiWindow=${activity.isInMultiWindowMode}, " +
                        "pip=${activity.isInPictureInPictureMode}, " +
                        "viewSize=${activity.window.decorView.width}x${activity.window.decorView.height}"
                )
            }
        }
    }

    override fun onActivityPaused(activity: Activity) {
        ScreenPowerController.onPaused(activity)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val TAG = "AdsClient.MAX.Window"
        val MAX_FULLSCREEN_ACTIVITIES = setOf(
            "com.applovin.adview.AppLovinFullscreenActivity",
            "com.applovin.adview.AppLovinFullscreenImmersiveActivity"
        )
    }
}

/** Window-level display control; no global brightness permission is required. */
internal object ScreenPowerController {
    const val PREFS_NAME = "adsclient_screen_power"
    const val KEY_SCREEN_MODE = "screen_power_mode"
    const val SCREEN_MODE_DIM = "dim"
    const val SCREEN_MODE_OFF = "screen_off"

    private val resumedActivities = WeakHashMap<Activity, Unit>()

    fun onResumed(activity: Activity, context: Application) {
        synchronized(resumedActivities) {
            resumedActivities[activity] = Unit
        }
        applyToActivity(activity, context)
    }

    fun onPaused(activity: Activity) {
        synchronized(resumedActivities) {
            resumedActivities.remove(activity)
        }
    }

    fun applyModeToResumedActivities(context: Application, mode: String) {
        val activities = synchronized(resumedActivities) {
            resumedActivities.keys.toList()
        }
        activities.forEach { activity ->
            if (!activity.isFinishing && !activity.isDestroyed) {
                apply(activity, mode)
            }
        }
    }

    fun applyToActivity(activity: Activity, context: Context) {
        val mode = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SCREEN_MODE, SCREEN_MODE_DIM) ?: SCREEN_MODE_DIM
        apply(activity, mode)
    }

    private fun apply(activity: Activity, mode: String) {
        val window = activity.window
        val params = window.attributes
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        params.screenBrightness = when (mode) {
            SCREEN_MODE_OFF -> 0.0f
            else -> 0.025f
        }
        window.attributes = params
        Log.d(TAG, "screen mode=$mode applied to ${activity.javaClass.simpleName}")
    }

    private const val TAG = "AdsClient.ScreenPower"
}
