package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.QualityReportEntity

@Dao
interface QualityReportDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(report: QualityReportEntity)

    @Query("SELECT * FROM quality_reports WHERE request_id = :requestId")
    suspend fun getForRequest(requestId: String): QualityReportEntity?

    /** §24: отчёты хранятся 90 дней; удаление НЕ удаляет историю диалога
     * (conversation_messages хранит итоговый ответ отдельно, см. ConversationMessageEntity). */
    @Query("DELETE FROM quality_reports WHERE created_at < :olderThanEpochMs")
    suspend fun deleteOlderThan(olderThanEpochMs: Long): Int
}
