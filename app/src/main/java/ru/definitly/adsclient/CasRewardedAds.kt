package ru.definitly.adsclient

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.cleveradssolutions.sdk.AdContentInfo
import com.cleveradssolutions.sdk.AdFormat
import com.cleveradssolutions.sdk.OnAdImpressionListener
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
    private val autoCloser = AdAutoCloser(activity.application)
    private var rewarded: CASRewarded? = null
    private var ready = false
    private var loading = false
    private var showing = false
    private var initializing = false
    private var disposed = false
    private var initializationAttempt = 0
    private var initializationTimeout: Runnable? = null
    private var readyCallback: ((Boolean) -> Unit)? = null
    private var diagnosticCallback: ((String) -> Unit)? = null
    private var rewardCallback: ((RewardProof) -> Unit)? = null
    private var closedCallback: (() -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null
    private var retryAttempt = 0
    private var loadTimeout: Runnable? = null
    private var lastImpressionRevenue: Double? = null

    private fun log(message: String) {
        Log.i("AdsClient.CAS", message)
        diagnosticCallback?.invoke(message)
    }

    private fun recordImpressionRevenue(info: AdContentInfo, event: String) {
        val revenue = info.revenue
        if (revenue.isFinite() && revenue > 0.0) {
            lastImpressionRevenue = revenue
            log("CAS ${event} | revenue=${revenue}")
        } else {
            log("CAS ${event} | no usable bid revenue | revenue=${revenue}")
        }
    }

    private val contentCallback = object : ScreenAdContentCallback() {
        override fun onAdLoaded(ad: AdContentInfo) {
            cancelLoadTimeout()
            loading = false
            ready = true
            retryAttempt = 0
            log("CAS REWARDED LOADED")
            readyCallback?.invoke(true)
        }

        override fun onAdFailedToLoad(format: AdFormat, error: AdError) {
            cancelLoadTimeout()
            loading = false
            ready = false
            log("CAS LOAD FAILED | format=$format | error=$error | message=${error.message}")
            readyCallback?.invoke(false)
            scheduleReload()
        }

        override fun onAdFailedToShow(format: AdFormat, error: AdError) {
            autoCloser.stop()
            showing = false
            loading = false
            ready = false
            val message = error.message.ifBlank { "CAS failed to show Rewarded" }
            log("CAS SHOW FAILED | format=$format | error=$error | $message")
            errorCallback?.invoke(message)
            clearShowCallbacks()
            scheduleReload()
        }

        override fun onAdShowed(ad: AdContentInfo) {
            showing = true
            autoCloser.startWatchingForClose()
            recordImpressionRevenue(ad, "REWARDED SHOWN")
            // Give Android time to create the SDK fullscreen task before resizing it.
            handler.postDelayed({ FreeformWindowController.moveMaxToSeparateWindow() }, 700L)
        }

        override fun onAdClicked(ad: AdContentInfo) {
            log("CAS REWARDED CLICKED")
        }

        override fun onAdDismissed(ad: AdContentInfo) {
            autoCloser.stop()
            showing = false
            loading = false
            ready = false
            log("CAS REWARDED DISMISSED")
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
        if (disposed) disposed = false
        if (rewarded != null) {
            log("CAS INIT SKIPPED | manager already initialized; checking Rewarded load")
            load()
            return
        }
        if (initializing) {
            log("CAS INIT SKIPPED | already initializing")
            return
        }
        initializing = true
        val attempt = ++initializationAttempt
        log("CAS INIT START | attempt=$attempt | casId=$casId | userId=present | testMode=${BuildConfig.DEBUG}")

        try {
            require(userId.isNotBlank()) { "AdsCoin account ID is required for reward attribution" }
            log("CAS INIT STEP | userId validation passed")
            // CAS 4.8.x forwards targetingOptions.userID to supported network
            // server-side reward verification callbacks (including AppLovin MAX).
            CAS.targetingOptions.userID = userId
            log("CAS INIT STEP | targeting user ID configured")

            val managerBuilder = CAS.buildManager()
            log("CAS INIT STEP | buildManager() returned")

            managerBuilder
                .withCasId(casId)
                .withTestAdMode(BuildConfig.DEBUG)
                .withCompletionListener { config ->
                    if (disposed || attempt != initializationAttempt) {
                        log("CAS INIT CALLBACK IGNORED | stale attempt=$attempt current=$initializationAttempt")
                        return@withCompletionListener
                    }
                    cancelInitializationTimeout()
                    log("CAS INIT CALLBACK | completion listener invoked | attempt=$attempt")
                    if (config.error == null) {
                        // Re-apply after initialization so CAS uses the account ID
                        // for server-side verification on the active mediation manager.
                        CAS.targetingOptions.userID = userId
                        log("CAS INIT SUCCESS | SDK 4.8.3 | SSV user ID configured")
                        val ad = CASRewarded(casId)
                        ad.contentCallback = contentCallback
                        ad.onImpressionListener = OnAdImpressionListener { info ->
                            recordImpressionRevenue(info, "REWARDED IMPRESSION")
                        }
                        ad.isAutoloadEnabled = false
                        rewarded = ad
                        initializing = false
                        log("CAS INIT STEP | Rewarded object created")
                        load()
                        load()
                    } else {
                        val message = config.error.toString()
                        log("CAS INIT FAILED | $message")
                        initializing = false
                        ready = false
                        readyCallback?.invoke(false)
                    }
                }

            log("CAS INIT STEP | calling build(activity)")
            // CAS initialization belongs to the application process, not to a
            // particular Activity instance. The official CAS Android sample also
            // initializes its manager from Application.onCreate().
            managerBuilder.build(activity.application)
            log("CAS INIT STEP | build(application) returned")

            cancelInitializationTimeout()
            val timeout = Runnable {
                initializationTimeout = null
                if (!disposed && initializing && attempt == initializationAttempt) {
                    // Invalidate a late callback so it cannot overwrite a newer attempt.
                    initializationAttempt++
                    initializing = false
                    ready = false
                    log("CAS INIT TIMEOUT | completion listener has not fired after 30s | attempt=$attempt")
                    readyCallback?.invoke(false)
                }
            }
            initializationTimeout = timeout
            handler.postDelayed(timeout, 30_000L)
        } catch (error: Exception) {
            cancelInitializationTimeout()
            initializing = false
            ready = false
            val message = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            log("CAS INIT EXCEPTION | $message")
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
        showing = true
        lastImpressionRevenue = null
        closedCallback = onClosed
        errorCallback = onError
        ready = false
        readyCallback?.invoke(false)
        try {
            ad.show(activity) {
                val revenue = lastImpressionRevenue
                log("CAS REWARD CALLBACK | impressionRevenue=${revenue ?: "unavailable"}")
                rewardCallback?.invoke(
                    RewardProof(
                        network = "CAS mediation",
                        placement = "Rewarded",
                        amount = 0,
                        label = "confirmed",
                        adPrice = revenue
                    )
                )
                rewardCallback = null
            }
        } catch (error: Exception) {
            autoCloser.stop()
            showing = false
            val message = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            log("CAS SHOW EXCEPTION | $message")
            errorCallback?.invoke(message)
            clearShowCallbacks()
            load()
        }
    }

    private fun cancelLoadTimeout() {
        loadTimeout?.let(handler::removeCallbacks)
        loadTimeout = null
    }

    private fun cancelInitializationTimeout() {
        initializationTimeout?.let(handler::removeCallbacks)
        initializationTimeout = null
    }

    /** Called when the host Activity returns to the foreground. */
    fun onHostResumed() {
        if (rewarded == null && !initializing) {
            log("CAS RESUME CHECK | manager missing; retrying initialization")
            val callback = readyCallback
            if (callback != null) initialize(callback)
            return
        }
        if (ready || loading || showing || initializing) {
            log("CAS RESUME CHECK | no reload needed | ready=$ready loading=$loading showing=$showing initializing=$initializing")
            return
        }
        log("CAS RESUME CHECK | Rewarded is idle; requesting a fresh load")
        load()
    }

    private fun load() {
        val ad = rewarded ?: return
        if (ready || loading || showing) {
            log("CAS LOAD SKIPPED | ready=$ready loading=$loading showing=$showing")
            return
        }
        loading = true
        cancelLoadTimeout()
        val timeout = Runnable {
            loadTimeout = null
            if (!ready) {
                loading = false
                log("CAS LOAD TIMEOUT | no loaded/failed callback after 30s")
                readyCallback?.invoke(false)
                scheduleReload()
            }
        }
        loadTimeout = timeout
        handler.postDelayed(timeout, 30_000L)
        try {
            log("CAS REWARDED LOAD START")
            ad.load(activity)
            log("CAS REWARDED LOAD REQUEST")
        } catch (error: Exception) {
            loading = false
            cancelLoadTimeout()
            log(
                "CAS LOAD EXCEPTION | ${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            )
            scheduleReload()
        }
    }

    private fun scheduleReload() {
        loading = false
        val delay = (5_000L * (1L shl retryAttempt.coerceAtMost(4))).coerceAtMost(60_000L)
        retryAttempt++
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ load() }, delay)
        log("CAS RETRY SCHEDULED | ${delay}ms")
    }

    private fun clearShowCallbacks() {
        rewardCallback = null
        closedCallback = null
        errorCallback = null
    }

    fun dispose() {
        disposed = true
        initializationAttempt++
        cancelInitializationTimeout()
        autoCloser.dispose()
        handler.removeCallbacksAndMessages(null)
        loadTimeout = null
        ready = false
        loading = false
        showing = false
        initializing = false
        readyCallback = null
        diagnosticCallback = null
        clearShowCallbacks()
        rewarded = null
    }
}
