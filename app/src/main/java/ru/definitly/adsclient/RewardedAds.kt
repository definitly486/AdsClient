package ru.definitly.adsclient

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.applovin.mediation.MaxAd
import com.applovin.mediation.MaxAdRevenueListener
import com.applovin.mediation.MaxError
import com.applovin.mediation.MaxReward
import com.applovin.mediation.MaxRewardedAdListener
import com.applovin.mediation.ads.MaxRewardedAd
import com.applovin.sdk.AppLovinMediationProvider
import com.applovin.sdk.AppLovinSdk
import com.applovin.sdk.AppLovinSdkInitializationConfiguration
import kotlin.math.min
import kotlin.math.pow

/**
 * AppLovin MAX Rewarded integration.
 *
 * Only the AppLovin MAX SDK is included in Gradle. No mediation adapters for
 * AdMob, Meta, Unity Ads, or other networks are bundled by this project.
 */
class AppLovinMaxRewardedAds(
    private val activity: Activity,
    sdkKey: String,
    private val adUnitId: String,
    private val onState: (ready: Boolean, message: String) -> Unit,
    private val onRewarded: (RewardProof) -> Unit
) : MaxRewardedAdListener, MaxAdRevenueListener {

    private val handler = Handler(Looper.getMainLooper())
    private var rewardedAd: MaxRewardedAd? = null
    private var retryAttempt = 0
    @Volatile private var released = false

    init {
        val initialization = AppLovinSdkInitializationConfiguration
            .builder(sdkKey, activity)
            .setMediationProvider(AppLovinMediationProvider.MAX)
            .setAdUnitIds(listOf(adUnitId))
            .build()

        onState(false, "Инициализация AppLovin MAX…")
        AppLovinSdk.getInstance(activity).initialize(initialization) {
            if (released) return@initialize

            val ad = MaxRewardedAd.getInstance(adUnitId, activity)
            rewardedAd = ad
            ad.setListener(this)
            ad.setRevenueListener(this)
            onState(false, "MAX инициализирован, загружаем Rewarded…")
            ad.loadAd()
        }
    }

    fun isReady(): Boolean = rewardedAd?.isReady == true

    fun show(): Boolean {
        val ad = rewardedAd ?: return false
        if (!ad.isReady) return false
        onState(false, "Рекламное видео запущено…")
        ad.showAd(activity)
        return true
    }

    fun release() {
        released = true
        handler.removeCallbacksAndMessages(null)
        rewardedAd?.setListener(null)
        rewardedAd?.setRevenueListener(null)
        rewardedAd = null
    }

    override fun onAdLoaded(ad: MaxAd) {
        if (released) return
        retryAttempt = 0
        onState(true, "Rewarded готово к показу.")
    }

    override fun onAdLoadFailed(adUnitId: String, error: MaxError) {
        if (released) return
        onState(false, "Не удалось загрузить рекламу: ${error.message}")
        scheduleRetry()
    }

    override fun onAdDisplayFailed(ad: MaxAd, error: MaxError) {
        if (released) return
        onState(false, "Не удалось показать рекламу: ${error.message}. Повторная загрузка…")
        rewardedAd?.loadAd()
    }

    override fun onAdDisplayed(ad: MaxAd) {
        if (!released) onState(false, "Видео воспроизводится…")
    }

    override fun onAdClicked(ad: MaxAd) = Unit

    override fun onAdHidden(ad: MaxAd) {
        if (released) return
        onState(false, "Видео закрыто. Загружаем следующее…")
        rewardedAd?.loadAd()
    }

    override fun onUserRewarded(ad: MaxAd, reward: MaxReward) {
        if (released) return

        // MAX reports exact for real-time auction results; estimated and
        // publisher_defined are mapped to Floor. Unknown/test precision uses
        // Floor with zero revenue because MAX does not provide a usable value.
        val precision = ad.revenuePrecision.orEmpty()
        val priceType = if (precision == "exact") "Bid" else "Floor"
        val revenue = ad.revenue.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

        onRewarded(
            RewardProof(
                adPriceType = priceType,
                adPrice = revenue,
                revenuePrecision = precision,
                network = ad.networkName.orEmpty(),
                placement = ad.placement.orEmpty()
            )
        )
        onState(false, "MAX подтвердил получение награды. Начисляем монеты…")
    }

    override fun onAdRevenuePaid(ad: MaxAd) {
        // The rewarded callback also provides revenue + precision on MaxAd.
        // Keep this listener attached for MAX's impression-level revenue events.
    }

    private fun scheduleRetry() {
        retryAttempt++
        val delaySeconds = 2.0.pow(min(6, retryAttempt)).toLong()
        handler.postDelayed({
            if (!released && rewardedAd?.isReady != true) rewardedAd?.loadAd()
        }, delaySeconds * 1_000L)
    }
}

data class RewardProof(
    val adPriceType: String,
    val adPrice: Double,
    val revenuePrecision: String,
    val network: String,
    val placement: String
)
