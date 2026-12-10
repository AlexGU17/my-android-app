package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.RoutingDecisionEntity

@Dao
interface RoutingDecisionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(decision: RoutingDecisionEntity)

    @Query("SELECT * FROM routing_decisions WHERE request_id = :requestId")
    suspend fun getForRequest(requestId: String): RoutingDecisionEntity?
}
