package ru.adscoin.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Endpoints and form field names below are taken from static analysis of the supplied APK.
 * Response parsing is deliberately defensive: exact JSON schema still needs runtime confirmation.
 */
class AdsCoinApi {
    companion object {
        // Confirmed in WebService static initialization of the supplied APK.
        private const val BASE_URL =
            "https://faucetwebservice.mobilecloudmining.ru/R%7DR4i+jYzc89z-Q/api/v0.1.6/"
        private const val MIRROR_URL =
            "https://faucetwebservicemirror.mobilecloudmining.ru/R%7DR4i+jYzc89z-Q/api/v0.1.6/"
    }

    private val client = OkHttpClient.Builder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun login(gpgsId: String): LoginResult = withContext(Dispatchers.IO) {
        require(gpgsId.isNotBlank()) { "Player ID пустой" }
        val body = FormBody.Builder().add("gpgsId", gpgsId).build()
        val responseText = postWithMirror("login.php", body)
        val json = runCatching { JSONObject(responseText) }.getOrNull()
        val id = json?.opt("id")?.toString()?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        LoginResult(id, if (id.isNotBlank()) "Ответ входа получен. ID пользователя: $id" else
            "Сервер ответил, но поле id не найдено. Ответ сохранён только для диагностики: ${responseText.take(300)}")
    }

    suspend fun getBalance(userId: String): String = withContext(Dispatchers.IO) {
        require(userId.isNotBlank()) { "Внутренний ID пользователя пустой" }
        val body = FormBody.Builder().add("id", userId).build()
        postWithMirror("getCoins.php", body).trim().trim('"')
    }

    private fun postWithMirror(path: String, body: FormBody): String {
        var firstError: Exception? = null
        for (base in listOf(BASE_URL, MIRROR_URL)) {
            try {
                val request = Request.Builder().url(base + path).post(body).build()
                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}: ${text.take(300)}")
                    return text
                }
            } catch (e: Exception) {
                if (firstError == null) firstError = e
            }
        }
        throw IllegalStateException("Основной и резервный API недоступны", firstError)
    }
}

data class LoginResult(val userId: String, val message: String)
