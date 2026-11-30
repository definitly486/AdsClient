package ru.definitly.adsclient

import android.os.Bundle
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.widget.Toast
import rikka.shizuku.Shizuku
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val shizukuRequestCode = 4107
    private val accessibilityShizukuRequestCode = 4108

    var accessibilityEnabled by mutableStateOf(false)
        private set

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (grantResult != PackageManager.PERMISSION_GRANTED) {
                if (requestCode == shizukuRequestCode || requestCode == accessibilityShizukuRequestCode) {
                    Toast.makeText(this, "Разрешение Shizuku не предоставлено", Toast.LENGTH_LONG).show()
                }
                return@OnRequestPermissionResultListener
            }

            when (requestCode) {
                shizukuRequestCode -> launchAdsClientInFreeform()
                accessibilityShizukuRequestCode -> enableAccessibilityServiceWithShell()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        PlayGamesSdk.initialize(this)
        accessibilityEnabled = isAdCloseAccessibilityEnabled()
        setContent {
            AdsCoinApp(
                activity = this,
                onLaunchFreeform = ::requestFreeformLaunch,
                onEnableAccessibility = ::requestAccessibilityEnable,
                accessibilityEnabled = accessibilityEnabled
            )
        }
    }

    override fun onResume() {
        super.onResume()
        accessibilityEnabled = isAdCloseAccessibilityEnabled()
    }

    private fun isAdCloseAccessibilityEnabled(): Boolean {
        if (Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
            return false
        }
        val expected = android.content.ComponentName(
            this,
            AdCloseAccessibilityService::class.java
        ).flattenToString()
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun requestAccessibilityEnable() {
        if (isAdCloseAccessibilityEnabled()) {
            accessibilityEnabled = true
            Toast.makeText(this, "Служба специальных возможностей уже включена", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "Сначала запустите сервер Shizuku", Toast.LENGTH_LONG).show()
            return
        }
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                enableAccessibilityServiceWithShell()
            } else {
                Shizuku.requestPermission(accessibilityShizukuRequestCode)
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Ошибка Shizuku: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun enableAccessibilityServiceWithShell() {
        val serviceComponent = "${packageName}/${packageName}.AdCloseAccessibilityService"
        val command = """
            SERVICE='$serviceComponent'
            CURRENT="$(settings get secure enabled_accessibility_services 2>/dev/null)"
            case ":${'$'}CURRENT:" in
                *":${'$'}SERVICE:"*) echo SERVICE_ALREADY_ENABLED ;;
                *)
                    if [ -n "${'$'}CURRENT" ] && [ "${'$'}CURRENT" != "null" ]; then
                        CURRENT="${'$'}CURRENT:${'$'}SERVICE"
                    else
                        CURRENT="${'$'}SERVICE"
                    fi
                    settings put secure enabled_accessibility_services "${'$'}CURRENT" || exit 10
                    echo SERVICE_ENABLED
                    ;;
            esac
            settings put secure accessibility_enabled 1 || exit 11
            echo "ENABLED_SERVICES=$(settings get secure enabled_accessibility_services 2>/dev/null)"
        """.trimIndent()

        Thread {
            try {
                val process = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
                val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
                val exitCode = process.waitFor()
                runOnUiThread {
                    accessibilityEnabled = isAdCloseAccessibilityEnabled()
                    if (exitCode == 0 && accessibilityEnabled) {
                        Toast.makeText(this, "Специальные возможности AdsClient включены через Shizuku", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(
                            this,
                            "Не удалось включить службу через Shizuku (код $exitCode): ${output.take(240)}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    accessibilityEnabled = isAdCloseAccessibilityEnabled()
                    Toast.makeText(this, "Ошибка включения Accessibility: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun requestFreeformLaunch() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "Запустите сервер Shizuku и повторите попытку", Toast.LENGTH_LONG).show()
            return
        }
        try {
            when (Shizuku.checkSelfPermission()) {
                PackageManager.PERMISSION_GRANTED -> launchAdsClientInFreeform()
                else -> Shizuku.requestPermission(shizukuRequestCode)
            }
        } catch (error: Exception) {
            Toast.makeText(this, "Ошибка Shizuku: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun launchAdsClientInFreeform() {
        FreeformWindowController.launchApp(this) { success, output ->
            runOnUiThread {
                val message = if (success) "AdsClient запущен в Freeform" else "Freeform не запущен: $output"
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdsCoinApp(
    activity: MainActivity,
    onLaunchFreeform: () -> Unit,
    onEnableAccessibility: () -> Unit,
    accessibilityEnabled: Boolean
) {
    val scope = rememberCoroutineScope()
    val api = remember { AdsCoinApi() }
    val prefs = remember { activity.getSharedPreferences("adscoin_session", 0) }
    var screenPowerMode by remember {
        mutableStateOf(
            activity.getSharedPreferences(ScreenPowerController.PREFS_NAME, 0)
                .getString(ScreenPowerController.KEY_SCREEN_MODE, ScreenPowerController.SCREEN_MODE_DIM)
                ?: ScreenPowerController.SCREEN_MODE_DIM
        )
    }

    fun setScreenPowerMode(mode: String) {
        if (mode != ScreenPowerController.SCREEN_MODE_DIM &&
            mode != ScreenPowerController.SCREEN_MODE_OFF
        ) return
        activity.getSharedPreferences(ScreenPowerController.PREFS_NAME, 0)
            .edit()
            .putString(ScreenPowerController.KEY_SCREEN_MODE, mode)
            .apply()
        screenPowerMode = mode
        ScreenPowerController.applyModeToResumedActivities(activity.application, mode)
    }

    var playerId by remember { mutableStateOf(prefs.getString("player_id", "").orEmpty()) }
    var manualPlayerId by remember { mutableStateOf(prefs.getString("manual_player_id", "").orEmpty()) }
    val cachedProfileIdAtLaunch = remember { loadCachedProfile(prefs)?.id.orEmpty() }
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
    var infiniteMode by remember { mutableStateOf(false) }
    var startInfiniteWhenReady by remember { mutableStateOf(false) }
    var awaitNextConfirm by remember { mutableStateOf(false) }
    var videosCompleted by remember { mutableIntStateOf(0) }
    var rewardInFlight by remember { mutableStateOf(false) }
    var rewardedStatus by remember {
        mutableStateOf(
            if (activity.resources.getIdentifier("cas_settings18t", "raw", activity.packageName) != 0)
                "Встроенная конфигурация CAS найдена. Ожидаем вход в AdsCoin…"
            else "В сборке отсутствует конфигурация CAS из base.apk."
        )
    }
    var rewardedDiagnostics by remember { mutableStateOf(listOf("Диагностика ещё не получена.")) }
    val baseCasId = remember {
        if (activity.resources.getIdentifier("cas_settings18t", "raw", activity.packageName) != 0)
            "com.CDMApps.Faucet"
        else ""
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

    LaunchedEffect(baseCasId, profile?.id, profile?.key.isNullOrBlank()) {
        if (baseCasId.isBlank()) return@LaunchedEffect
        val accountId = profile?.id.orEmpty()
        if (accountId.isBlank() || profile?.key.isNullOrBlank()) {
            rewardedReady = false
            rewardedStatus = "Войдите в AdsCoin заново: для начисления нужен актуальный ключ login.php."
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

    suspend fun restorePlayGamesSession() {
        // Startup must not launch an interactive Google Play Games sign-in flow.
        // Check the existing session only, so login controls remain available when signed out.
        status = "Проверяем существующую авторизацию Google Play Games…"
        try {
            val state = PlayGames.getGamesSignInClient(activity).isAuthenticated().await()
            authenticated = state.isAuthenticated
            if (!state.isAuthenticated) {
                status = "Google Play Games не авторизован. Нажмите кнопку входа."
                return
            }

            val id = PlayGames.getPlayersClient(activity).currentPlayerId.await()
            if (id.isNullOrBlank()) {
                authenticated = false
                status = "Google Play Games авторизован, но Player ID не получен. Нажмите кнопку входа."
                return
            }

            playerId = id
            syncAccount(id)
        } catch (error: Exception) {
            authenticated = false
            status = "Не удалось восстановить сессию Google Play Games: ${error.message ?: error.javaClass.simpleName}"
        }
    }

    LaunchedEffect(Unit) {
        // Prefer the Player ID explicitly captured from the user's own original-app session.
        // It is persisted locally after the first manual login and is not embedded in the public repo.
        if (manualPlayerId.isNotBlank()) {
            loginWithOriginalPlayerId(manualPlayerId)
        } else {
            restorePlayGamesSession()
        }
    }

    // One explicit user action starts each rewarded impression. Infinite mode
    // only offers the next video after the previous reward callback is processed.
    val showRewardedVideo: () -> Unit = {
        val ads = rewardedAds
        if (ads == null || !rewardedReady || rewardInFlight) {
            rewardedStatus = "CAS Rewarded ещё не готово."
        } else {
            awaitNextConfirm = false
            ads.show(
                onRewarded = { proof ->
                    if (rewardInFlight) {
                        rewardedDiagnostics = (listOf("DUPLICATE REWARD CALLBACK IGNORED") + rewardedDiagnostics).take(20)
                    } else {
                        rewardInFlight = true
                        videosCompleted += 1
                        val account = profile
                        val accountId = account?.id.orEmpty()
                        val sessionKey = account?.key.orEmpty()
                        val adPrice = proof.adPrice
                        if (accountId.isBlank() || sessionKey.isBlank()) {
                            rewardedStatus = "Просмотр подтверждён CAS, но нет актуального ключа AdsCoin. Повторно войдите в аккаунт."
                            rewardInFlight = false
                            infiniteMode = false
                            awaitNextConfirm = false
                            rewardedDiagnostics = (listOf("INFINITE STOPPED | missing AdsCoin account/session key; no next ad started") + rewardedDiagnostics).take(20)
                        } else if (adPrice == null || !adPrice.isFinite() || adPrice <= 0.0) {
                            rewardedStatus = "CAS подтвердил награду, но не передал цену показа. plusCoinsForVideo.php не вызван; смотрите диагностику CAS."
                            rewardInFlight = false
                            infiniteMode = false
                            awaitNextConfirm = false
                            rewardedDiagnostics = (listOf("INFINITE STOPPED | CAS reward callback has no valid impression price; no next ad started") + rewardedDiagnostics).take(20)
                        } else {
                            // The original Unity app metadata contains an AdNumber property.
                            // The captured session credited adNumber=1 once, then the server
                            // returned "error" for later requests that incorrectly reused 1.
                            // Continue from the last server-confirmed number; persist only on success.
                            val adNumberPrefKey = "adscoin_ad_number_$accountId"
                            // Existing cached account has already received the captured first
                            // reward (adNumber=1). A genuinely new account starts at 1.
                            val initialConfirmedAdNumber = if (cachedProfileIdAtLaunch == accountId) 1 else 0
                            val adNumber = prefs.getInt(adNumberPrefKey, initialConfirmedAdNumber) + 1
                            scope.launch {
                                var rewardConfirmed = false
                                rewardedStatus = "CAS подтвердил просмотр #$videosCompleted (adNumber=$adNumber). Отправляем серверный запрос начисления…"
                                rewardedDiagnostics = (listOf("ADSCOIN REWARD REQUEST | adNumber=$adNumber | adPrice=$adPrice") + rewardedDiagnostics).take(20)
                                try {
                                    val result = api.plusCoinsForVideo(accountId, adPrice, sessionKey, adNumber)

                                    // plusCoinsForVideo.php returns the credited account balance
                                    // directly. Treat this successful response as authoritative;
                                    // getCoins.php is a separate refresh endpoint and may time out
                                    // even after the reward has already been credited.
                                    balance = result.balance
                                    prefs.edit()
                                        .putString("balance", result.balance)
                                        .putInt(adNumberPrefKey, adNumber)
                                        .apply()
                                    profile = profile?.copy(coins = result.balance)
                                    profile?.let { prefs.edit().putString("profile", it.toJson().toString()).apply() }

                                    rewardedStatus = "Сервер подтвердил начисление #$videosCompleted. Баланс: ${result.balance} COINS; цена показа: $adPrice; стоимость награды: ${result.impressionCost.ifBlank { "—" }}."
                                    rewardedDiagnostics = (listOf("ADSCOIN REWARD OK | response=${result.rawResponse} | balance=${result.balance} | source=plusCoinsForVideo") + rewardedDiagnostics).take(20)
                                    rewardConfirmed = true
                                } catch (error: Exception) {
                                    val message = error.message ?: error.javaClass.simpleName
                                    rewardedStatus = "Не удалось начислить награду через AdsCoin: $message"
                                    rewardedDiagnostics = (listOf("ADSCOIN REWARD FAILED | $message") + rewardedDiagnostics).take(20)
                                } finally {
                                    rewardInFlight = false
                                    if (rewardConfirmed) {
                                        awaitNextConfirm = infiniteMode
                                    } else {
                                        // Never spend another rewarded impression after the server
                                        // rejected the previous credit; wait for explicit user retry.
                                        infiniteMode = false
                                        awaitNextConfirm = false
                                        rewardedDiagnostics = (listOf("INFINITE STOPPED | previous AdsCoin reward was not confirmed") + rewardedDiagnostics).take(20)
                                    }
                                }
                            }
                        }
                    }
                },
                onClosed = {
                    rewardedStatus = "Реклама закрыта. Начисление зависит от серверного подтверждения."
                },
                onError = { message ->
                    rewardedStatus = "Ошибка CAS: $message"
                    infiniteMode = false
                    awaitNextConfirm = false
                }
            )
        }
    }

    // Starting infinite mode also starts the first video automatically.
    // If CAS is still loading, keep the request pending until its ready callback.
    LaunchedEffect(startInfiniteWhenReady, rewardedReady, rewardInFlight) {
        if (startInfiniteWhenReady && infiniteMode && rewardedReady && !rewardInFlight) {
            delay(500L)
            if (startInfiniteWhenReady && infiniteMode && rewardedReady && !rewardInFlight) {
                startInfiniteWhenReady = false
                showRewardedVideo()
            }
        }
    }
    // After a rewarded callback and confirmed server update, wait for CAS
    // to finish dismissing/reloading the next ad, then start it automatically.
    LaunchedEffect(infiniteMode, awaitNextConfirm, rewardedReady, rewardInFlight) {
        if (infiniteMode && awaitNextConfirm && rewardedReady && !rewardInFlight) {
            delay(1_000L)
            if (infiniteMode && awaitNextConfirm && rewardedReady && !rewardInFlight) {
                showRewardedVideo()
            }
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
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Окна и управление", style = MaterialTheme.typography.titleMedium)
                                Button(
                                    onClick = onLaunchFreeform,
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Запустить AdsClient в Freeform через Shizuku") }
                                Button(
                                    onClick = onEnableAccessibility,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        if (accessibilityEnabled) "Специальные возможности включены"
                                        else "Включить специальные возможности через Shizuku"
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Открыть настройки специальных возможностей") }
                                Text(
                                    if (accessibilityEnabled)
                                        "Служба AdsClient активна. Shizuku добавляет её в список включённых служб, не отключая остальные."
                                    else
                                        "Для автоматического поиска X, Google Play и Back включите службу AdsClient. Нужен запущенный Shizuku и выданное ему разрешение.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Режим экрана", style = MaterialTheme.typography.titleMedium)
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (screenPowerMode == ScreenPowerController.SCREEN_MODE_DIM) {
                                        Button(
                                            onClick = { setScreenPowerMode(ScreenPowerController.SCREEN_MODE_DIM) },
                                            modifier = Modifier.weight(1f)
                                        ) { Text("Тусклый") }
                                    } else {
                                        OutlinedButton(
                                            onClick = { setScreenPowerMode(ScreenPowerController.SCREEN_MODE_DIM) },
                                            modifier = Modifier.weight(1f)
                                        ) { Text("Тусклый") }
                                    }
                                    if (screenPowerMode == ScreenPowerController.SCREEN_MODE_OFF) {
                                        Button(
                                            onClick = { setScreenPowerMode(ScreenPowerController.SCREEN_MODE_OFF) },
                                            modifier = Modifier.weight(1f)
                                        ) { Text("Чёрный экран") }
                                    } else {
                                        OutlinedButton(
                                            onClick = { setScreenPowerMode(ScreenPowerController.SCREEN_MODE_OFF) },
                                            modifier = Modifier.weight(1f)
                                        ) { Text("Чёрный экран") }
                                    }
                                }
                                Text(
                                    if (screenPowerMode == ScreenPowerController.SCREEN_MODE_DIM)
                                        "Окно остаётся включённым с комфортной пониженной яркостью 15%; MAX продолжает показ."
                                    else
                                        "Яркость окна устанавливается в 0%; Android и MAX продолжают работать.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Icon(Icons.Default.PlayCircle, null, Modifier.size(56.dp).align(Alignment.CenterHorizontally))
                        Text("Rewarded-видео · CAS Mediation", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Реклама загружается через CAS Mediation с конфигурацией исходного приложения. Для показа используйте кнопку ниже.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (infiniteMode) {
                            Text(
                                "Бесконечный просмотр · завершено: $videosCompleted",
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleSmall
                            )
                        }
                        Button(
                            enabled = rewardedReady && !busy && !rewardInFlight &&
                                !(infiniteMode && awaitNextConfirm),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = showRewardedVideo
                        ) {
                            Text(
                                when {
                                    !rewardedReady -> "Загрузка рекламы…"
                                    infiniteMode && videosCompleted == 0 -> "Смотреть первое видео"
                                    else -> "Смотреть видео"
                                }
                            )
                        }
                        if (infiniteMode && awaitNextConfirm && !rewardedReady && !rewardInFlight) {
                            Text("Загружаем следующее видео…", style = MaterialTheme.typography.bodySmall)
                        }
                        if (!infiniteMode) {
                            OutlinedButton(
                                enabled = !busy && !rewardInFlight && !profile?.id.isNullOrBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    infiniteMode = true
                                    startInfiniteWhenReady = true
                                    awaitNextConfirm = false
                                    videosCompleted = 0
                                    rewardedStatus = "Бесконечный просмотр включён. Запускаем первое видео автоматически…"
                                }
                            ) { Text("Бесконечный просмотр") }
                        } else {
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    infiniteMode = false
                                    startInfiniteWhenReady = false
                                    awaitNextConfirm = false
                                    rewardedStatus = "Бесконечный просмотр остановлен."
                                }
                            ) { Text("Стоп") }
                        }
                        Text(rewardedStatus, style = MaterialTheme.typography.bodySmall)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Конфигурация рекламы", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (baseCasId.isBlank())
                                        "В этой сборке нет встроенного cas_settings18t.json. Сборка должна быть создана из оригинального base.apk."
                                    else "Настройки CAS встроены из base.apk. Выбор APK и внешние файлы в приложении не требуются.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text("CAS ID: ${baseCasId.ifBlank { "не встроен" }}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Диагностика CAS 4.8.3", style = MaterialTheme.typography.titleMedium)
                                Text("Сборка: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_TYPE}", style = MaterialTheme.typography.bodySmall)
                                Text("Git SHA: ${BuildConfig.GIT_SHA}", style = MaterialTheme.typography.bodySmall)
                                Text("CAS ID и настройки: встроены из base.apk", style = MaterialTheme.typography.bodySmall)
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
            isPersonalizedAds = json.optString("isPersonalizedAds"),
            key = ""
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
