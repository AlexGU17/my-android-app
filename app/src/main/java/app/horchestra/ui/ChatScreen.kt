@file:OptIn(ExperimentalMaterial3Api::class)

package app.horchestra.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.horchestra.core.Mode

@Composable
fun ChatScreen(vm: MainViewModel, onHistory: () -> Unit, onSettings: () -> Unit) {
    val chatItems by vm.chat.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(Mode.AUTO) }
    val listState = rememberLazyListState()

    val nothingReady = settings.providers.values.none { it.ready }
    val last = chatItems.lastOrNull()
    LaunchedEffect(chatItems.size, last?.partial?.size, last?.result?.id) {
        if (chatItems.isNotEmpty()) {
            listState.animateScrollToItem(chatItems.lastIndex + if (nothingReady) 1 else 0)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("H-Orchestra") },
                actions = {
                    IconButton(onClick = onHistory) { Icon(Icons.AutoMirrored.Filled.List, contentDescription = "История") }
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, contentDescription = "Настройки") }
                },
            )
        },
        bottomBar = {
            InputBar(
                input = input,
                onInput = { input = it },
                mode = mode,
                onMode = { mode = it },
                busy = busy,
                onSend = {
                    vm.send(input, mode)
                    input = ""
                },
                onCancel = vm::cancel,
            )
        },
    ) { padding ->
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            if (nothingReady) item { SetupBanner(onSettings) }
            items(chatItems, key = { it.id }) { ChatItemView(it) }
        }
    }
}

@Composable
private fun SetupBanner(onSettings: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Добавьте провайдеров", style = MaterialTheme.typography.titleMedium)
            Text(
                "Включите хотя бы одну модель (GigaChat, YandexGPT, DeepSeek, Qwen) и введите свой API-ключ. " +
                    "Ключи хранятся на устройстве в зашифрованном виде.",
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = onSettings) { Text("Открыть настройки") }
        }
    }
}

@Composable
private fun ChatItemView(item: ChatItem) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .align(Alignment.End)
                .widthIn(max = 320.dp),
        ) {
            Text(item.prompt, Modifier.padding(12.dp))
        }
        val result = item.result
        if (result != null) {
            ResultCard(result)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(item.status, style = MaterialTheme.typography.bodyMedium)
            }
            item.partial.forEach {
                val mark = if (it.ok) "✓" else "✗"
                Text(
                    "$mark ${it.provider.title} · ${it.latencyMs} мс",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InputBar(
    input: String,
    onInput: (String) -> Unit,
    mode: Mode,
    onMode: (Mode) -> Unit,
    busy: Boolean,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Mode.entries.forEach { m ->
                    FilterChip(selected = mode == m, onClick = { onMode(m) }, label = { Text(m.title) })
                }
            }
            Text(mode.hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.Bottom) {
                OutlinedTextField(
                    value = input,
                    onValueChange = onInput,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Ваш запрос") },
                    maxLines = 6,
                )
                Spacer(Modifier.width(8.dp))
                if (busy) {
                    IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, contentDescription = "Отмена") }
                } else {
                    IconButton(onClick = onSend, enabled = input.isNotBlank()) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Отправить")
                    }
                }
            }
        }
    }
}
