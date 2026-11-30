package ru.definitly.adsclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.android.gms.games.PlayGames
import com.google.android.gms.games.PlayGamesSdk
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PlayGamesSdk.initialize(this)
        setContent { AdsCoinApp(this) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdsCoinApp(activity: MainActivity) {
    val scope = rememberCoroutineScope()
    val api = remember { AdsCoinApi() }
    val prefs = remember { activity.getSharedPreferences("adscoin_session", 0) }

    var playerId by remember { mutableStateOf(prefs.getString("player_id", "").orEmpty()) }
    var manualPlayerId by remember { mutableStateOf(prefs.getString("manual_player_id", "").orEmpty()) }
    var profile by remember { mutableStateOf(loadCachedProfile(prefs)) }
    var balance by remember { mutableStateOf(prefs.getString("balance", profile?.coins ?: "—").orEmpty()) }
    var config by remember { mutableStateOf<AdsCoinConfig?>(null) }
    var history by remember { mutableStateOf<List<PaymentEntry>>(emptyList()) }
    var status by remember { mutableStateOf("Проверяем авторизацию Google Play Games…") }
    var busy by remember { mutableStateOf(false) }
    var authenticated by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var maxAdReady by remember { mutableStateOf(false) }
    var maxAdStatus by remember { mutableStateOf("AppLovin MAX ещё не настроен.") }
    var rewardInProgress by remember { mutableStateOf(false) }

    val maxRewardedAds = remember {
        if (!AppLovinConfig.isConfigured) {
            null
        } else {
            AppLovinMaxRewardedAds(
                activity = activity,
                sdkKey = AppLovinConfig.SDK_KEY,
                adUnitId = AppLovinConfig.REWARDED_AD_UNIT_ID,
                onState = { ready, message ->
                    maxAdReady = ready
                    maxAdStatus = message
                },
                onRewarded = { proof ->
                    scope.launch {
                        val currentProfile = profile
                        val secret = currentProfile?.let {
                            SessionSecretStore(activity).readForUser(it.id)
                        }
                        if (currentProfile == null || secret.isNullOrBlank()) {
                            maxAdStatus = "Награда получена, но ключ AdsCoin не найден. Повторите вход."
                            return@launch
                        }

                        rewardInProgress = true
                        // Original client increments AdNumber before sending the request
                        // and does not roll it back if the request fails.
                        val nextAdNumber = prefs.getInt("ad_number", 0) + 1
                        prefs.edit().putInt("ad_number", nextAdNumber).apply()
                        try {
                            val credited = api.plusCoinsForVideoAd(
                                userId = currentProfile.id,
                                userKey = secret,
                                adPriceType = proof.adPriceType,
                                adPrice = proof.adPrice,
                                adNumber = nextAdNumber
                            )
                            balance = credited.coins
                            val updatedProfile = currentProfile.copy(
                                coins = credited.coins,
                                impressionCost = credited.impressionCost ?: currentProfile.impressionCost
                            )
                            profile = updatedProfile
                            prefs.edit()
                                .putString("balance", credited.coins)
                                .putString("profile", updatedProfile.toJson().toString())
                                .apply()
                            maxAdStatus = buildString {
                                append("Начисление подтверждено сервером: ")
                                append(credited.coins)
                                append(" COINS")
                                credited.impressionCost?.let { append("; impressionCost: ").append(it) }
                            }
                        } catch (error: Exception) {
                            maxAdStatus = "Видео просмотрено, но сервер не подтвердил начисление: ${error.message}"
                        } finally {
                            rewardInProgress = false
                        }
                    }
                }
            )
        }
    }

    DisposableEffect(maxRewardedAds) {
        onDispose { maxRewardedAds?.release() }
    }

    suspend fun syncAccount(id: String) {
        busy = true
        status = "Загружаем профиль AdsCoin…"
        try {
            val loadedProfile = api.login(id)
            profile = loadedProfile
            SessionSecretStore(activity).saveForUser(loadedProfile.id, loadedProfile.key)
            prefs.edit().putInt("ad_number", 0).apply()
            playerId = id
            prefs.edit()
                .putString("player_id", id)
                .putString("user_id", loadedProfile.id)
                .putString("profile", loadedProfile.toJson().toString())
                .putString("balance", loadedProfile.coins)
                .apply()
            balance = loadedProfile.coins

            val results = coroutineScope {
                val balanceTask = async { api.getBalance(loadedProfile.id) }
                val configTask = async { api.getConfig(loadedProfile.id) }
                val historyTask = async { api.getPaymentHistory(loadedProfile.id) }
                Triple(balanceTask.await(), configTask.await(), historyTask.await())
            }
            balance = results.first
            config = results.second
            history = results.third
            prefs.edit().putString("balance", balance).apply()
            status = "Профиль AdsCoin загружен."
        } catch (error: Exception) {
            status = "Ошибка синхронизации: ${error.message ?: error.javaClass.simpleName}"
        } finally {
            busy = false
        }
    }

    suspend fun loginWithOriginalPlayerId(rawId: String) {
        val id = rawId.trim()
        if (id.isBlank()) {
            status = "Вставьте Player ID из запроса login.php оригинального приложения."
            return
        }
        prefs.edit().putString("manual_player_id", id).apply()
        authenticated = false
        syncAccount(id)
    }

    suspend fun authenticateAndSync() {
        busy = true
        status = "Проверяем Google Play Games…"
        try {
            val signInClient = PlayGames.getGamesSignInClient(activity)
            val state = signInClient.isAuthenticated().await()
            val isSignedIn = if (state.isAuthenticated) true else {
                status = "Запрашиваем вход в Google Play Games…"
                signInClient.signIn().await().isAuthenticated
            }
            authenticated = isSignedIn
            if (!isSignedIn) {
                status = "Вход Google Play Games не выполнен. Проверьте аккаунт и регистрацию приложения в Play Games Services."
                return
            }
            val id = PlayGames.getPlayersClient(activity).currentPlayerId.await()
            if (id.isNullOrBlank()) {
                status = "Google Play Games вошёл, но не вернул Player ID."
                return
            }
            playerId = id
            syncAccount(id)
        } catch (error: Exception) {
            authenticated = false
            status = "Ошибка Google Play Games: ${error.message ?: error.javaClass.simpleName}"
        } finally {
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        // Prefer the Player ID explicitly captured from the user's own original-app session.
        // It is persisted locally after the first manual login and is not embedded in the public repo.
        if (manualPlayerId.isNotBlank()) {
            loginWithOriginalPlayerId(manualPlayerId)
        } else {
            authenticateAndSync()
        }
    }

    MaterialTheme {
        Scaffold(
            topBar = { TopAppBar(title = { Text("AdsCoin - Mobile Earn") }) },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(tab == 0, { tab = 0 }, icon = { Icon(Icons.Default.AccountCircle, null) }, label = { Text("Профиль") })
                    NavigationBarItem(tab == 1, { tab = 1 }, icon = { Icon(Icons.Default.PlayCircle, null) }, label = { Text("Видео") })
                    NavigationBarItem(tab == 2, { tab = 2 }, icon = { Icon(Icons.Default.History, null) }, label = { Text("История") })
                }
            }
        ) { padding ->
            Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("ТЕКУЩИЙ БАЛАНС", style = MaterialTheme.typography.labelMedium)
                        Text("$balance COINS", style = MaterialTheme.typography.headlineMedium)
                        Text("Внутренний ID: ${profile?.id ?: prefs.getString("user_id", "не получен")}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }

                when (tab) {
                    0 -> {
                        Text("Аккаунт", style = MaterialTheme.typography.titleLarge)
                        if (!authenticated) {
                            Button(
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { scope.launch { authenticateAndSync() } }
                            ) { Text("Войти через Google Play Games") }
                            Divider()
                            Text("Вход через оригинальное приложение", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Если Google Play Games не авторизует эту сборку, можно использовать Player ID, который оригинальное приложение передаёт в AdsCoin (параметр gpgsId в запросе login.php). Не вводите пароль Google.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedTextField(
                                value = manualPlayerId,
                                onValueChange = { manualPlayerId = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Google Play Games Player ID") },
                                singleLine = true,
                                enabled = !busy
                            )
                            Button(
                                enabled = !busy && manualPlayerId.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { scope.launch { loginWithOriginalPlayerId(manualPlayerId) } }
                            ) { Text("Войти с Player ID") }
                        } else {
                            Text("Google Play Games: авторизован")
                            Button(
                                enabled = !busy && playerId.isNotBlank(),
                                onClick = { scope.launch { syncAccount(playerId) } }
                            ) { Text("Обновить профиль") }
                        }

                        profile?.let { p ->
                            ProfileRow("Имя", p.name)
                            ProfileRow("Страна", p.country)
                            ProfileRow("Реферальный код", p.referralCode)
                            ProfileRow("Рефералы", p.referralsCount)
                            ProfileRow("Доход от рефералов", p.referralsIncome)
                            ProfileRow("Доход Offerwall", p.referralsOfferwallIncome)
                            ProfileRow("Выплачено", p.paidOut)
                            ProfileRow("Стоимость показа", p.impressionCost)
                            ProfileRow("FaucetPay", p.faucetPay)
                            ProfileRow("FK Wallet", p.fkWallet)
                        } ?: Text("Профиль пока не загружен.")
                        config?.let { c ->
                            Divider()
                            Text("Параметры выплат", style = MaterialTheme.typography.titleMedium)
                            ProfileRow("Минимум FaucetPay", c.minFaucetPayPayment)
                            ProfileRow("Минимум FK Wallet (RUB)", c.minFkWalletRubPayment)
                            ProfileRow("Минимум мобильная выплата", c.minMobilePayment)
                            ProfileRow("Минимум СБП", c.minSbppPayment)
                            ProfileRow("Курс", c.exchangeRate)
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall)
                    }
                    1 -> {
                        Icon(Icons.Default.PlayCircle, null, Modifier.size(56.dp).align(Alignment.CenterHorizontally))
                        Text("AppLovin MAX Rewarded", style = MaterialTheme.typography.titleLarge)
                        if (!AppLovinConfig.isConfigured) {
                            Text("Укажи SDK Key и Rewarded Ad Unit ID из своего AppLovin MAX кабинета в AppLovinConfig.kt.")
                        } else {
                            Text(maxAdStatus, style = MaterialTheme.typography.bodyMedium)
                            Button(
                                enabled = maxAdReady && !rewardInProgress && !busy &&
                                    profile != null &&
                                    SessionSecretStore(activity).readForUser(profile!!.id).isNullOrBlank().not(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    if (maxRewardedAds?.show() != true) {
                                        maxAdReady = false
                                        maxAdStatus = "Реклама пока не готова. Подождите загрузки."
                                    }
                                }
                            ) {
                                Text(if (rewardInProgress) "Начисляем…" else "Смотреть видео")
                            }
                            if (profile == null) {
                                Text("Сначала войди в AdsCoin, чтобы награду можно было начислить на аккаунт.")
                            } else if (SessionSecretStore(activity).readForUser(profile!!.id).isNullOrBlank()) {
                                Text("Ключ сессии AdsCoin отсутствует. Повтори вход в аккаунт.")
                            }
                        }
                    }
                    else -> {
                        Icon(Icons.Default.CardGiftcard, null, Modifier.size(48.dp))
                        Text("История начислений", style = MaterialTheme.typography.titleLarge)
                        if (history.isEmpty()) {
                            Text("История пуста или сервер вернул empty.")
                        } else {
                            history.forEach { entry ->
                                Card(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp)) {
                                        Text(entry.type.ifBlank { "Операция" }, style = MaterialTheme.typography.titleMedium)
                                        Text("Дата: ${entry.date.ifBlank { "—" }}")
                                        Text("Сумма: ${entry.amount.ifBlank { "—" }}")
                                        Text("Статус: ${entry.status.ifBlank { "—" }}")
                                    }
                                }
                            }
                        }
                        Button(
                            enabled = !busy && profile != null,
                            onClick = { profile?.let { scope.launch { syncAccount(playerId) } } }
                        ) { Text("Обновить историю и баланс") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileRow(label: String, value: String) {
    if (value.isNotBlank()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
}

private fun loadCachedProfile(prefs: android.content.SharedPreferences): AdsCoinProfile? {
    val cached = prefs.getString("profile", null) ?: return null
    return runCatching {
        val json = JSONObject(cached)
        AdsCoinProfile(
            id = json.optString("id"), key = "", name = json.optString("name"),
            country = json.optString("country"), coins = json.optString("coins"),
            referralCode = json.optString("referralCode"), referralsCount = json.optString("referralsCount"),
            referralsIncome = json.optString("referralsIncome"),
            referralsOfferwallIncome = json.optString("referralsOfferwallIncome"),
            impressionCost = json.optString("impressionCost"), faucetPay = json.optString("faucetPay"),
            fkWallet = json.optString("fkWallet"), paidOut = json.optString("paidOut"),
            isPersonalizedAds = json.optString("isPersonalizedAds")
        )
    }.getOrNull()
}

private fun AdsCoinProfile.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("name", name); put("country", country); put("coins", coins)
    put("referralCode", referralCode); put("referralsCount", referralsCount)
    put("referralsIncome", referralsIncome); put("referralsOfferwallIncome", referralsOfferwallIncome)
    put("impressionCost", impressionCost); put("faucetPay", faucetPay); put("fkWallet", fkWallet)
    put("paidOut", paidOut); put("isPersonalizedAds", isPersonalizedAds)
}
