package app.horchestra.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.horchestra.core.AdapterResult
import app.horchestra.core.OrchestrationResult
import app.horchestra.core.Reliability

@Composable
fun ReliabilityChip(reliability: Reliability) {
    val scheme = MaterialTheme.colorScheme
    val (container, content): Pair<Color, Color> = when (reliability) {
        Reliability.HIGH -> scheme.primaryContainer to scheme.onPrimaryContainer
        Reliability.MEDIUM -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        Reliability.LOW -> scheme.errorContainer to scheme.onErrorContainer
        else -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Surface(color = container, contentColor = content, shape = RoundedCornerShape(50)) {
        Text(
            reliability.label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
fun AnswerBlock(a: AdapterResult) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val meta = buildString {
            append(a.provider.title)
            append(" · ")
            append(if (a.ok) "${a.latencyMs} мс" else "ошибка: ${a.errorKind ?: "?"}")
            a.tokens?.let { append(" · $it ток.") }
        }
        Text(meta, style = MaterialTheme.typography.labelLarge)
        SelectionContainer {
            Text(
                a.content.ifBlank { "—" },
                style = MaterialTheme.typography.bodyMedium,
                color = if (a.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
fun ResultCard(result: OrchestrationResult, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    var expanded by rememberSaveable(result.id) { mutableStateOf(false) }

    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReliabilityChip(result.reliability)
            Text(
                "${result.taskType.title} · сложность ${"%.2f".format(result.complexity)}" +
                    (result.arbiter?.let { " · арбитр ${it.title}" } ?: ""),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (result.finalAnswer.isNotBlank()) {
                SelectionContainer { Text(result.finalAnswer, style = MaterialTheme.typography.bodyLarge) }
            }
            result.notes.forEach {
                Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (result.finalAnswer.isNotBlank()) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(result.finalAnswer)) }) { Text("Копировать") }
                }
                if (result.answers.isNotEmpty()) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Скрыть ответы моделей" else "Ответы моделей (${result.answers.size})")
                    }
                }
            }
            if (expanded) {
                if (result.conflicts.isNotEmpty()) {
                    Text("Расхождения", style = MaterialTheme.typography.titleSmall)
                    result.conflicts.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                }
                if (result.agreed.isNotEmpty()) {
                    Text("Совпадения", style = MaterialTheme.typography.titleSmall)
                    result.agreed.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                }
                if (result.lexicalSimilarity > 0.0) {
                    Text(
                        "Лексическое сходство ответов: ${(result.lexicalSimilarity * 100).toInt()}% (справочно)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                result.answers.forEach { AnswerBlock(it) }
            }
        }
    }
}
