package com.horchestra.logging.mechanisms

import com.horchestra.domain.LogLevel
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import javax.inject.Inject

class DatabaseEventLogger @Inject constructor(private val logging: CentralLoggingManager) {
    suspend fun opened(context: OperationContext, databaseName: String, schemaVersion: Int) {
        require(databaseName.isNotBlank())
        require(schemaVersion > 0)
        logging.recordMechanismEvent(
            context,
            "RoomDatabase",
            "DB_OPENED",
            "Room database opened",
            LogEventCategory.STORAGE,
            LogEventStatus.SUCCESS,
            LogLevel.INFO,
            mapOf("database" to databaseName, "schema_version" to schemaVersion.toString())
        )
    }

    suspend fun operation(context: OperationContext, table: String, action: String, succeeded: Boolean, durationMs: Long? = null, error: Throwable? = null) {
        require(table.isNotBlank() && action.isNotBlank())
        logging.recordMechanismEvent(
            context, "RoomDatabase", "DB_${action.uppercase()}",
            if (succeeded) "Database operation completed" else "Database operation failed",
            LogEventCategory.STORAGE,
            if (succeeded) LogEventStatus.SUCCESS else LogEventStatus.FAILED,
            if (succeeded) LogLevel.INFO else LogLevel.ERROR,
            mapOf("table" to table, "action" to action), durationMs,
            errorCode = if (succeeded) null else "STORAGE_ERROR", exception = error,
            critical = !succeeded
        )
    }

    suspend fun migration(context: OperationContext, from: Int, to: Int, succeeded: Boolean, error: Throwable? = null) {
        require(from > 0 && to > from)
        logging.recordMechanismEvent(context, "RoomDatabase", "DB_MIGRATION", if (succeeded) "Database migration completed" else "Database migration failed", LogEventCategory.STORAGE, if (succeeded) LogEventStatus.SUCCESS else LogEventStatus.FAILED, if (succeeded) LogLevel.INFO else LogLevel.ERROR, mapOf("from_version" to from.toString(), "to_version" to to.toString()), errorCode = if (succeeded) null else "STORAGE_ERROR", exception = error, critical = !succeeded)
    }
}
