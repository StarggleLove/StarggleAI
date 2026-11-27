// data/repository/RoleTTSVoiceRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.RoleTTSVoiceDao
import com.ai.stargglechat.data.local.entity.RoleTTSVoiceEntity

class RoleTTSVoiceRepository(private val dao: RoleTTSVoiceDao) {

    suspend fun getByRoleId(roleId: String): RoleTTSVoiceEntity? = dao.getByRoleId(roleId)

    suspend fun create(voice: RoleTTSVoiceEntity): RoleTTSVoiceEntity {
        dao.insert(voice)
        return voice
    }

    suspend fun update(voice: RoleTTSVoiceEntity) = dao.update(voice)

    suspend fun deleteById(id: Int) = dao.deleteById(id)
}