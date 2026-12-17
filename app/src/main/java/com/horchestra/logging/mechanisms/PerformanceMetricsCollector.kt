package com.horchestra.logging.mechanisms

import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.OperationContext
import javax.inject.Inject

data class PerformanceSnapshot(
    val cpuPercent: Double? = null,
    val memoryBytes: Long? = null,
    val durationMs: Long? = null,
    val queueDepth: Int? = null,
    val cpuTimeMs: Long? = null,
    val freeMemoryBytes: Long? = null,
    val maxMemoryBytes: Long? = null
) {
    init {
        require(cpuPercent == null || cpuPercent in 0.0..100.0)
        require(memoryBytes == null || memoryBytes >= 0)
        require(durationMs == null || durationMs >= 0)
        require(queueDepth == null || queueDepth >= 0)
        require(cpuTimeMs == null || cpuTimeMs >= 0)
        require(freeMemoryBytes == null || freeMemoryBytes >= 0)
        require(maxMemoryBytes == null || maxMemoryBytes >= 0)
    }
}

class PerformanceMetricsCollector @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun record(context: OperationContext, component: String, snapshot: PerformanceSnapshot) {
        require(component.isNotBlank())
        val attributes = buildMap {
            snapshot.cpuPercent?.let { put("cpu_percent", it.toString()) }
            snapshot.memoryBytes?.let { put("memory_bytes", it.toString()) }
            snapshot.queueDepth?.let { put("queue_depth", it.toString()) }
            snapshot.cpuTimeMs?.let { put("process_cpu_time_ms", it.toString()) }
            snapshot.freeMemoryBytes?.let { put("free_memory_bytes", it.toString()) }
            snapshot.maxMemoryBytes?.let { put("max_memory_bytes", it.toString()) }
        }
        logging.recordMechanismEvent(context, component, "PERFORMANCE_SNAPSHOT", "Performance metrics collected", LogEventCategory.PERFORMANCE, attributes = attributes, durationMs = snapshot.durationMs)
    }
}
