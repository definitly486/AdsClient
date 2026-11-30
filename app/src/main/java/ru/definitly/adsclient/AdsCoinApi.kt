package ru.definitly.adsclient

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** AdsCoin protocol reconstructed from the supplied traffic capture. */
class AdsCoinApi {
    companion object {
        // Host observed directly in all five HTTP exchanges in the capture.
        private const val OBSERVED_MIRROR_URL =
            "https://faucetwebservicemirror.mobilecloudmining.ru/R%7DR4i+jYzc89z-Q/api/v0.1.6/"

        // The certificate presented by the mirror names this primary host,
        // but no request to it appears in the supplied capture. Keep it only
        // as a secondary fallback, not as a capture-confirmed endpoint.
        private const val INFERRED_PRIMARY_URL =
            "https://faucetwebservice.mobilecloudmining.ru/R%7DR4i+jYzc89z-Q/api/v0.1.6/"
    }

    private val client = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun getMinVersion(): String = withContext(Dispatchers.IO) {
        post("minVersion.php", FormBody.Builder().build()).trim()
    }

    suspend fun login(gpgsId: String): AdsCoinProfile = withContext(Dispatchers.IO) {
        require(gpgsId.isNotBlank()) { "Google Play Games Player ID пустой" }
        val raw = post("login.php", FormBody.Builder().add("gpgsId", gpgsId).build())
        val json = parseObject(raw, "login.php")
        val id = json.value("id")
        if (id.isBlank()) throw AdsCoinApiException("login.php не вернул внутренний id пользователя. Ответ: ${raw.take(250)}")
        AdsCoinProfile(
            id = id, key = json.value("key"),
            name = json.value("name"), country = json.value("country"), coins = json.value("coins"),
            referralCode = json.value("referralCode"), referralsCount = json.value("referralsCount"),
            referralsIncome = json.value("referralsIncome"), referralsOfferwallIncome = json.value("referralsOfferwallIncome"),
            impressionCost = json.value("impressionCost"), faucetPay = json.value("faucetPay"),
            fkWallet = json.value("fkWallet"), paidOut = json.value("paidOut"),
            isPersonalizedAds = json.value("isPersonalizedAds")
        )
    }

    suspend fun getConfig(userId: String): AdsCoinConfig = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        val json = parseObject(post("getConfig.php", FormBody.Builder().add("id", userId).build()), "getConfig.php")
        AdsCoinConfig(
            minFkWalletRubPayment = json.value("minFKWalletRUBPayment"), minFaucetPayPayment = json.value("minFaucetPayPayment"),
            minMobilePayment = json.value("minMobilePayment"), minSbppPayment = json.value("minSBPPayment"),
            exchangeRate = json.value("exchangeRate"), isRaffle = json.value("isRaffle")
        )
    }

    suspend fun getBalance(userId: String): String = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        post("getCoins.php", FormBody.Builder().add("id", userId).build()).trim().trim('"')
            .takeIf { it.isNotBlank() && it != "null" } ?: throw AdsCoinApiException("getCoins.php вернул пустой баланс")
    }

    /**
     * Credits a completed rewarded video using the original AdsCoin form protocol.
     * Call this ONLY from the AppLovin MAX onUserRewarded callback, never from close/dismiss.
     */
    suspend fun plusCoinsForVideoAd(
        userId: String,
        userKey: String,
        adPriceType: String,
        adPrice: Double,
        adNumber: Int
    ): RewardCreditResult = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        require(userKey.isNotBlank()) { "Ключ AdsCoin отсутствует; повторите вход" }
        require(adPriceType == "Floor" || adPriceType == "Bid") {
            "Неизвестный adPriceType: $adPriceType"
        }
        require(adPrice.isFinite() && adPrice >= 0.0) { "Некорректная цена показа рекламы" }
        require(adNumber > 0) { "adNumber должен быть больше нуля" }

        // Original client sends Double.ToString() with comma replaced by a dot.
        val priceText = java.lang.Double.toString(adPrice).replace(',', '.')
        val raw = post(
            "plusCoinsForVideo.php",
            FormBody.Builder()
                .add("id", userId)
                .add("adPriceType", adPriceType)
                .add("adPrice", priceText)
                .add("adNumber", adNumber.toString())
                .add("key", userKey)
                .build()
        ).trim()

        val parts = raw.split('|')
        val coins = parts.firstOrNull()?.trim().orEmpty()
        if (coins.isBlank() || coins == "null" ||
            runCatching { java.math.BigDecimal(coins) }.isFailure
        ) {
            throw AdsCoinApiException("plusCoinsForVideo.php вернул неожиданный ответ: ${raw.take(250)}")
        }
        val rawImpressionCost = parts.getOrNull(1)?.trim()
        val impressionCost = rawImpressionCost?.takeIf { it.isNotBlank() && it != "null" }
        if (impressionCost != null && runCatching { java.math.BigDecimal(impressionCost) }.isFailure) {
            throw AdsCoinApiException("plusCoinsForVideo.php вернул некорректный impressionCost: ${rawImpressionCost.take(100)}")
        }
        RewardCreditResult(coins = coins, impressionCost = impressionCost)
    }

    suspend fun getPaymentHistory(userId: String): List<PaymentEntry> = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        val raw = post("getPaymentsHistory.php", FormBody.Builder().add("id", userId).build()).trim()
        if (raw.isBlank() || raw.equals("empty", ignoreCase = true) || raw == "null") return@withContext emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: runCatching {
            val root = JSONObject(raw); root.optJSONArray("history") ?: root.optJSONArray("payments") ?: root.optJSONArray("data")
        }.getOrNull() ?: throw AdsCoinApiException("Неизвестный формат getPaymentsHistory.php: ${raw.take(250)}")
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(PaymentEntry(
                    date = item.firstValue("date", "createdAt", "created_at", "time", "timestamp"),
                    amount = item.firstValue("amount", "coins", "sum", "value"),
                    type = item.firstValue("type", "method", "payment", "title"),
                    status = item.firstValue("status", "state")
                ))
            }
        }
    }

    private fun post(path: String, body: FormBody): String {
        var lastError: Exception? = null
        // Match the original UnityWebRequest headers observed in the capture.
        // FormBody supplies application/x-www-form-urlencoded and UTF-8 data.
        for (base in listOf(OBSERVED_MIRROR_URL, INFERRED_PRIMARY_URL)) try {
            val request = Request.Builder().url(base + path)
                .header("Accept", "*/*")
                .header("User-Agent", "UnityPlayer/6000.4.9f1 (UnityWebRequest/1.0, libcurl/8.10.1-DEV)")
                .header("X-Unity-Version", "6000.4.9f1")
                .post(body).build()
            client.newCall(request).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw AdsCoinApiException("HTTP ${response.code} ($path): ${responseText.take(250)}")
                return responseText
            }
        } catch (error: Exception) { lastError = error }
        throw AdsCoinApiException("Основной и резервный AdsCoin API недоступны", lastError)
    }

    private fun parseObject(raw: String, endpoint: String): JSONObject = runCatching { JSONObject(raw) }
        .getOrElse { throw AdsCoinApiException("$endpoint вернул не JSON: ${raw.take(250)}", it) }
    private fun JSONObject.value(key: String): String = opt(key)?.toString()?.takeUnless { it == "null" }?.takeIf { it.isNotBlank() }.orEmpty()
    private fun JSONObject.firstValue(vararg keys: String): String = keys.firstNotNullOfOrNull { key -> value(key).takeIf { it.isNotBlank() } }.orEmpty()
}

data class AdsCoinProfile(
    val id: String, val key: String, val name: String, val country: String, val coins: String, val referralCode: String,
    val referralsCount: String, val referralsIncome: String, val referralsOfferwallIncome: String,
    val impressionCost: String, val faucetPay: String, val fkWallet: String, val paidOut: String, val isPersonalizedAds: String
)
data class AdsCoinConfig(
    val minFkWalletRubPayment: String, val minFaucetPayPayment: String, val minMobilePayment: String,
    val minSbppPayment: String, val exchangeRate: String, val isRaffle: String
)
data class PaymentEntry(val date: String, val amount: String, val type: String, val status: String)
data class RewardCreditResult(val coins: String, val impressionCost: String?)
class AdsCoinApiException(message: String, cause: Throwable? = null) : Exception(message, cause)
