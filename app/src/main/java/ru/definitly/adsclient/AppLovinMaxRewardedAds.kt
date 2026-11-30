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
 *
 * SDK key and MAX ad unit ID must belong to the AdsClient app in your own MAX account.
 * Do not use identifiers copied from another publisher's APK.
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

    override fun initialize(onReady: (Boolean) -> Unit) {
        readyCallback = onReady

        if (BuildConfig.APPLOVIN_SDK_KEY.isBlank()) {
            onReady(false)
            errorCallback?.invoke("Не задан APPLOVIN_SDK_KEY")
            return
        }
        if (BuildConfig.APPLOVIN_REWARDED_AD_UNIT_ID.isBlank()) {
            onReady(false)
            errorCallback?.invoke("Не задан APPLOVIN_REWARDED_AD_UNIT_ID")
            return
        }
        if (initialized) {
            loadAd()
            return
        }

        val initConfig = AppLovinSdkInitializationConfiguration
            .builder(BuildConfig.APPLOVIN_SDK_KEY)
            .setMediationProvider(AppLovinMediationProvider.MAX)
            .build()

        AppLovinSdk.getInstance(activity).initialize(initConfig) {
            initialized = true
            rewardedAd = MaxRewardedAd.getInstance(
                BuildConfig.APPLOVIN_REWARDED_AD_UNIT_ID,
                activity
            ).also { it.setListener(this) }
            loadAd()
        }
    }

    override fun isReady(): Boolean = rewardedAd?.isReady == true

    override fun show(
        onRewarded: (RewardProof) -> Unit,
        onClosed: () -> Unit,
        onError: (String) -> Unit
    ) {
        val ad = rewardedAd
        if (ad == null || !ad.isReady) {
            onError("Rewarded-реклама ещё не готова")
            return
        }

        rewardCallback = onRewarded
        closedCallback = onClosed
        errorCallback = onError
        readyCallback?.invoke(false)
        ad.showAd(activity)
    }

    private fun loadAd() {
        rewardedAd?.loadAd()
    }

    override fun onAdLoaded(ad: MaxAd) {
        retryAttempt = 0
        readyCallback?.invoke(true)
    }

    override fun onAdLoadFailed(adUnitId: String?, error: MaxError?) {
        readyCallback?.invoke(false)
        retryAttempt++
        val exponent = min(6, retryAttempt)
        val delayMillis = 1_000L * (1L shl exponent)
        mainHandler.postDelayed({ loadAd() }, delayMillis)
    }

    override fun onAdDisplayFailed(ad: MaxAd?, error: MaxError?) {
        errorCallback?.invoke(
            error?.message?.takeIf { it.isNotBlank() }
                ?: "AppLovin не смог показать рекламу"
        )
        clearShowCallbacks()
        loadAd()
    }

    override fun onAdDisplayed(ad: MaxAd) = Unit

    override fun onAdClicked(ad: MaxAd) = Unit

    override fun onAdHidden(ad: MaxAd) {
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
        clearShowCallbacks()
        readyCallback = null
    }
}
