package ru.adscoin.client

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
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AdsCoinApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdsCoinApp() {
    val scope = rememberCoroutineScope()
    val api = remember { AdsCoinApi() }
    var playerId by remember { mutableStateOf("") }
    var userId by remember { mutableStateOf("") }
    var balance by remember { mutableStateOf("—") }
    var status by remember { mutableStateOf("Укажите Google Play Games Player ID или подключите GPGS позже.") }
    var busy by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }

    MaterialTheme {
        Scaffold(
            topBar = { TopAppBar(title = { Text("AdsCoin Client") }) },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                        icon = { Icon(Icons.Default.AccountCircle, null) }, label = { Text("Профиль") })
                    NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                        icon = { Icon(Icons.Default.PlayCircle, null) }, label = { Text("Видео") })
                    NavigationBarItem(selected = tab == 2, onClick = { tab = 2 },
                        icon = { Icon(Icons.Default.History, null) }, label = { Text("История") })
                }
            }
        ) { padding ->
            Column(
                Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("ТЕКУЩИЙ БАЛАНС", style = MaterialTheme.typography.labelMedium)
                        Text("$balance COINS", style = MaterialTheme.typography.headlineMedium)
                        Text("Внутренний ID: ${userId.ifBlank { "не получен" }}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }

                when (tab) {
                    0 -> {
                        Text("Авторизация", style = MaterialTheme.typography.titleLarge)
                        OutlinedTextField(
                            value = playerId, onValueChange = { playerId = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Google Play Games Player ID") },
                            singleLine = true
                        )
                        Button(
                            enabled = !busy && playerId.isNotBlank(),
                            onClick = {
                                scope.launch {
                                    busy = true
                                    status = "Выполняется вход…"
                                    runCatching { api.login(playerId.trim()) }
                                        .onSuccess { result ->
                                            userId = result.userId
                                            status = result.message
                                            if (result.userId.isNotBlank()) {
                                                runCatching { api.getBalance(result.userId) }
                                                    .onSuccess { balance = it }
                                                    .onFailure { status = "Вход выполнен, баланс не загружен: ${it.message}" }
                                            }
                                        }
                                        .onFailure { status = "Ошибка входа: ${it.message}" }
                                    busy = false
                                }
                            }
                        ) { Text(if (busy) "Подождите…" else "Войти и загрузить баланс") }
                        Text(status, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Интеграция Google Play Games будет подключена после настройки OAuth/GPGS проекта. " +
                                "Поле Player ID временное и предназначено для тестирования API.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    1 -> {
                        Text("Rewarded-видео", style = MaterialTheme.typography.titleLarge)
                        Icon(Icons.Default.PlayCircle, null, Modifier.size(56.dp).align(Alignment.CenterHorizontally))
                        Text("CAS Manager ID и Ad Unit ID оставлены пустыми. Добавьте их в CasConfig.kt после получения настроек рекламного кабинета.")
                        Button(onClick = { status = "CAS ещё не настроен. Заполните CasConfig.kt и подключите официальный CAS SDK." }) {
                            Text("Смотреть видео")
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall)
                        Text("Награда появится только после подтверждения рекламной сети и сервера AdsCoin.")
                    }
                    else -> {
                        Icon(Icons.Default.CardGiftcard, null, Modifier.size(48.dp))
                        Text("История начислений", style = MaterialTheme.typography.titleLarge)
                        Text("Endpoint и формат истории пока не подтверждены. Экран подготовлен; подключение добавим после анализа ответа getPaymentsHistory.php.")
                    }
                }
            }
        }
    }
}
