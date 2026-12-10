package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ErrorLogEntity

@Dao
interface ErrorLogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: ErrorLogEntity)

    /** Используется ErrorLogManager.query/export (§39.6) — хронологический порядок. */
    @Query(
        """
        SELECT * FROM error_logs
        WHERE timestamp BETWEEN :from AND :to AND level IN (:levels)
        ORDER BY timestamp ASC
        """
    )
    suspend fun getInRange(from: Long, to: Long, levels: List<String>): List<ErrorLogEntity>

    @Query("SELECT COUNT(*) FROM error_logs")
    suspend fun countTotal(): Int

    /**
     * Грубая оценка суммарного объёма (§39.5: "не более 10 МБ суммарного объёма").
     * LENGTH() в SQLite считает количество байт для TEXT-колонок в кодировке БД
     * (обычно UTF-8 на Android) — это не точный сериализованный размер записи
     * (без учёта JSON-обрамления/эскейпинга), но достаточная оценка для лимита
     * ротации; точный учёт не специфицирован ТЗ.
     */
    @Query(
        """
        SELECT COALESCE(SUM(
            LENGTH(id) + LENGTH(level) + LENGTH(error_code) + LENGTH(component) +
            LENGTH(COALESCE(provider_id,'')) + LENGTH(COALESCE(model_id,'')) +
            LENGTH(COALESCE(request_id,'')) + LENGTH(message) +
            LENGTH(COALESCE(exception_class,'')) + LENGTH(COALESCE(exception_message,'')) +
            LENGTH(COALESCE(stack_summary,'')) + LENGTH(app_version) + 32
        ), 0) FROM error_logs
        """
    )
    suspend fun estimatedTotalBytes(): Long

    /** §39.5: приоритет удаления — сначала самые старые DEBUG/INFO, затем WARNING;
     * ERROR/CRITICAL хранятся дольше всех. Вызывающий код (RetentionManager, ещё
     * не перенесён) передаёт нужный набор уровней и сколько записей нужно убрать. */
    @Query("SELECT id FROM error_logs WHERE level IN (:levels) ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getOldestIdsByLevels(levels: List<String>, limit: Int): List<String>

    @Query("DELETE FROM error_logs WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    /** Базовая ротация по сроку (§39.5: 30 дней по умолчанию) — ERROR/CRITICAL
     * тоже попадают под срок, приоритет уровней действует только при превышении
     * лимита количества/объёма ДО истечения срока (это отдельный путь ротации,
     * см. RetentionManager). */
    @Query("DELETE FROM error_logs WHERE timestamp < :olderThanEpochMs")
    suspend fun deleteOlderThan(olderThanEpochMs: Long): Int
}
