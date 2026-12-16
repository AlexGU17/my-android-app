package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.ClaimConflictEntity

/**
 * claim_conflicts (§23) не хранит request_id напрямую — только claim_a_id/
 * claim_b_id. Для чтения "все конфликты операции" JOIN'имся с model_claims по
 * claim_a_id (claim_b_id гарантированно принадлежит той же операции, т.к.
 * ConflictDetector сравнивает только claim'ы одного запроса, см. DefaultAnalysisPipeline).
 */
@Dao
interface ClaimConflictDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(conflicts: List<ClaimConflictEntity>)

    @Query(
        """
        SELECT claim_conflicts.* FROM claim_conflicts
        INNER JOIN model_claims ON model_claims.id = claim_conflicts.claim_a_id
        WHERE model_claims.request_id = :requestId
        """
    )
    suspend fun getForRequest(requestId: String): List<ClaimConflictEntity>
}
