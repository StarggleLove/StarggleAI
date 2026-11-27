// data/repository/adventure/DungeonRepository.kt
package com.ai.stargglechat.data.repository.adventure

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.data.local.dao.adventure.DungeonDao
import com.ai.stargglechat.data.local.entity.adventure.AdventureDungeonEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 完整副本仓库，封装 [DungeonDao] 的数据访问。
 *
 * - 读：getActiveByRoom() 每轮导演 A/B 注入；getUnfinishedByRoom() 生成前幂等检查；
 * - 写：create() 落库自带双生成防御（同事务内先废弃旧 PENDING）；状态推进由服务层 update() 完成；
 * - 恢复：restoreDungeon() 重回时整表重写（先删后插，withTransaction 保证原子），口径同 restoreSchemes。
 */
class DungeonRepository(
    private val dao: DungeonDao,
    private val db: RoomDatabase
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /** 房间下唯一的活跃副本（每轮导演注入/进度推进用）。 */
    suspend fun getActiveByRoom(roomId: String): AdventureDungeonEntity? =
        dao.getActiveByRoom(roomId)

    /** 最新一条待激活副本（生成完成后的激活入口）。 */
    suspend fun getLatestPendingByRoom(roomId: String): AdventureDungeonEntity? =
        dao.getLatestPendingByRoom(roomId)

    /** 未完结副本列表（生成前幂等检查：非空则不发起生成）。 */
    suspend fun getUnfinishedByRoom(roomId: String): List<AdventureDungeonEntity> =
        dao.getUnfinishedByRoom(roomId)

    /** 房间下全部副本（含已完结/放弃），供回合快照整表捕获。 */
    suspend fun getByRoom(roomId: String): List<AdventureDungeonEntity> =
        dao.getByRoom(roomId)

    /** 生成的 Snowflake ID（服务层构造实体用，保持 ID 生成入口统一）。 */
    fun nextId(): String = snowflakeIdGenerator.nextIdString()

    /**
     * 新副本落库：同事务内先把既有 PENDING 全部置 ABANDONED 再插入——
     * 冷启动与完成触发并发时可能各生成一条，落库顺序决定保留谁（先落库者被后落库者废弃，
     * 激活时取 created_at 最新兜底）。
     */
    suspend fun create(entity: AdventureDungeonEntity) {
        db.withTransaction {
            dao.abandonAllPendingByRoom(entity.roomId, System.currentTimeMillis())
            dao.insert(entity)
        }
    }

    /** 状态推进（激活/阶段指针/轮数累加/完结）统一走此入口。 */
    suspend fun update(entity: AdventureDungeonEntity) = dao.update(entity)

    /**
     * 重回快照恢复：未完结副本整表重写（先删后插，原子）。
     * 已完结副本（COMPLETED/ABANDONED）保留不动——历史不参与回滚。
     * 恢复点无副本时由服务层先调 deleteUnfinishedByRoom 清场。
     */
    suspend fun restoreDungeon(roomId: String, dungeons: List<AdventureDungeonEntity>) {
        db.withTransaction {
            dao.deleteUnfinishedByRoom(roomId)
            if (dungeons.isNotEmpty()) {
                dungeons.forEach { dao.insert(it) }
            }
        }
    }

    /** 恢复点无副本时的清场：仅删未完结，保留已完结历史。 */
    suspend fun deleteUnfinishedByRoom(roomId: String): Int =
        dao.deleteUnfinishedByRoom(roomId)

    /** 清空房间下所有副本（重置对话时归零，口径同 clearSchemes）。 */
    suspend fun clearDungeon(roomId: String): Int = dao.deleteByRoom(roomId)
}
