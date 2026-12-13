package com.horchestra.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.horchestra.hods.presentation.GitConnectionScreen
import com.horchestra.presentation.chat.ChatWorkspaceScreen
import com.horchestra.presentation.diagnostics.DiagnosticsScreen
import com.horchestra.presentation.embedding.EmbeddingModelSetupScreen
import com.horchestra.presentation.models.ProviderSetupScreen
import dagger.hilt.android.AndroidEntryPoint

private enum class MainDestination(val label: String) {
    HOME("Главная"), CHATS("Чаты"), MODELS("Модели"), EMBEDDINGS("Эмбеддинги"),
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
                    onOpenDevelopment = { destination = MainDestination.DEVELOPMENT },
                    onOpenEmbeddings = { destination = MainDestination.EMBEDDINGS }
                )
                MainDestination.CHATS -> ChatWorkspaceScreen()
                MainDestination.MODELS -> ProviderSetupScreen()
                MainDestination.EMBEDDINGS -> EmbeddingModelSetupScreen()
                MainDestination.DEVELOPMENT -> GitConnectionScreen()
                MainDestination.DIAGNOSTICS -> DiagnosticsScreen()
                MainDestination.SETTINGS -> SettingsWorkspace()
            }
        }
    }
}

@Composable
private fun HomeWorkspace(onOpenChats: () -> Unit, onOpenModels: () -> Unit, onOpenDevelopment: () -> Unit, onOpenEmbeddings: () -> Unit) {
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    if (aboutOpen) AlertDialog(
        onDismissRequest = { aboutOpen = false },
        title = { Text("О программе H-Orchestra") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Версия 2.7")
                Text("H-Orchestra — рабочее пространство для общения с языковыми моделями, управления диалогами, анализа документов и локальной семантической обработки.")
                Text("Конфиденциальность: чаты и прикреплённые файлы хранятся в закрытом хранилище приложения на устройстве. При отправке запроса внешнему провайдеру текст запроса и добавленный к нему извлечённый текст документов передаются выбранному провайдеру и обрабатываются по его правилам конфиденциальности. Не прикрепляйте секретные данные без проверки условий провайдера.")
                Text("Автор и правообладатель: Гуляев Алексей Алексеевич. © 2026. Все права защищены.")
                Text("Лицензионные права: программное обеспечение и его элементы предоставляются для использования в соответствии с лицензией, сопровождающей конкретный выпуск. Копирование, распространение и изменение за пределами предоставленных лицензией прав требуют разрешения правообладателя.")
                Text("Условия использования: пользователь отвечает за законность загружаемых материалов, проверку ответов ИИ и соблюдение условий подключённых сервисов. Программа предоставляется «как есть»; доступность внешних моделей зависит от их провайдеров.")
            }
        },
        confirmButton = { TextButton(onClick = { aboutOpen = false }) { Text("Закрыть") } }
    )
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text("H-Orchestra", style = MaterialTheme.typography.headlineLarge)
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer) {
                IconButton(onClick = { aboutOpen = true }) {
                    Text("?", style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }
        }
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
            Text("Локальная семантическая модель", style = MaterialTheme.typography.titleMedium)
            Text("Импорт ONNX-модели эмбеддингов и проверка её пакета.")
            Button(onClick = onOpenEmbeddings) { Text("Настроить эмбеддинги") }
            Text("Разработка ПО", style = MaterialTheme.typography.titleMedium)
            Button(onClick = onOpenDevelopment) { Text("Открыть разработку") }
        } }
    }
}

@Composable
private fun SettingsWorkspace() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("orchestration_settings", 0) }
    val profiles = listOf("ECONOMY", "BALANCED", "HIGH_QUALITY", "EXPERT")
    var profile by rememberSaveable { mutableStateOf(prefs.getString("route_profile", "ECONOMY")?.takeIf { it in profiles } ?: "ECONOMY") }
    var timeout by rememberSaveable { mutableStateOf(prefs.getInt("model_timeout_seconds", 30).toString()) }
    var status by rememberSaveable { mutableStateOf("Параметры применяются к новым запросам.") }

    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Настройки", style = MaterialTheme.typography.headlineMedium)
        Text("H-Orchestra 2.7")
        Text("Профиль маршрутизации", style = MaterialTheme.typography.titleMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            profiles.forEachIndexed { index, value ->
                SegmentedButton(
                    selected = profile == value,
                    onClick = { profile = value },
                    shape = SegmentedButtonDefaults.itemShape(index, profiles.size)
                ) { Text(when (value) {
                    "ECONOMY" -> "Экономный"
                    "BALANCED" -> "Сбаланс."
                    "HIGH_QUALITY" -> "Качество"
                    else -> "Эксперт"
                }) }
            }
        }
        OutlinedTextField(
            value = timeout,
            onValueChange = { timeout = it.filter(Char::isDigit).take(3) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Тайм-аут одной модели, секунд (5–300)") },
            singleLine = true
        )
        Text("Семантическая маршрутизация использует лексический fallback, пока локальные эмбеддинги не настроены и не откалиброваны.")
        Text("Диалоги и метаданные провайдеров хранятся в Room. API-ключи хранятся отдельно в зашифрованном хранилище Android Keystore.")
        Button(onClick = {
            val seconds = timeout.toIntOrNull()?.coerceIn(5, 300) ?: 30
            timeout = seconds.toString()
            prefs.edit()
                .putString("route_profile", profile)
                .putInt("model_timeout_seconds", seconds)
                .apply()
            status = "Сохранено. Профиль и тайм-аут применяются к новым запросам."
        }) { Text("Сохранить настройки") }
        Text(status, style = MaterialTheme.typography.bodySmall)
    }
}
