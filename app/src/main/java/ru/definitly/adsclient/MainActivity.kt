package ru.definitly.adsclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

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
    var rewardedAds by remember { mutableStateOf<CasRewardedAds?>(null) }
    var rewardedReady by remember { mutableStateOf(false) }
    var rewardedStatus by remember { mutableStateOf("Выберите base.apk для инициализации CAS.") }
    var rewardedDiagnostics by remember { mutableStateOf(listOf("Диагностика ещё не получена.")) }
    var selectedBaseApk by remember { mutableStateOf("base.apk не выбран") }
    var baseConfigReport by remember { mutableStateOf<List<String>>(emptyList()) }
    var baseConfigLoading by remember { mutableStateOf(false) }
    var baseCasId by remember {
        mutableStateOf(
            if (activity.resources.getIdentifier("cas_settings18t", "raw", activity.packageName) != 0)
                prefs.getString("cas_id", "").orEmpty()
            else ""
        )
    }
    val baseApkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            selectedBaseApk = uri.lastPathSegment?.substringAfterLast('/') ?: "APK выбран"
            baseCasId = ""
            rewardedReady = false
            rewardedStatus = "Читаем конфигурацию исходного APK…"
            baseConfigLoading = true
            baseConfigReport = listOf("Извлекаем CAS ID и cas_settings18t.json…")
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val apkFile = File(activity.cacheDir, "adsclient-base-source.apk")
                        activity.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(apkFile).use { output -> input.copyTo(output) }
                        } ?: error("Не удалось открыть APK")

                        val packageName = activity.packageManager
                            .getPackageArchiveInfo(apkFile.absolutePath, 0)
                            ?.packageName
                            ?: error("Не удалось прочитать package name из AndroidManifest.xml")

                        val jsonBytes = FileInputStream(apkFile).use { input ->
                            ZipInputStream(input).use { zip ->
                                var entry = zip.nextEntry
                                var found: ByteArray? = null
                                while (entry != null) {
                                    if (entry.name == "res/raw/cas_settings18t.json") {
                                        found = zip.readBytes()
                                        break
                                    }
                                    entry = zip.nextEntry
                                }
                                found
                            }
                        } ?: error("В APK отсутствует res/raw/cas_settings18t.json")
                        apkFile.delete()

                        val root = JSONObject(jsonBytes.toString(Charsets.UTF_8))
                        val providers = root.getJSONArray("providers")
                        val rewarded = root.getJSONArray("Rewarded")
                        val lines = mutableListOf<String>()
                        lines += "Источник: выбранный APK"
                        lines += "CAS ID из package name: $packageName"
                        lines += "CAS-конфигурация: res/raw/cas_settings18t.json"
                        val bundledConfig = activity.resources.getIdentifier("cas_settings18t", "raw", activity.packageName) != 0
                        lines += "Настройки из base.apk встроены в AdsClient: ${if (bundledConfig) "да" else "нет — нужна сборка с BASE_APK_PATH"}"
                        lines += "Провайдеров: ${providers.length()}"
                        lines += "Rewarded-позиций: ${rewarded.length()}"
                        val sdkKey = root.optString("applovin_app_id")
                        lines += "AppLovin app_id: ${if (sdkKey.isNotBlank()) "найден (значение скрыто)" else "отсутствует"}"
                        val counts = linkedMapOf<String, Int>()
                        for (i in 0 until rewarded.length()) {
                            val index = rewarded.optInt(i, -1)
                            if (index !in 0 until providers.length()) {
                                lines += "Rewarded #${i + 1}: некорректный индекс $index"
                                continue
                            }
                            val provider = providers.getJSONObject(index)
                            val network = provider.optString("net", "unknown")
                            counts[network] = (counts[network] ?: 0) + 1
                            val settings = runCatching {
                                JSONObject(provider.optString("settings", "{}"))
                            }.getOrDefault(JSONObject())
                            val hasRewardId = settings.has("reward_zoneID") ||
                                settings.has("reward_rtb") || settings.has("reward_Id")
                            lines += "Rewarded #${i + 1}: $network | label=${provider.optString("label")} | reward-параметр=${if (hasRewardId) "есть" else "нет"}"
                        }
                        lines += "Сети Rewarded: " + counts.entries.joinToString { "${it.key}=${it.value}" }
                        packageName to lines
                    }
                }
                result.onSuccess { (packageName, lines) ->
                    val bundledConfig = activity.resources.getIdentifier("cas_settings18t", "raw", activity.packageName) != 0
                    baseConfigReport = lines
                    if (bundledConfig) {
                        baseCasId = packageName
                        prefs.edit().putString("cas_id", packageName).apply()
                        rewardedStatus = "Настройки base.apk встроены. Запускаем CAS…"
                    } else {
                        baseCasId = ""
                        rewardedStatus = "CAS JSON прочитан, но не встроен в эту сборку. Соберите с BASE_APK_PATH."
                    }
                }.onFailure { error ->
                    baseConfigReport = listOf("Ошибка чтения base APK: ${error.message ?: error.javaClass.simpleName}")
                    rewardedStatus = "Не удалось получить конфигурацию CAS."
                }
                baseConfigLoading = false
            }
        }
    }

    suspend fun syncAccount(id: String) {
        busy = true
        status = "Загружаем профиль AdsCoin…"
        try {
            val loadedProfile = api.login(id)
            profile = loadedProfile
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

    LaunchedEffect(baseCasId, profile?.id) {
        if (baseCasId.isBlank()) return@LaunchedEffect
        val accountId = profile?.id.orEmpty()
        if (accountId.isBlank()) {
            rewardedReady = false
            rewardedStatus = "Войдите в AdsCoin: для подтверждения награды нужен внутренний ID аккаунта."
            return@LaunchedEffect
        }
        rewardedReady = false
        rewardedStatus = "Инициализация CAS для $baseCasId и привязка аккаунта…"
        val instance = CasRewardedAds(activity, baseCasId, accountId)
        rewardedAds = instance
        instance.setDiagnosticListener { line ->
            rewardedDiagnostics = (listOf(line) + rewardedDiagnostics).take(20)
        }
        instance.initialize { ready ->
            rewardedReady = ready
            rewardedStatus = if (ready) "CAS Rewarded загружено для текущего аккаунта." else "CAS инициализирован; ожидаем загрузку Rewarded."
        }
    }

    DisposableEffect(rewardedAds) {
        val current = rewardedAds
        onDispose { current?.dispose() }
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
                        Text("Rewarded-видео · CAS Mediation", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Реклама загружается через CAS Mediation с конфигурацией исходного приложения. Для показа используйте кнопку ниже.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(
                            enabled = rewardedReady && !busy,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                rewardedAds?.show(
                                    onRewarded = { _ ->
                                        rewardedStatus = "CAS сообщил о награде. Проверяем серверный баланс…"
                                        val accountId = profile?.id
                                        if (accountId.isNullOrBlank()) {
                                            rewardedStatus = "Реклама просмотрена, но аккаунт AdsCoin ещё не загружен."
                                        } else {
                                            scope.launch {
                                                runCatching { api.getBalance(accountId) }
                                                    .onSuccess { updatedBalance ->
                                                        balance = updatedBalance
                                                        prefs.edit().putString("balance", updatedBalance).apply()
                                                        rewardedStatus = "Серверный баланс AdsCoin обновлён после callback CAS."
                                                    }
                                                    .onFailure { error ->
                                                        rewardedStatus = "Событие награды получено; не удалось обновить баланс: ${error.message}"
                                                    }
                                            }
                                        }
                                    },
                                    onClosed = {
                                        rewardedStatus = "Реклама закрыта. Начисление зависит от серверного подтверждения."
                                    },
                                    onError = { message ->
                                        rewardedStatus = "Ошибка CAS: $message"
                                    }
                                )
                            }
                        ) {
                            Text(if (rewardedReady) "Смотреть видео" else "Загрузка рекламы…")
                        }
                        Text(rewardedStatus, style = MaterialTheme.typography.bodySmall)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Источник настроек: оригинальный base.apk", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Выберите исходный APK. CAS ID берётся из package name. Для использования JSON внутри CAS SDK он также должен быть встроен при сборке через BASE_APK_PATH или секреты GitHub Actions. Значения ключей и токенов не выводятся.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(selectedBaseApk, style = MaterialTheme.typography.bodySmall)
                                Text("CAS ID: ${baseCasId.ifBlank { "не извлечён" }}", style = MaterialTheme.typography.bodySmall)
                                Button(
                                    enabled = !baseConfigLoading,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { baseApkPicker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
                                ) { Text(if (baseConfigLoading) "Читаем APK…" else "Выбрать base.apk и извлечь настройки") }
                                baseConfigReport.forEach { line ->
                                    Text(line, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Диагностика CAS 4.8.3", style = MaterialTheme.typography.titleMedium)
                                Text("Источник CAS ID: выбранный base.apk", style = MaterialTheme.typography.bodySmall)
                                rewardedDiagnostics.forEach { line -> Text(line, style = MaterialTheme.typography.bodySmall) }
                                OutlinedButton(onClick = { rewardedDiagnostics = listOf("Ожидаем новые события CAS.") }) { Text("Очистить журнал") }
                            }
                        }
                        Text(
                            "Важно: callback CAS сам по себе не начисляет монеты. Приложение только обновляет баланс по ответу сервера AdsCoin; сервер остаётся источником истины.",
                            style = MaterialTheme.typography.bodySmall
                        )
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
            id = json.optString("id"), name = json.optString("name"),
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
