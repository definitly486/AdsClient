package ru.adscoin.client

/**
 * Точка интеграции с официальным CleverAdsSolutions SDK.
 * Реализацию добавим после получения CAS Manager ID, Ad Unit ID и подтверждения
 * разрешённого способа использования рекламного кабинета.
 */
interface RewardedAds {
    fun initialize()
    fun isReady(): Boolean
    fun show(onRewarded: (RewardProof) -> Unit, onClosed: () -> Unit, onError: (String) -> Unit)
}

data class RewardProof(
    val network: String,
    val placement: String,
    val transactionId: String
)
