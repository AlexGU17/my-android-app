package app.horchestra.data

import android.content.Context
import app.horchestra.core.AppJson
import app.horchestra.core.OrchestrationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** История запросов: JSON-файл во внутреннем хранилище приложения (не попадает в бэкап). */
class HistoryStore(context: Context) {
    private val dir = context.applicationContext.filesDir
    private val file = File(dir, "history.json")
    private val mutex = Mutex()
    private val serializer = ListSerializer(OrchestrationResult.serializer())

    private val _items = MutableStateFlow<List<OrchestrationResult>>(emptyList())
    val items: StateFlow<List<OrchestrationResult>> = _items.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        mutex.withLock { _items.value = readFile() }
    }

    suspend fun add(result: OrchestrationResult) = mutate { list -> (listOf(result) + list).take(MAX_ITEMS) }
    suspend fun delete(id: String) = mutate { list -> list.filterNot { it.id == id } }
    suspend fun clear() = mutate { emptyList() }

    private suspend fun mutate(change: (List<OrchestrationResult>) -> List<OrchestrationResult>) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val updated = change(_items.value)
                writeFile(updated)
                _items.value = updated
            }
        }

    private fun readFile(): List<OrchestrationResult> = runCatching {
        if (file.exists()) AppJson.decodeFromString(serializer, file.readText()) else emptyList()
    }.getOrDefault(emptyList())

    private fun writeFile(list: List<OrchestrationResult>) {
        val tmp = File(dir, "history.json.tmp")
        tmp.writeText(AppJson.encodeToString(serializer, list))
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private companion object {
        const val MAX_ITEMS = 100
    }
}
