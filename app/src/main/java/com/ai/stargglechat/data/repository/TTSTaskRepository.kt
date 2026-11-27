// data/repository/TTSTaskRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.TTSTaskDao
import com.ai.stargglechat.data.local.entity.TTSTaskEntity

class TTSTaskRepository(private val dao: TTSTaskDao) {

    suspend fun getById(taskId: String): TTSTaskEntity? = dao.getById(taskId)

    suspend fun getCachedTask(hash: String, userId: String): TTSTaskEntity? =
        dao.getCachedTask(hash, userId)

    suspend fun getAudioData(taskId: String): ByteArray? =
        dao.getAudioData(taskId)

    suspend fun create(task: TTSTaskEntity): TTSTaskEntity {
        dao.insert(task)
        return task
    }

    suspend fun update(task: TTSTaskEntity) = dao.update(task)
}