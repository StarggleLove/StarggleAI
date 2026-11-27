// data/repository/adventure/ForeshadowingRepository.kt
package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.local.dao.adventure.ForeshadowingDao
import com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 伏笔管理仓库，封装 [ForeshadowingDao] 的数据访问。
 *
 * 负责伏笔的完整生命周期管理：
 * - 埋笔：每轮后台任务 saveForeshadowings() 写入新伏笔
 * - 查询：getActiveForeshadowings() 获取所有活跃伏笔用于 turnContext 注入
 * - 回收：updateStatus() 标记伏笔已回收/失效/升级
 * - 追问检测：incrementAttention() 用户追问时增加压力
 * - 链式关联：updateEscalation() 建立伏笔升级链
 * - 跨系统联动：getActiveByEntityName() 与 entity_event_memory 双向查询
 */
class ForeshadowingRepository(private val dao: ForeshadowingDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /**
     * 获取场景下所有活跃伏笔，按紧迫度降序排列。
     */
    suspend fun getActiveForeshadowings(roomId: String, sceneId: String): List<ForeshadowingEntity> =
        dao.getActiveByRoomAndScene(roomId, sceneId)

    /**
     * 保存伏笔列表（幂等覆盖写入前由调用方先 deleteByHistoryId）。
     */
    suspend fun saveForeshadowings(entities: List<ForeshadowingEntity>) {
        val finalized = entities.map { entity ->
            if (entity.foreshadowId.isBlank()) entity.copy(foreshadowId = snowflakeIdGenerator.nextIdString())
            else entity
        }
        dao.insertAll(finalized)
    }

    /**
     * 按 roomHistoryId 删除（覆盖写入前清理旧数据）。
     */
    suspend fun deleteByHistoryId(roomHistoryId: Int): Int =
        dao.deleteByHistoryId(roomHistoryId)

    /**
     * 按房间+场景清理所有伏笔。
     */
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)

    /**
     * 更新伏笔状态（回收/失效/升级）。
     */
    suspend fun updateStatus(
        foreshadowId: String,
        status: String,
        resolvedRound: Long? = null,
        resolveType: String? = null,
        resolveSummary: String? = null
    ): Int = dao.updateStatus(foreshadowId, status, resolvedRound, resolveType, resolveSummary)

    /**
     * 递增用户追问次数。
     */
    suspend fun incrementAttention(foreshadowId: String): Int =
        dao.incrementAttention(foreshadowId)

    /**
     * 伏笔升级关联。
     */
    suspend fun updateEscalation(foreshadowId: String, escalatedToId: String): Int =
        dao.updateEscalation(foreshadowId, escalatedToId)

    /**
     * 按实体名查询关联的活跃伏笔（用于 recall_memory 联动）。
     */
    suspend fun getActiveByEntityName(
        roomId: String, sceneId: String, entityName: String
    ): List<ForeshadowingEntity> = dao.getActiveByEntityName(roomId, sceneId, entityName)

    /**
     * 更新最近被引用的轮次。
     */
    suspend fun updateLastReferencedRound(id: String, round: Long): Int =
        dao.updateLastReferencedRound(id, round)
}
