package ru.definitly.adsclient

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.applovin.mediation.MaxAd
import com.applovin.mediation.MaxError
import com.applovin.mediation.MaxReward
import com.applovin.mediation.ads.MaxRewardedAd
import com.applovin.sdk.AppLovinMediationProvider
import com.applovin.sdk.AppLovinSdk
import com.applovin.sdk.AppLovinSdkInitializationConfiguration
import kotlin.math.min

/**
 * Official AppLovin MAX rewarded implementation.
 * Use only Ad Unit IDs created for this app in the publisher's own MAX account.
 */
class AppLovinMaxRewardedAds(
    private val activity: Activity
) : RewardedAds, com.applovin.mediation.MaxRewardedAdListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var rewardedAd: MaxRewardedAd? = null
    private var retryAttempt = 0
    private var readyCallback: ((Boolean) -> Unit)? = null
    private var rewardCallback: ((RewardProof) -> Unit)? = null
    private var closedCallback: (() -> Unit)? = null
    private var errorCallback: ((String) -> Unit)? = null
    private var initialized = false
    private var initializationInProgress = false
    private val initializationCallbacks = mutableListOf<(Boolean) -> Unit>()
    private var initializationTimeoutRunnable: Runnable? = null
    private var diagnosticCallback: ((String) -> Unit)? = null
    private var batchIds: List<String> = emptyList()
    private var batchIndex = 0
    private var batchResultCallback: ((String) -> Unit)? = null
    private var activeBatchAdUnitId: String? = null
    private var batchTimeoutRunnable: Runnable? = null

    fun setDiagnosticListener(listener: (String) -> Unit) { diagnosticCallback = listener }

    override fun initialize(onReady: (Boolean) -> Unit) {
        readyCallback = onReady
        if (BuildConfig.APPLOVIN_REWARDED_AD_UNIT_ID.isBlank()) {
            onReady(false)
            diagnosticCallback?.invoke("CONFIG ERROR | APPLOVIN_REWARDED_AD_UNIT_ID не задан; можно импортировать список ID из файла")
            return
        }
        ensureSdkInitialized { success ->
            if (!success) {
                onReady(false)
                return@ensureSdkInitialized
            }
            setActiveAdUnit(BuildConfig.APPLOVIN_REWARDED_AD_UNIT_ID)
            loadAd()
        }
    }

    private fun ensureSdkInitialized(callback: (Boolean) -> Unit) {
        if (BuildConfig.APPLOVIN_SDK_KEY.isBlank()) {
            diagnosticCallback?.invoke("INIT ERROR | APPLOVIN_SDK_KEY не задан")
            callback(false)
            return
        }
        if (initialized) {
            callback(true)
            return
        }

        // Coalesce concurrent initialize() and file-test requests into one SDK init.
        initializationCallbacks += callback
        if (initializationInProgress) {
            diagnosticCallback?.invoke("SDK INIT | request joined existing initialization")
            return
        }
        initializationInProgress = true
        diagnosticCallback?.invoke("SDK INIT START | package=${activity.packageName} | SDK key configured")

        val timeout = Runnable {
            completeSdkInitialization(
                success = false,
                message = "SDK INIT TIMEOUT | AppLovin did not invoke its initialization callback within 30 seconds"
            )
        }
        initializationTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, 30_000L)

        try {
            val initConfig = AppLovinSdkInitializationConfiguration
                .builder(BuildConfig.APPLOVIN_SDK_KEY)
                .setMediationProvider(AppLovinMediationProvider.MAX)
                .build()
            AppLovinSdk.getInstance(activity).initialize(initConfig) {
                completeSdkInitialization(
                    success = true,
                    message = "SDK INITIALIZED | AppLovin MAX SDK"
                )
            }
        } catch (error: Exception) {
            completeSdkInitialization(
                success = false,
                message = "SDK INIT EXCEPTION | ${error.javaClass.simpleName}: ${error.message.orEmpty()}"
            )
        }
    }

    private fun completeSdkInitialization(success: Boolean, message: String) {
        if (!initializationInProgress) return
        initializationInProgress = false
        initializationTimeoutRunnable?.let(mainHandler::removeCallbacks)
        initializationTimeoutRunnable = null
        initialized = success
        diagnosticCallback?.invoke(message)
        val callbacks = initializationCallbacks.toList()
        initializationCallbacks.clear()
        callbacks.forEach { it(success) }
    }

    private fun setActiveAdUnit(adUnitId: String) {
        rewardedAd = MaxRewardedAd.getInstance(adUnitId, activity).also { it.setListener(this) }
        retryAttempt = 0
        diagnosticCallback?.invoke("ACTIVE AD UNIT | $adUnitId")
    }

    /**
     * Sequentially load each ID supplied in a local text file. This only tests IDs
     * the user is authorized to use; it never clicks or displays the ads.
     */
    fun testAdUnitIds(ids: List<String>, onResult: (String) -> Unit, onFinished: () -> Unit) {
        if (batchResultCallback != null) {
            onResult("ОШИБКА | Предыдущая проверка ещё выполняется")
            return
        }
        val cleanIds = ids.map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .distinct()
        if (cleanIds.isEmpty()) {
            onResult("ОШИБКА | В файле нет Ad Unit ID")
            return
        }
        batchIds = cleanIds
        batchIndex = 0
        batchResultCallback = onResult
        batchFinishedCallback = onFinished
        diagnosticCallback?.invoke("FILE TEST | Загружено ID: ${cleanIds.size}")
        ensureSdkInitialized { success ->
            if (!success) {
                onResult("ОШИБКА | Не удалось инициализировать MAX SDK; проверьте APPLOVIN_SDK_KEY")
                batchResultCallback = null
                batchFinishedCallback = null
                batchIds = emptyList()
                activeBatchAdUnitId = null
                cancelBatchTimeout()
                onFinished()
            } else {
                loadNextBatchId(onFinished)
            }
        }
    }

    private fun loadNextBatchId(onFinished: () -> Unit) {
        if (batchIndex >= batchIds.size) {
            diagnosticCallback?.invoke("FILE TEST COMPLETE | Проверено ID: ${batchIds.size}")
            batchResultCallback = null
            batchFinishedCallback = null
            batchIds = emptyList()
            activeBatchAdUnitId = null
            cancelBatchTimeout()
            if (BuildConfig.APPLOVIN_REWARDED_AD_UNIT_ID.isNotBlank()) {
                setActiveAdUnit(BuildConfig.APPLOVIN_REWARDED_AD_UNIT_ID)
                loadAd()
            } else {
                rewardedAd = null
                readyCallback?.invoke(false)
            }
            onFinished()
            return
        }
        val id = batchIds[batchIndex]
        activeBatchAdUnitId = id
        diagnosticCallback?.invoke("FILE TEST ${batchIndex + 1}/${batchIds.size} | LOAD START | $id")
        setActiveAdUnit(id)
        cancelBatchTimeout()
        val timeout = Runnable {
            finishBatchItem(id, "TIMEOUT | $id | MAX не вернул результат загрузки за 30 секунд")
        }
        batchTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, 30_000L)
        loadAd()
    }

    private fun cancelBatchTimeout() {
        batchTimeoutRunnable?.let(mainHandler::removeCallbacks)
        batchTimeoutRunnable = null
    }

    private fun finishBatchItem(expectedAdUnitId: String, result: String) {
        if (batchResultCallback == null || activeBatchAdUnitId != expectedAdUnitId) return
        cancelBatchTimeout()
        batchResultCallback?.invoke(result)
        activeBatchAdUnitId = null
        batchIndex++
        mainHandler.postDelayed({
            // onFinished is supplied by the UI and kept for the duration of this batch.
            loadNextBatchId(batchFinishedCallback ?: {})
        }, 500L)
    }

    private var batchFinishedCallback: (() -> Unit)? = null

    override fun isReady(): Boolean = rewardedAd?.isReady == true

    override fun show(
        onRewarded: (RewardProof) -> Unit,
        onClosed: () -> Unit,
        onError: (String) -> Unit
    ) {
        val ad = rewardedAd
        if (batchResultCallback != null) {
            onError("Идёт проверка Ad Unit ID из файла")
            return
        }
        if (ad == null || !ad.isReady) {
            onError("Rewarded-реклама ещё не готова")
            return
        }
        rewardCallback = onRewarded
        closedCallback = onClosed
        errorCallback = onError
        readyCallback?.invoke(false)
        ad.showAd()
    }

    private fun loadAd() { rewardedAd?.loadAd() }

    override fun onAdLoaded(ad: MaxAd) {
        retryAttempt = 0
        val message = "AD LOADED | unit=${ad.adUnitId} | network=${ad.networkName} | format=${ad.format}"
        diagnosticCallback?.invoke(message)
        if (batchResultCallback != null) {
            if (ad.adUnitId != activeBatchAdUnitId) {
                diagnosticCallback?.invoke("FILE TEST | IGNORE STALE LOAD CALLBACK | received=${ad.adUnitId} | expected=${activeBatchAdUnitId}")
                return
            }
            finishBatchItem(ad.adUnitId, "УСПЕХ | ${ad.adUnitId} | сеть=${ad.networkName} | формат=${ad.format}")
        } else {
            readyCallback?.invoke(true)
        }
    }

    override fun onAdLoadFailed(adUnitId: String, error: MaxError) {
        val message = "LOAD FAILED | unit=$adUnitId | code=${error.code} | message=${error.message}"
        diagnosticCallback?.invoke("$message | retry=${retryAttempt + 1}")
        if (batchResultCallback != null) {
            if (adUnitId != activeBatchAdUnitId) {
                diagnosticCallback?.invoke("FILE TEST | IGNORE STALE FAILURE CALLBACK | received=$adUnitId | expected=${activeBatchAdUnitId}")
                return
            }
            finishBatchItem(adUnitId, "ОШИБКА | $adUnitId | code=${error.code} | ${error.message}")
            return
        }
        readyCallback?.invoke(false)
        retryAttempt++
        val exponent = min(6, retryAttempt)
        mainHandler.postDelayed({ loadAd() }, 1_000L * (1L shl exponent))
    }

    override fun onAdDisplayFailed(ad: MaxAd, error: MaxError) {
        diagnosticCallback?.invoke("DISPLAY FAILED | unit=${ad.adUnitId} | code=${error.code} | message=${error.message}")
        errorCallback?.invoke(error.message.takeIf { it.isNotBlank() } ?: "AppLovin не смог показать рекламу")
        clearShowCallbacks()
        loadAd()
    }

    override fun onAdDisplayed(ad: MaxAd) { diagnosticCallback?.invoke("AD DISPLAYED | unit=${ad.adUnitId} | network=${ad.networkName}") }
    override fun onAdClicked(ad: MaxAd) { diagnosticCallback?.invoke("AD CLICKED | unit=${ad.adUnitId}") }

    override fun onAdHidden(ad: MaxAd) {
        diagnosticCallback?.invoke("AD HIDDEN | unit=${ad.adUnitId}")
        closedCallback?.invoke()
        clearShowCallbacks()
        readyCallback?.invoke(false)
        loadAd()
    }

    override fun onUserRewarded(ad: MaxAd, reward: MaxReward) {
        rewardCallback?.invoke(
            RewardProof(
                network = ad.networkName.orEmpty(),
                placement = ad.placement.orEmpty(),
                amount = reward.amount,
                label = reward.label.orEmpty()
            )
        )
        rewardCallback = null
    }

    private fun clearShowCallbacks() {
        rewardCallback = null
        closedCallback = null
        errorCallback = null
    }

    fun dispose() {
        mainHandler.removeCallbacksAndMessages(null)
        initializationInProgress = false
        initializationTimeoutRunnable = null
        initializationCallbacks.clear()
        clearShowCallbacks()
        readyCallback = null
        diagnosticCallback = null
        batchResultCallback = null
        batchFinishedCallback = null
        activeBatchAdUnitId = null
        cancelBatchTimeout()
    }
}
