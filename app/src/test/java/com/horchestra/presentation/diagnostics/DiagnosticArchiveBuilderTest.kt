package com.horchestra.presentation.diagnostics

import java.util.zip.ZipInputStream
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticArchiveBuilderTest {
    @Test
    fun archiveContainsLogEnvironmentUnifiedEventsOperationsAndReadmeEntries() {
        val log = """{"records":[]}""".toByteArray()
        val environment = """{"appId":"app.horchestra"}""".toByteArray()
        val events = """[{"operationId":"op-1"}]""".toByteArray()
        val operations = """[{"operationId":"op-1","eventCount":1}]""".toByteArray()
        val manifest = """{"schemaVersion":1,"eventCount":1}""".toByteArray()
        val archive = DiagnosticArchiveBuilder.build(log, environment, events, operations, manifest)

        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }

        assertEquals(setOf("error-log.json", "environment.json", "unified-events.json", "operations.json", "manifest.json", "README.txt"), entries.keys)
        assertEquals(log.toString(Charsets.UTF_8), entries["error-log.json"])
        assertEquals(environment.toString(Charsets.UTF_8), entries["environment.json"])
        assertTrue(entries["README.txt"].orEmpty().contains("sanitised error log"))
        assertTrue(entries["unified-events.json"].orEmpty().contains("op-1"))
        assertTrue(entries["operations.json"].orEmpty().contains("eventCount"))
        assertTrue(entries["manifest.json"].orEmpty().contains("schemaVersion"))
    }
}
