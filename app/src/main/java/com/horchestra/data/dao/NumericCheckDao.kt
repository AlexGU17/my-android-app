package com.horchestra.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.horchestra.data.NumericCheckEntity

/** См. KDoc ClaimConflictDao — та же схема связи через model_claims. */
@Dao
interface NumericCheckDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(checks: List<NumericCheckEntity>)

    @Query(
        """
        SELECT numeric_checks.* FROM numeric_checks
        INNER JOIN model_claims ON model_claims.id = numeric_checks.claim_a_id
        WHERE model_claims.request_id = :requestId
        """
    )
    suspend fun getForRequest(requestId: String): List<NumericCheckEntity>
}
