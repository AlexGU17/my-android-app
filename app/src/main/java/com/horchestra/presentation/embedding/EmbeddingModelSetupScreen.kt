package com.horchestra.presentation.embedding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.horchestra.embedding.model.EmbeddingModelImportViewModel

@Composable
fun EmbeddingModelSetupScreen(viewModel: EmbeddingModelImportViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(viewModel::importTree)
    }
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Локальная модель эмбеддингов", style = MaterialTheme.typography.headlineMedium)
        Text("Инференс выполняется на устройстве через ONNX Runtime. Интернет для вычисления векторов не требуется.")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Формат пакета", style = MaterialTheme.typography.titleMedium)
                Text("Каталог должен содержать manifest.json, model.onnx и vocab.txt. Модель должна принимать input_ids и attention_mask (token_type_ids — опционально) и возвращать sentence vector [1, hidden] либо token vectors [1, sequence, hidden].")
                Text("Manifest содержит embeddingModelId, modelVersion, dimensions, maxInputTokens, sha256, minApiLevel и license.")
            }
        }
        Button(onClick = { picker.launch(null) }, enabled = !state.busy) { Text(if (state.busy) "Импорт…" else "Выбрать каталог модели") }
        Text(state.message, style = MaterialTheme.typography.bodyMedium)
        Text("Без утверждённого набора прототипов и калибровки SemanticRouter не влияет на маршрутизацию. Используется лексический fallback.", style = MaterialTheme.typography.bodySmall)
    }
}