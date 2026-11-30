package ru.definitly.adsclient

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.cleveradssolutions.sdk.AdContentInfo
import com.cleveradssolutions.sdk.AdFormat
import com.cleveradssolutions.sdk.screen.CASRewarded
import com.cleveradssolutions.sdk.screen.ScreenAdContentCallback
import com.cleversolutions.ads.AdError
import com.cleversolutions.ads.android.CAS

/**
 * CAS mediation wrapper.
 *
 * The CAS ID is read from the selected original APK's manifest package name.
 * Debug builds use CAS test-ad mode; live inventory is only enabled in release.
 */
class CasRewardedAds(
    private val activity: Activity,
    private val casId: String,
    private val userId: String
) : RewardedAds {

    private val handler = Handler(Looper.getMainLooper())
    private var rewarded: CASRewarded? = null
    private var ready = false
    private var initializing = false
    private var readyCallback: ((Boolean) -> Unit)? = null
    private var diagnosticCallback: ((String) -> Unit)? = null
    private var rewardCallback: ((RewardProof) -> Unit)? = null
    private var closedCallback: (() -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null
    private var retryAttempt = 0

    private fun log(message: String) {
        Log.i("AdsClient.CAS", message)
        diagnosticCallback?.invoke(message)
    }

    private val contentCallback = object : ScreenAdContentCallback() {
        override fun onAdLoaded(ad: AdContentInfo) {
            ready = true
            retryAttempt = 0
            diagnosticCallback?.invoke("CAS REWARDED LOADED")
            readyCallback?.invoke(true)
        }

        override fun onAdFailedToLoad(format: AdFormat, error: AdError) {
            ready = false
            diagnosticCallback?.invoke("CAS LOAD FAILED | format=$format | error=$error | message=${error.message}")
            readyCallback?.invoke(false)
            scheduleReload()
        }

        override fun onAdFailedToShow(format: AdFormat, error: AdError) {
            ready = false
            val message = error.message.ifBlank { "CAS failed to show Rewarded" }
            diagnosticCallback?.invoke("CAS SHOW FAILED | format=$format | error=$error | $message")
            errorCallback?.invoke(message)
            clearShowCallbacks()
            scheduleReload()
        }

        override fun onAdShowed(ad: AdContentInfo) {
            diagnosticCallback?.invoke("CAS REWARDED SHOWN")
        }

        override fun onAdClicked(ad: AdContentInfo) {
            diagnosticCallback?.invoke("CAS REWARDED CLICKED")
        }

        override fun onAdDismissed(ad: AdContentInfo) {
            ready = false
            diagnosticCallback?.invoke("CAS REWARDED DISMISSED")
            closedCallback?.invoke()
            clearShowCallbacks()
            readyCallback?.invoke(false)
            load()
        }
    }

    fun setDiagnosticListener(listener: (String) -> Unit) {
        diagnosticCallback = listener
    }

    override fun initialize(onReady: (Boolean) -> Unit) {
        readyCallback = onReady
        if (initializing) return
        initializing = true
        diagnosticCallback?.invoke("CAS INIT START | casId=$casId | userId=present | testMode=${BuildConfig.DEBUG}")

        try {
            require(userId.isNotBlank()) { "AdsCoin account ID is required for reward attribution" }
            // CAS 4.8.x forwards targetingOptions.userID to supported network
            // server-side reward verification callbacks (including AppLovin MAX).
            CAS.targetingOptions.userID = userId
            CAS.buildManager()
                .withCasId(casId)
                .withTestAdMode(BuildConfig.DEBUG)
                .withCompletionListener { config ->
                    if (config.error == null) {
                        // Re-apply after initialization so CAS uses the account ID
                        // for server-side verification on the active mediation manager.
                        CAS.targetingOptions.userID = userId
                        diagnosticCallback?.invoke("CAS INIT SUCCESS | SDK 4.8.3 | SSV user ID configured")
                        val ad = CASRewarded(casId)
                        ad.contentCallback = contentCallback
                        ad.isAutoloadEnabled = false
                        rewarded = ad
                        initializing = false
                        load()
                    } else {
                        val message = config.error.toString()
                        diagnosticCallback?.invoke("CAS INIT FAILED | ${config.error} | $message")
                        initializing = false
                        ready = false
                        readyCallback?.invoke(false)
                    }
                }
                .build(activity)
        } catch (error: Exception) {
            initializing = false
            ready = false
            val message = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            diagnosticCallback?.invoke("CAS INIT EXCEPTION | $message")
            readyCallback?.invoke(false)
        }
    }

    override fun isReady(): Boolean = ready

    override fun show(
        onRewarded: (RewardProof) -> Unit,
        onClosed: () -> Unit,
        onError: (String) -> Unit
    ) {
        val ad = rewarded
        if (ad == null || !ready) {
            onError("CAS Rewarded ещё не готово")
            return
        }
        rewardCallback = onRewarded
        closedCallback = onClosed
        errorCallback = onError
        ready = false
        readyCallback?.invoke(false)
        try {
            ad.show(activity) {
                diagnosticCallback?.invoke("CAS REWARD CALLBACK")
                rewardCallback?.invoke(
                    RewardProof(
                        network = "CAS mediation",
                        placement = "Rewarded",
                        amount = 0,
                        label = "confirmed"
                    )
                )
                rewardCallback = null
            }
        } catch (error: Exception) {
            val message = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            diagnosticCallback?.invoke("CAS SHOW EXCEPTION | $message")
            errorCallback?.invoke(message)
            clearShowCallbacks()
            load()
        }
    }

    private fun load() {
        val ad = rewarded ?: return
        try {
            ad.load(activity)
            diagnosticCallback?.invoke("CAS REWARDED LOAD REQUEST")
        } catch (error: Exception) {
            diagnosticCallback?.invoke(
                "CAS LOAD EXCEPTION | ${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            )
            scheduleReload()
        }
    }

    private fun scheduleReload() {
        val delay = (5_000L * (1L shl retryAttempt.coerceAtMost(4))).coerceAtMost(60_000L)
        retryAttempt++
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ load() }, delay)
        diagnosticCallback?.invoke("CAS RETRY SCHEDULED | ${delay}ms")
    }

    private fun clearShowCallbacks() {
        rewardCallback = null
        closedCallback = null
        errorCallback = null
    }

    fun dispose() {
        handler.removeCallbacksAndMessages(null)
        ready = false
        initializing = false
        readyCallback = null
        diagnosticCallback = null
        clearShowCallbacks()
        rewarded = null
    }
}
