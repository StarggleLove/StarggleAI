// data/repository/adventure/ActorSchemeRepository.kt
package com.ai.stargglechat.data.repository.adventure

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.data.local.dao.adventure.ActorSchemeDao
import com.ai.stargglechat.data.local.entity.adventure.ActorSchemeEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 角色/势力独立谋划仓库，封装 [ActorSchemeDao] 的数据访问。
 *
 * - 读：getActiveSchemes() 读取房间下活跃谋划，供导演 A/B 每轮注入；
 * - 写：upsertSchemes() 每轮合并写（每 actor 幂等 upsert，复用既有 schemeId 与 created_at）；
 * - 恢复：restoreSchemes() 重回时整表重写（先删后插，withTransaction 保证原子）。
 */
class ActorSchemeRepository(
    private val dao: ActorSchemeDao,
    private val db: RoomDatabase
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /** 读取房间下所有活跃谋划（供导演注入/跨轮追踪）。 */
    suspend fun getActiveSchemes(roomId: String): List<ActorSchemeEntity> =
        dao.getActiveByRoom(roomId)

    /**
     * 读取房间下全部谋划（含已收束/放弃），供回合快照整表捕获——
     * 重回恢复须还原 RESOLVED/DROPPED 状态，仅快照 ACTIVE 会让已收束的谋划丢失历史。
     */
    suspend fun getSchemes(roomId: String): List<ActorSchemeEntity> =
        dao.getByRoom(roomId)

    /**
     * 清空房间下所有谋划（重置对话时使用）：世界独立运转推进态回到空白，首轮重新初始化。
     * 与 [restoreSchemes] 的整表重写不同，reset 是「归零」而非「回滚」。
     */
    suspend fun clearSchemes(roomId: String): Int = dao.deleteByRoom(roomId)

    /**
     * 批量 upsert 一轮的谋划状态：复用房间内同名 actor 的既有 schemeId/created_at，
     * 其余以新 Snowflake ID 落库。唯一索引（actor_name, room_id）保证 REPLACE 幂等。
     */
    suspend fun upsertSchemes(roomId: String, updatedRoundId: Long, schemes: List<ActorSchemeEntity>) {
        if (schemes.isEmpty()) return
        val existingByActor = try {
            dao.getByRoom(roomId).associateBy { it.actorName }
        } catch (_: Exception) { emptyMap() }
        val now = System.currentTimeMillis()
        val finalized = schemes.map { scheme ->
            val existing = existingByActor[scheme.actorName]
            if (existing != null && existing.schemeId.isNotBlank()) {
                scheme.copy(
                    schemeId = existing.schemeId,
                    createdAt = existing.createdAt,
                    updatedRoundId = updatedRoundId,
                    updatedAt = now
                )
            } else {
                scheme.copy(
                    schemeId = snowflakeIdGenerator.nextIdString(),
                    updatedRoundId = updatedRoundId,
                    updatedAt = now
                )
            }
        }
        dao.insertAll(finalized)
    }

    /**
     * 重回快照恢复：整表重写该房间的谋划（先删后插，逐字段还原快照时的状态）。
     *
     * 与 [upsertSchemes] 的区别：upsert 是「推进」（保留 schemeId/created_at、盖 updatedRoundId），
     * restore 是「回滚」——按快照原样写回，保留 schemeId/created_at/updated_at，避免二次推进。
     * 仅用于回合快照恢复；正常每轮推进仍走 [upsertSchemes]。
     */
    suspend fun restoreSchemes(roomId: String, schemes: List<ActorSchemeEntity>) {
        // withTransaction：先删后插必须原子，否则中途失败会留下整表为空的中间态（导演 D 读到「无谋划」）
        db.withTransaction {
            dao.deleteByRoom(roomId)
            if (schemes.isNotEmpty()) {
                dao.insertAll(schemes)
            }
        }
    }
}
