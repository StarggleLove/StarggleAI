// data/local/dao/AiSwitchDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.AiSwitchEntity

@Dao
interface AiSwitchDao {

    @Query("SELECT * FROM ai_switch WHERE switch_id = :switchId")
    suspend fun getById(switchId: String): AiSwitchEntity?

    @Query("SELECT switch_value FROM ai_switch WHERE switch_id = :switchId")
    suspend fun getValueById(switchId: String): String?

    @Query("SELECT * FROM ai_switch WHERE switch_id IN (:switchIds)")
    suspend fun getByIds(switchIds: List<String>): List<AiSwitchEntity>

    @Query("SELECT * FROM ai_switch ORDER BY switch_id LIMIT :limit OFFSET :offset")
    suspend fun getAll(limit: Int = 100, offset: Int = 0): List<AiSwitchEntity>

    @Query("SELECT * FROM ai_switch WHERE switch_value = :value")
    suspend fun getByValue(value: String): List<AiSwitchEntity>

    // 修正：参数名从 switch 改为 entity，避免 Java 关键字冲突
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AiSwitchEntity)

    // 修正：参数名从 switch 改为 entity
    @Update
    suspend fun update(entity: AiSwitchEntity)

    @Query("DELETE FROM ai_switch WHERE switch_id = :switchId")
    suspend fun deleteById(switchId: String): Int

    @Query("SELECT COUNT(*) > 0 FROM ai_switch WHERE switch_id = :switchId AND switch_value = '1'")
    suspend fun isEnabled(switchId: String): Boolean
}