package com.horchestra.hods.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun HodsAgentScreen(viewModel: HodsAgentViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val agents by viewModel.agents.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Сопряжение HODS Agent", style = MaterialTheme.typography.titleLarge)
        Text(
            "Подключите рабочую станцию Astra Linux SE 1.8.6. Соединение выполняется только по HTTPS с проверкой TLS pin.",
            style = MaterialTheme.typography.bodyMedium
        )
        OutlinedTextField(
            value = state.baseUrl,
            onValueChange = viewModel::onBaseUrl,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("HTTPS-адрес агента") },
            placeholder = { Text("https://192.168.1.10:9443") },
            singleLine = true
        )
        OutlinedTextField(
            value = state.pairingCode,
            onValueChange = viewModel::onPairingCode,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Одноразовый код сопряжения") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true
        )
        OutlinedTextField(
            value = state.certificatePin,
            onValueChange = viewModel::onCertificatePin,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("TLS SPKI SHA-256 pin (Base64)") },
            singleLine = true
        )
        Button(
            onClick = viewModel::pair,
            enabled = !state.isPairing && state.baseUrl.isNotBlank() &&
                state.pairingCode.isNotBlank() && state.certificatePin.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.isPairing) CircularProgressIndicator()
            else Text("Сопрячь агент")
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.pairedAgent?.let {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Агент успешно зарегистрирован", style = MaterialTheme.typography.titleMedium)
                    Text("ID: ${it.id}")
                    Text("Платформа: ${it.platform}")
                    Text("Состояние: ${it.status}")
                }
            }
        }
        HorizontalDivider()
        Text("Зарегистрированные агенты", style = MaterialTheme.typography.titleMedium)
        if (agents.isEmpty()) Text("Агенты пока не сопряжены.")
        agents.forEach { agent ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(agent.runtimeId, style = MaterialTheme.typography.titleSmall)
                    Text("Платформа: ${agent.platform} · Состояние: ${agent.status}")
                    Text("ID: ${agent.id}", style = MaterialTheme.typography.bodySmall)
                    Text(agent.capabilitiesJson, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
