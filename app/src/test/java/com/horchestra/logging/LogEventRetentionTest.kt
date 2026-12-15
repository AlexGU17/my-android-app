package com.horchestra.logging

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.data.AppDatabase
import com.horchestra.domain.LogLevel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogEventRetentionTest {
    private lateinit var database: AppDatabase
    private lateinit var dao: com.horchestra.data.dao.LogEventDao
    private lateinit var manager: RoomCentralLoggingManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.logEventDao()
        manager = RoomCentralLoggingManager(dao, DefaultExceptionSanitizer())
    }

    @After
    fun tearDown() { database.close() }

    @Test
    fun retentionDeletesExpiredEventsAndOnlyOrphanedOldOperations() = runTest {
        val cutoff = 2_000L
        val expiredOperation = OperationId.create()
        val activeOperation = OperationId.create()
        val criticalOperation = OperationId.create()
        val auditOperation = OperationId.create()
        manager.emit(event(expiredOperation, 1_000L))
        manager.emit(event(activeOperation, 3_000L))
        manager.emit(event(criticalOperation, 1_000L, level = LogLevel.CRITICAL))
        manager.emit(event(auditOperation, 1_000L, category = LogEventCategory.AUTHORIZATION))
        val criticalEventId = dao.eventsForOperation(criticalOperation.value).single().eventId
        val auditEventId = dao.eventsForOperation(auditOperation.value).single().eventId

        assertEquals(4L, dao.eventCount())
        val sizePrunable = dao.oldestEventIdsByLevels(listOf("INFO", "CRITICAL"), 100)
        org.junit.Assert.assertFalse(criticalEventId in sizePrunable)
        org.junit.Assert.assertFalse(auditEventId in sizePrunable)
        dao.deleteEventsBefore(cutoff)
        dao.deleteOrphanOperationsBefore(cutoff)
        dao.recalculateOperationEventCounts()

        assertEquals(3L, dao.eventCount())
        assertNull(dao.operation(expiredOperation.value))
        assertNotNull(dao.operation(activeOperation.value))
        assertNotNull(dao.operation(criticalOperation.value))
        assertNotNull(dao.operation(auditOperation.value))
        assertEquals(1L, dao.operation(activeOperation.value)?.eventCount)
        assertEquals(1L, dao.operation(criticalOperation.value)?.eventCount)
        assertEquals(1L, dao.operation(auditOperation.value)?.eventCount)
    }

    private fun event(
        operationId: OperationId,
        timestamp: Long,
        level: LogLevel = LogLevel.INFO,
        category: LogEventCategory = LogEventCategory.LIFECYCLE
    ) = LogEvent(
        operationId = operationId,
        timestamp = timestamp,
        level = level,
        category = category,
        component = "RetentionTest",
        eventName = "retention.test",
        message = "safe event",
        status = LogEventStatus.INFO
    )
}
