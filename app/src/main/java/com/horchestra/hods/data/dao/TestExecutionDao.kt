package com.horchestra.hods.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.hods.data.TestExecutionEntity

@Dao
interface TestExecutionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(execution: TestExecutionEntity)

    @Query("SELECT * FROM test_executions WHERE build_id = :buildId")
    suspend fun getForBuild(buildId: String): List<TestExecutionEntity>
}
