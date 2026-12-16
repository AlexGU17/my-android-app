package com.horchestra.presentation.diagnostics

import com.horchestra.data.LogEventEntity
import com.horchestra.logging.ExportFormat
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UnifiedDiagnosticsExportFormatterTest {
    private fun event() = LogEventEntity(
        eventId = "event-1", operationId = "op-1", timestamp = 100L,
        level = "ERROR", category = "BUILD", component = "HODS.Build",
        eventName = "hods.build.failed", message = "Build failed", status = "FAILED",
        parentEventId = null, parentOperationId = null, traceId = "op-1", spanId = null, requestId = null,
        conversationId = null, projectId = "project-1", taskId = "task-1",
        agentId = "agent-1", providerId = null, modelId = null, buildId = "build-1",
        testExecutionId = null, gitOperationId = null, durationMs = 20L,
        errorCode = "BUILD_FAILED", exceptionClass = null, operationStage = "BUILD",
        attributesJson = """{"safe":"value"}""", schemaVersion = 1
    )

    @Test
    fun jsonExportRetainsLegacyRecordsAndAddsStructuredUnifiedEvents() {
        val output = UnifiedDiagnosticsExportFormatter.format(
            """{"schemaVersion":"1.2","records":[{"id":"legacy-1"}]}""".toByteArray(),
            listOf(event()), ExportFormat.JSON
        )
        val root = JSONObject(output.toString(Charsets.UTF_8))
        assertEquals(1, root.getJSONArray("records").length())
        assertEquals(1, root.getInt("eventCount"))
        assertEquals("op-1", root.getJSONArray("events").getJSONObject(0).getString("operationId"))
        assertEquals("HODS.Build", root.getJSONArray("events").getJSONObject(0).getString("component"))
    }

    @Test
    fun textExportIncludesOperationCorrelationWithoutDroppingLegacyContent() {
        val output = UnifiedDiagnosticsExportFormatter.format(
            "legacy error row".toByteArray(), listOf(event()), ExportFormat.TXT
        ).toString(Charsets.UTF_8)
        assertTrue(output.contains("legacy error row"))
        assertTrue(output.contains("Unified Core/HODS events"))
        assertTrue(output.contains("operation_id=op-1"))
        assertTrue(output.contains("Build failed"))
    }
}
