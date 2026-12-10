package com.horchestra.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.horchestra.hods.presentation.GitConnectionScreen
import com.horchestra.presentation.chat.ChatWorkspaceScreen
import dagger.hilt.android.AndroidEntryPoint

private enum class MainDestination(val label: String) {
    HOME("Главная"),
    CHATS("Чаты"),
    MODELS("Модели"),
    DEVELOPMENT("Разработка"),
    SETTINGS("Настройки")
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    HOrchestraApp()
                }
            }
        }
    }
}

@Composable
private fun HOrchestraApp() {
    var destination by remember { mutableStateOf(MainDestination.HOME) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                MainDestination.values().forEach { item ->
                    NavigationBarItem(
                        selected = destination == item,
                        onClick = { destination = item },
                        icon = {
                            Icon(
                                imageVector = when (item) {
                                    MainDestination.HOME -> Icons.Filled.Home
                                    MainDestination.CHATS -> Icons.Filled.Chat
                                    MainDestination.MODELS -> Icons.Filled.SmartToy
                                    MainDestination.DEVELOPMENT -> Icons.Filled.Code
                                    MainDestination.SETTINGS -> Icons.Filled.Settings
                                },
                                contentDescription = item.label
                            )
                        },
                        label = { Text(item.label) }
                    )
                }
            }
        }
    ) { padding ->
        Surface(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (destination) {
                MainDestination.HOME -> HomeWorkspace(
                    onOpenChats = { destination = MainDestination.CHATS },
                    onOpenModels = { destination = MainDestination.MODELS },
                    onOpenDevelopment = { destination = MainDestination.DEVELOPMENT }
                )
                MainDestination.CHATS -> ChatWorkspaceScreen()
                MainDestination.MODELS -> ModelsWorkspace()
                MainDestination.DEVELOPMENT -> GitConnectionScreen()
                MainDestination.SETTINGS -> SettingsWorkspace()
            }
        }
    }
}

@Composable
private fun HomeWorkspace(
    onOpenChats: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenDevelopment: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("H-Orchestra", style = MaterialTheme.typography.headlineLarge)
        Text("Рабочее пространство интеллектуального оркестратора", style = MaterialTheme.typography.bodyLarge)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Диалоги", style = MaterialTheme.typography.titleMedium)
                Text("Создавайте и продолжайте разговоры. История сохраняется локально на устройстве.")
                Button(onClick = onOpenChats) { Text("Открыть чаты") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Модели и провайдеры", style = MaterialTheme.typography.titleMedium)
                Text("Проверка состояния доступных языковых моделей.")
                Button(onClick = onOpenModels) { Text("Открыть модели") }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Разработка ПО", style = MaterialTheme.typography.titleMedium)
                Text("Подключения GitHub, GitLab и Gitea.")
                Button(onClick = onOpenDevelopment) { Text("Открыть разработку") }
            }
        }
    }
}

@Composable
private fun ModelsWorkspace() {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Модели и провайдеры", style = MaterialTheme.typography.headlineMedium)
        Text("Реестр провайдеров в текущей конфигурации приложения пуст.")
        Text("Поддерживаемые адаптеры в кодовой базе: OpenAI, DeepSeek, Qwen, GigaChat и YandexGPT.")
        Text("Экран добавления LLM-провайдеров и безопасного ввода API-ключей ещё предстоит подключить. Поэтому отправка запросов к моделям пока недоступна.")
    }
}

@Composable
private fun SettingsWorkspace() {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Настройки", style = MaterialTheme.typography.headlineMedium)
        Text("H-Orchestra 2.7")
        Text("Локальная база диалогов: Room.")
        Text("Семантическая маршрутизация использует fallback на лексическую классификацию, если локальные эмбеддинги не настроены.")
        Text("Настройки провайдеров, режимов оркестрации и безопасности будут добавлены отдельными экранами.")
    }
}
