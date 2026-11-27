// data/local/dao/EmotionVectorInfoDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.EmotionVectorInfoEntity

@Dao
interface EmotionVectorInfoDao {

    @Query("SELECT * FROM emotion_vector_info WHERE emotion_id = :emotionId")
    suspend fun getById(emotionId: String): EmotionVectorInfoEntity?

    @Query("SELECT * FROM emotion_vector_info")
    suspend fun getAll(): List<EmotionVectorInfoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: EmotionVectorInfoEntity)

    @Update
    suspend fun update(entity: EmotionVectorInfoEntity)

    @Query("DELETE FROM emotion_vector_info WHERE emotion_id = :emotionId")
    suspend fun deleteById(emotionId: String): Int

    /** 清空全部情绪模板向量（换 embedding 模型后由 EmbeddingBackfill 调用；该链路当前停用）*/
    @Query("DELETE FROM emotion_vector_info")
    suspend fun deleteAll(): Int
}