package ru.definitly.adsclient

import android.app.Activity
import com.applovin.mediation.MaxAd
import com.applovin.mediation.MaxError
import com.applovin.mediation.MaxReward
import com.applovin.mediation.ads.MaxRewardedAd
import com.applovin.mediation.MaxRewardedAdListener
import com.applovin.sdk.AppLovinMediationProvider
import com.applovin.sdk.AppLovinSdk
import com.applovin.sdk.AppLovinSdkInitializationConfiguration

/**
 * Direct AppLovin MAX Rewarded implementation.
 *
 * The SDK key and first Rewarded placement below were recovered from the
 * permitted original APK's CAS configuration. The 16-character placement is
 * the first AppLovin reward_zoneID in that configuration; if MAX reports an
 * invalid ad unit, replace it with the matching MAX Ad Unit ID from the
 * publisher's MAX dashboard.
 */
class MaxRewardedAds(
    private val activity: Activity,
    private val onState: (message: String, ready: Boolean) -> Unit
) : MaxRewardedAdListener {

    private var rewardedAd: MaxRewardedAd? = null
    private var initialized = false
    private var loading = false

    fun initialize() {
        if (initialized) return
        onState("Инициализация AppLovin MAX…", false)

        val initConfig = AppLovinSdkInitializationConfiguration.builder(
            MaxConfig.SDK_KEY
        )
            .setMediationProvider(AppLovinMediationProvider.MAX)
            .build()

        AppLovinSdk.getInstance(activity).initialize(initConfig) {
            initialized = true
            rewardedAd = MaxRewardedAd.getInstance(
                MaxConfig.REWARDED_AD_UNIT_ID,
                activity
            ).also { it.setListener(this) }
            load()
        }
    }

    fun load() {
        val ad = rewardedAd
        if (!initialized || ad == null) {
            onState("AppLovin MAX ещё не инициализирован.", false)
            return
        }
        if (loading || ad.isReady) {
            onState(if (ad.isReady) "Видео готово к показу." else "Загружаем видео…", ad.isReady)
            return
        }
        loading = true
        onState("Загружаем Rewarded-видео…", false)
        ad.loadAd()
    }

    fun show() {
        val ad = rewardedAd
        if (ad?.isReady == true) {
            ad.showAd(activity)
        } else {
            onState("Видео ещё не загружено. Нажмите «Загрузить / повторить загрузку».", false)
            load()
        }
    }

    override fun onAdLoaded(ad: MaxAd) {
        loading = false
        onState("Видео готово к показу.", true)
    }

    override fun onAdLoadFailed(adUnitId: String?, error: MaxError?) {
        loading = false
        onState("Ошибка загрузки MAX: ${error?.message ?: "unknown"} (code ${error?.code ?: -1}).", false)
    }

    override fun onAdDisplayed(ad: MaxAd) {
        onState("Видео воспроизводится…", false)
    }

    override fun onAdDisplayFailed(ad: MaxAd?, error: MaxError?) {
        loading = false
        onState("Не удалось показать видео: ${error?.message ?: "unknown"} (code ${error?.code ?: -1}).", false)
        load()
    }

    override fun onAdClicked(ad: MaxAd) = Unit

    override fun onAdHidden(ad: MaxAd) {
        onState("Видео закрыто. Загружаем следующее…", false)
        load()
    }

    override fun onUserRewarded(ad: MaxAd, reward: MaxReward) {
        onState(
            "AppLovin подтвердил награду: ${reward.amount} ${reward.label}. Серверное начисление ещё не подключено.",
            false
        )
    }
}
