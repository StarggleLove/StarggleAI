// data/repository/EmotionVectorInfoRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.EmotionVectorInfoDao
import com.ai.stargglechat.data.local.entity.EmotionVectorInfoEntity

class EmotionVectorInfoRepository(
    private val dao: EmotionVectorInfoDao
) {
    suspend fun getAll() = dao.getAll()
    suspend fun getById(id: String) = dao.getById(id)
    suspend fun insert(entity: EmotionVectorInfoEntity) = dao.insert(entity)
    suspend fun update(entity: EmotionVectorInfoEntity) = dao.update(entity)
    suspend fun deleteById(id: String) = dao.deleteById(id)
}