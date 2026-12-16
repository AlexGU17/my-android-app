package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.UsageRecordEntity

@Dao
interface UsageRecordDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: UsageRecordEntity)

    @Query("SELECT * FROM usage_records WHERE request_id = :requestId")
    suspend fun getForRequest(requestId: String): List<UsageRecordEntity>

    /** §24: токены и задержки хранятся 180 дней. requests.created_at — прокси
     * времени операции, т.к. у usage_records своего timestamp нет (§23). */
    @Query("DELETE FROM usage_records WHERE request_id IN (SELECT id FROM requests WHERE created_at < :olderThanEpochMs)")
    suspend fun deleteOlderThan(olderThanEpochMs: Long): Int
}
