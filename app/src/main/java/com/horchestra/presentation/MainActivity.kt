package com.horchestra.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Card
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
import com.horchestra.presentation.diagnostics.DiagnosticsScreen
import com.horchestra.presentation.models.ProviderSetupScreen
import dagger.hilt.android.AndroidEntryPoint

private enum class MainDestination(val label: String) {
    HOME("Главная"), CHATS("Чаты"), MODELS("Модели"),
    DEVELOPMENT("Разработка"), DIAGNOSTICS("Диагностика"), SETTINGS("Настройки")
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { HOrchestraApp() } } }
    }
}

@Composable
private fun HOrchestraApp() {
    var destination by remember { mutableStateOf(MainDestination.HOME) }
    Scaffold(bottomBar = {
        NavigationBar {
            MainDestination.values().forEach { item ->
                NavigationBarItem(selected = destination == item, onClick = { destination = item },
                    icon = { Text(item.label.take(1)) }, label = { Text(item.label) })
            }
        }
    }) { padding ->
        Surface(Modifier.fillMaxSize().padding(padding)) {
            when (destination) {
                MainDestination.HOME -> HomeWorkspace(
                    onOpenChats = { destination = MainDestination.CHATS },
                    onOpenModels = { destination = MainDestination.MODELS },
                    onOpenDevelopment = { destination = MainDestination.DEVELOPMENT }
                )
                MainDestination.CHATS -> ChatWorkspaceScreen()
                MainDestination.MODELS -> ProviderSetupScreen()
                MainDestination.DEVELOPMENT -> GitConnectionScreen()
                MainDestination.DIAGNOSTICS -> DiagnosticsScreen()
                MainDestination.SETTINGS -> SettingsWorkspace()
            }
        }
    }
}

@Composable
private fun HomeWorkspace(onOpenChats: () -> Unit, onOpenModels: () -> Unit, onOpenDevelopment: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("H-Orchestra", style = MaterialTheme.typography.headlineLarge)
        Text("Рабочее пространство интеллектуального оркестратора", style = MaterialTheme.typography.bodyLarge)
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Диалоги", style = MaterialTheme.typography.titleMedium)
            Text("История сохраняется локально на устройстве.")
            Button(onClick = onOpenChats) { Text("Открыть чаты") }
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Модели и провайдеры", style = MaterialTheme.typography.titleMedium)
            Button(onClick = onOpenModels) { Text("Открыть модели") }
        } }
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Разработка ПО", style = MaterialTheme.typography.titleMedium)
            Button(onClick = onOpenDevelopment) { Text("Открыть разработку") }
        } }
    }
}

@Composable
private fun SettingsWorkspace() {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineMedium)
        Text("H-Orchestra 2.7")
        Text("Локальная база диалогов: Room.")
        Text("Семантическая маршрутизация использует fallback на лексическую классификацию, если локальные эмбеддинги не настроены.")
    }
}