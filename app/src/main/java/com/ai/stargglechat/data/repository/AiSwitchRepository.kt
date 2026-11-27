// data/repository/AiSwitchRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.AiSwitchDao
import com.ai.stargglechat.data.local.entity.AiSwitchEntity

class AiSwitchRepository(private val dao: AiSwitchDao) {

    suspend fun getById(switchId: String): AiSwitchEntity? = dao.getById(switchId)

    suspend fun getValueById(switchId: String, default: String? = null): String? {
        return dao.getValueById(switchId) ?: default
    }

    suspend fun getByIds(switchIds: List<String>): List<AiSwitchEntity> {
        if (switchIds.isEmpty()) return emptyList()
        return dao.getByIds(switchIds)
    }

    suspend fun getAll(limit: Int = 100, offset: Int = 0): List<AiSwitchEntity> =
        dao.getAll(limit, offset)

    suspend fun getByValue(value: String): List<AiSwitchEntity> = dao.getByValue(value)

    /**
     * 创建或更新开关（自动判断是否存在）
     */
    suspend fun insertOrUpdate(switchId: String, switchValue: String, switchNote: String) {
        val now = System.currentTimeMillis()
        val existing = dao.getById(switchId)
        val entity = if (existing != null) {
            existing.copy(switchValue = switchValue, switchNote = switchNote, updatedAt = now)
        } else {
            AiSwitchEntity(
                switchId = switchId,
                switchValue = switchValue,
                switchNote = switchNote,
                createdAt = now,
                updatedAt = now
            )
        }
        dao.insert(entity)  // 原为 dao.insert(switch)
    }

    suspend fun deleteById(switchId: String): Boolean = dao.deleteById(switchId) > 0

    suspend fun isEnabled(switchId: String): Boolean = dao.isEnabled(switchId)

    /**
     * 获取开关映射表（key = switch_id, value = switch_value）
     * 若传入 switchIds 则只查这些 ID，否则查全部
     */
    suspend fun getSwitchMap(switchIds: List<String>? = null): Map<String, String> {
        val switches = if (!switchIds.isNullOrEmpty()) {
            dao.getByIds(switchIds)
        } else {
            dao.getAll(limit = Int.MAX_VALUE)
        }
        return switches.associate { it.switchId to it.switchValue }
    }

    suspend fun getValueWithDefault(switchId: String, default: String): String {
        return dao.getValueById(switchId) ?: default
    }
}