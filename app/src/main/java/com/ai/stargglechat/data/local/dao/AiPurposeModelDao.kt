// data/local/dao/AiPurposeModelDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.AiPurposeModelEntity

@Dao
interface AiPurposeModelDao {

    @Query("SELECT * FROM ai_purpose_model WHERE user_id = :userId AND purpose = :purpose LIMIT 1")
    suspend fun getByPurpose(userId: String, purpose: String): AiPurposeModelEntity?

    @Query("SELECT * FROM ai_purpose_model WHERE user_id = :userId ORDER BY purpose")
    suspend fun getAllByUser(userId: String): List<AiPurposeModelEntity>

    /** 复合主键 + REPLACE：同一用户同一 purpose 重复绑定只保留最新一条。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(binding: AiPurposeModelEntity)

    @Query("DELETE FROM ai_purpose_model WHERE user_id = :userId AND purpose = :purpose")
    suspend fun deleteByPurpose(userId: String, purpose: String)

    @Query("DELETE FROM ai_purpose_model WHERE user_id = :userId")
    suspend fun deleteAllByUser(userId: String)
}
