package ru.definitly.adsclient

/**
 * Minimal rewarded-ad contract used by the Compose screen.
 * A reward callback is an SDK event, not proof of server-side credit.
 */
interface RewardedAds {
    fun initialize(onReady: (Boolean) -> Unit)
    fun isReady(): Boolean
    fun show(
        onRewarded: (RewardProof) -> Unit,
        onClosed: () -> Unit,
        onError: (String) -> Unit
    )
}

data class RewardProof(
    val network: String,
    val placement: String,
    val amount: Int,
    val label: String,
    val adPrice: Double? = null
)
