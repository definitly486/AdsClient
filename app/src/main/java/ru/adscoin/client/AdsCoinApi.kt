package ru.adscoin.client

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
        private const val BASE_URL =
            "https://faucetwebservice.mobilecloudmining.ru/R%7DR4i+jYzc89z-Q/api/v0.1.6/"
        private const val MIRROR_URL =
            "https://faucetwebservicemirror.mobilecloudmining.ru/R%7DR4i+jYzc89z-Q/api/v0.1.6/"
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
        if (id.isBlank()) {
            throw AdsCoinApiException("login.php не вернул внутренний id пользователя. Ответ: \${raw.take(250)}")
        }
        AdsCoinProfile(
            id = id,
            name = json.value("name"),
            country = json.value("country"),
            coins = json.value("coins"),
            referralCode = json.value("referralCode"),
            referralsCount = json.value("referralsCount"),
            referralsIncome = json.value("referralsIncome"),
            referralsOfferwallIncome = json.value("referralsOfferwallIncome"),
            impressionCost = json.value("impressionCost"),
            faucetPay = json.value("faucetPay"),
            fkWallet = json.value("fkWallet"),
            paidOut = json.value("paidOut"),
            isPersonalizedAds = json.value("isPersonalizedAds")
        )
    }

    suspend fun getConfig(userId: String): AdsCoinConfig = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        val raw = post("getConfig.php", FormBody.Builder().add("id", userId).build())
        val json = parseObject(raw, "getConfig.php")
        AdsCoinConfig(
            minFkWalletRubPayment = json.value("minFKWalletRUBPayment"),
            minFaucetPayPayment = json.value("minFaucetPayPayment"),
            minMobilePayment = json.value("minMobilePayment"),
            minSbppPayment = json.value("minSBPPayment"),
            exchangeRate = json.value("exchangeRate"),
            isRaffle = json.value("isRaffle")
        )
    }

    suspend fun getBalance(userId: String): String = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        val raw = post("getCoins.php", FormBody.Builder().add("id", userId).build()).trim()
        raw.trim('"').takeIf { it.isNotBlank() && it != "null" }
            ?: throw AdsCoinApiException("getCoins.php вернул пустой баланс")
    }

    suspend fun getPaymentHistory(userId: String): List<PaymentEntry> = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        val raw = post("getPaymentsHistory.php", FormBody.Builder().add("id", userId).build()).trim()
        if (raw.isBlank() || raw.equals("empty", ignoreCase = true) || raw == "null") {
            return@withContext emptyList()
        }
        val array = runCatching { JSONArray(raw) }.getOrNull()
            ?: runCatching {
                val root = JSONObject(raw)
                root.optJSONArray("history")
                    ?: root.optJSONArray("payments")
                    ?: root.optJSONArray("data")
            }.getOrNull()
            ?: throw AdsCoinApiException("Неизвестный формат getPaymentsHistory.php: \${raw.take(250)}")

        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    PaymentEntry(
                        date = item.firstValue("date", "createdAt", "created_at", "time", "timestamp"),
                        amount = item.firstValue("amount", "coins", "sum", "value"),
                        type = item.firstValue("type", "method", "payment", "title"),
                        status = item.firstValue("status", "state")
                    )
                )
            }
        }
    }

    private fun post(path: String, body: FormBody): String {
        var lastError: Exception? = null
        for (base in listOf(BASE_URL, MIRROR_URL)) {
            try {
                val request = Request.Builder()
                    .url(base + path)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("User-Agent", "AdsCoinClient/0.1 Android")
                    .post(body)
                    .build()
                client.newCall(request).execute().use { response ->
                    val responseText = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw AdsCoinApiException("HTTP \${response.code} ($path): \${responseText.take(250)}")
                    }
                    return responseText
                }
            } catch (error: Exception) {
                lastError = error
            }
        }
        throw AdsCoinApiException("Основной и резервный AdsCoin API недоступны", lastError)
    }

    private fun parseObject(raw: String, endpoint: String): JSONObject =
        runCatching { JSONObject(raw) }.getOrElse {
            throw AdsCoinApiException("$endpoint вернул не JSON: \${raw.take(250)}", it)
        }

    private fun JSONObject.value(key: String): String =
        opt(key)?.toString()?.takeUnless { it == "null" }?.takeIf { it.isNotBlank() }.orEmpty()

    private fun JSONObject.firstValue(vararg keys: String): String =
        keys.firstNotNullOfOrNull { key -> value(key).takeIf { it.isNotBlank() } }.orEmpty()
}

data class AdsCoinProfile(
    val id: String, val name: String, val country: String, val coins: String,
    val referralCode: String, val referralsCount: String, val referralsIncome: String,
    val referralsOfferwallIncome: String, val impressionCost: String,
    val faucetPay: String, val fkWallet: String, val paidOut: String,
    val isPersonalizedAds: String
)

data class AdsCoinConfig(
    val minFkWalletRubPayment: String, val minFaucetPayPayment: String,
    val minMobilePayment: String, val minSbppPayment: String,
    val exchangeRate: String, val isRaffle: String
)

data class PaymentEntry(val date: String, val amount: String, val type: String, val status: String)

class AdsCoinApiException(message: String, cause: Throwable? = null) : Exception(message, cause)
