package com.horchestra.presentation.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ChatWorkspaceScreen(viewModel: ChatWorkspaceViewModel = hiltViewModel()) {
    val conversations by viewModel.conversationList.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val selectedId by viewModel.selectedId.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Чаты", style = MaterialTheme.typography.headlineMedium)
            Button(onClick = { viewModel.createConversation() }) { Text("Новый чат") }
        }

        if (conversations.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(0.30f, fill = true),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(conversations, key = { it.id }) { conversation ->
                    val title = conversation.title?.takeIf { it.isNotBlank() } ?: "Диалог"
                    if (conversation.id == selectedId) {
                        Button(
                            onClick = { viewModel.selectConversation(conversation.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(title) }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.selectConversation(conversation.id) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(title) }
                    }
                }
            }
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Пока нет диалогов")
                    Spacer(Modifier.height(8.dp))
                    Text("Создай новый чат, чтобы начать вести локальную историю.")
                }
            }
        }

        Text("Сообщения", style = MaterialTheme.typography.titleMedium)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages, key = { it.id }) { message ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            if (message.role == "user") "Вы" else "H-Orchestra",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(message.content)
                    }
                }
            }
        }

        if (status != null) {
            Text(status.orEmpty(), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodySmall)
        }

        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Сообщение") },
            enabled = selectedId != null,
            minLines = 2,
            maxLines = 4
        )
        Button(
            onClick = {
                viewModel.sendMessage(draft)
                draft = ""
            },
            enabled = selectedId != null && draft.isNotBlank() && !sending,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (sending) "Отправка…" else "Отправить") }
    }
}
