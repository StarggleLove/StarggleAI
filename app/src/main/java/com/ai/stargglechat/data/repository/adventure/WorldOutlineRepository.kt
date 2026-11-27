// data/repository/adventure/WorldOutlineRepository.kt
package com.ai.stargglechat.data.repository.adventure

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.data.local.dao.adventure.WorldOutlineDao
import com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 全书大纲仓库，封装 [WorldOutlineDao] 的数据访问。
 *
 * - 读：getByRoom() Phase 6.9 幂等检查 + 导演 A 注入 + Phase 7 副本上下文投影；
 * - 写：create() 大纲落库（UNIQUE(room_id) 天然幂等，REPLACE 兜底）；
 *   update() 地区指针推进（region_action=advance）；
 * - 恢复：restoreOutline() 重回时整行重写（先删后插，withTransaction 保证原子）。
 */
class WorldOutlineRepository(
    private val dao: WorldOutlineDao,
    private val db: RoomDatabase
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /** 房间下唯一的大纲行（null=尚未生成）。 */
    suspend fun getByRoom(roomId: String): AdventureWorldOutlineEntity? =
        dao.getByRoom(roomId)

    /** 生成用的 Snowflake ID（服务层构造实体用，保持 ID 生成入口统一）。 */
    fun nextId(): String = snowflakeIdGenerator.nextIdString()

    /** 大纲落库（生成即 ACTIVE；单行制 REPLACE 兜底重置竞态残留行）。 */
    suspend fun create(entity: AdventureWorldOutlineEntity) {
        db.withTransaction { dao.insert(entity) }
    }

    /** 地区指针推进/状态变更统一走此入口。 */
    suspend fun update(entity: AdventureWorldOutlineEntity) = dao.update(entity)

    /**
     * 重回快照恢复：整行重写（先删后插，原子）。
     * 快照无大纲/解析失败时由服务层跳过调用，此处不做清场（与 golden_finger 口径一致：进度允许超前）。
     */
    suspend fun restoreOutline(roomId: String, entity: AdventureWorldOutlineEntity?) {
        db.withTransaction {
            dao.deleteByRoom(roomId)
            entity?.let { dao.insert(it) }
        }
    }

    /** 清空房间大纲（重置对话时归零，口径同 clearDungeon/clearGoldenFinger）。 */
    suspend fun clearByRoom(roomId: String): Int = dao.deleteByRoom(roomId)
}
