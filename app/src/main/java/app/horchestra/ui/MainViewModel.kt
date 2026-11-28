package app.horchestra.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.horchestra.HOrchestraApp
import app.horchestra.core.AdapterResult
import app.horchestra.core.Mode
import app.horchestra.core.OrchestrationResult
import app.horchestra.core.OrchestratorEvent
import app.horchestra.core.ProviderId
import app.horchestra.data.ProviderForm
import app.horchestra.security.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class ChatItem(
    val id: String,
    val prompt: String,
    val mode: Mode,
    val status: String,
    val partial: List<AdapterResult>,
    val result: OrchestrationResult?,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as HOrchestraApp).container

    private val _chat = MutableStateFlow<List<ChatItem>>(emptyList())
    val chat: StateFlow<List<ChatItem>> = _chat.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    val settings = c.settings.snapshot
    val history = c.history.items

    private val _certInstalled = MutableStateFlow(c.certs.installed)
    val certInstalled: StateFlow<Boolean> = _certInstalled.asStateFlow()

    private val _certMessage = MutableStateFlow<String?>(null)
    val certMessage: StateFlow<String?> = _certMessage.asStateFlow()

    private val _tests = MutableStateFlow<Map<ProviderId, String>>(emptyMap())
    val tests: StateFlow<Map<ProviderId, String>> = _tests.asStateFlow()

    private var job: Job? = null

    init {
        viewModelScope.launch { c.history.load() }
    }

    // ---- чат ----
    fun send(prompt: String, mode: Mode) {
        val text = prompt.trim()
        if (text.isEmpty() || _busy.value) return
        val id = UUID.randomUUID().toString()
        _chat.update { it + ChatItem(id, text, mode, "Маршрутизация…", emptyList(), null) }
        _busy.value = true
        job = viewModelScope.launch {
            try {
                c.orchestrator.run(text, mode).collect { ev -> handle(id, ev) }
            } catch (e: CancellationException) {
                patch(id) { it.copy(status = "Отменено") }
                throw e
            } catch (e: Exception) {
                patch(id) { it.copy(status = "Ошибка: ${Redactor.redact(e.message ?: e.javaClass.simpleName)}") }
            } finally {
                _busy.value = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private suspend fun handle(id: String, ev: OrchestratorEvent) {
        when (ev) {
            is OrchestratorEvent.Routed -> patch(id) {
                it.copy(status = "${ev.taskType.title} · сложность ${"%.2f".format(ev.complexity)} · ${ev.providers.joinToString { p -> p.title }}")
            }
            is OrchestratorEvent.ModelDone -> patch(id) {
                it.copy(partial = it.partial + ev.result, status = "Получено ${ev.done} из ${ev.total}")
            }
            OrchestratorEvent.Arbitrating -> patch(id) { it.copy(status = "Арбитраж…") }
            is OrchestratorEvent.Finished -> {
                patch(id) { it.copy(status = "", result = ev.result) }
                if (c.settings.saveHistory && ev.result.answers.isNotEmpty()) c.history.add(ev.result)
            }
        }
    }

    private fun patch(id: String, change: (ChatItem) -> ChatItem) {
        _chat.update { list -> list.map { if (it.id == id) change(it) else it } }
    }

    // ---- история ----
    fun deleteHistory(id: String) {
        viewModelScope.launch { c.history.delete(id) }
    }

    fun clearHistory() {
        viewModelScope.launch { c.history.clear() }
    }

    // ---- настройки ----
    fun saveProvider(id: ProviderId, form: ProviderForm) = c.settings.saveProvider(id, form)

    fun clearKey(id: ProviderId) = c.settings.clearKey(id)

    fun saveGlobal(timeoutSec: Int, maxTokens: Int, arbiter: ProviderId, russianOnly: Boolean, saveHistory: Boolean) =
        c.settings.saveGlobal(timeoutSec, maxTokens, arbiter, russianOnly, saveHistory)

    fun testProvider(id: ProviderId) {
        viewModelScope.launch {
            _tests.update { it + (id to "Проверка…") }
            val r = c.registry.get(id).complete("Ответь одним словом: ок", null)
            val text = if (r.ok) "OK · ${r.latencyMs} мс" else "Ошибка (${r.errorKind}): ${r.content.take(200)}"
            _tests.update { it + (id to text) }
        }
    }

    fun importCert(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { c.certs.import(uri) }
                .onSuccess { n ->
                    _certInstalled.value = true
                    _certMessage.value = "Сертификатов импортировано: $n"
                }
                .onFailure { _certMessage.value = "Не удалось импортировать: ${it.message}" }
        }
    }

    fun removeCert() {
        c.certs.remove()
        _certInstalled.value = false
        _certMessage.value = "Сертификат удалён"
    }
}
