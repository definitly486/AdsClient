package ru.definitly.adsclient

/**
 * AppLovin MAX credentials from your own MAX dashboard.
 * Leave empty until the app and Rewarded ad unit are registered in MAX.
 */
object AppLovinConfig {
    const val SDK_KEY = ""
    const val REWARDED_AD_UNIT_ID = ""

    val isConfigured: Boolean
        get() = SDK_KEY.isNotBlank() && REWARDED_AD_UNIT_ID.isNotBlank()
}
