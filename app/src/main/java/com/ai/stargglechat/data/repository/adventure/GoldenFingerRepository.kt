// data/repository/adventure/GoldenFingerRepository.kt
package com.ai.stargglechat.data.repository.adventure

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.data.local.dao.adventure.GoldenFingerDao
import com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 金手指仓库，封装 [GoldenFingerDao] 的数据访问。
 *
 * - 读：getByRoom() 每轮种子幂等检查 + 导演 A/B 注入；
 * - 写：upsertSeed() 种子落库（UNIQUE(room_id) 天然幂等，REPLACE 兜底）；
 *   updateComplete() SEED→ACTIVE 补全；applyUnlock() 回收解锁进度推进；
 * - 恢复：restoreGoldenFinger() 重回时整行重写（先删后插，withTransaction 保证原子）。
 */
class GoldenFingerRepository(
    private val dao: GoldenFingerDao,
    private val db: RoomDatabase
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /** 房间下唯一的金手指行（含 SEED 态；null=尚未发现金手指）。 */
    suspend fun getByRoom(roomId: String): AdventureGoldenFingerEntity? =
        dao.getByRoom(roomId)

    /** 生成用的 Snowflake ID（服务层构造实体用，保持 ID 生成入口统一）。 */
    fun nextId(): String = snowflakeIdGenerator.nextIdString()

    /**
     * 种子落库：仅当房间下无行时插入（独立闸：防 6.5c 场景重跑 / 6.5d 中途获得反复改写）。
     * 返回实际落库的行；已有行时返回 null（调用方跳过）。
     */
    suspend fun upsertSeed(entity: AdventureGoldenFingerEntity): AdventureGoldenFingerEntity? {
        if (dao.getByRoom(entity.roomId) != null) return null
        db.withTransaction { dao.insert(entity) }
        return entity
    }

    /** SEED→ACTIVE 补全落库（导演 B 的 golden_finger_complete 应用后调用）。 */
    suspend fun updateComplete(entity: AdventureGoldenFingerEntity) = dao.update(entity)

    /** 进度推进/状态变更统一走此入口（applyUnlock 后的 revealedLayers 落库等）。 */
    suspend fun update(entity: AdventureGoldenFingerEntity) = dao.update(entity)

    /**
     * 重回快照恢复：整行重写（先删后插，原子）。
     * 恢复点无金手指时由服务层传 null，此处清场（保证回滚到「尚未发现」状态）。
     */
    suspend fun restoreGoldenFinger(roomId: String, entity: AdventureGoldenFingerEntity?) {
        db.withTransaction {
            dao.deleteByRoom(roomId)
            entity?.let { dao.insert(it) }
        }
    }

    /** 清空房间金手指（重置对话时归零，口径同 clearDungeon）。 */
    suspend fun clearByRoom(roomId: String): Int = dao.deleteByRoom(roomId)
}
