// data/local/dao/adventure/DungeonDao.kt
package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.AdventureDungeonEntity

@Dao
interface DungeonDao {

    /** 查询房间下唯一的活跃副本（单副本串行制：完成才生成下一个）。 */
    @Query("""
        SELECT * FROM adventure_dungeon
        WHERE room_id = :roomId AND status = 'ACTIVE'
        ORDER BY created_at DESC LIMIT 1
    """)
    suspend fun getActiveByRoom(roomId: String): AdventureDungeonEntity?

    /** 查询房间下最新一条 PENDING 副本（生成完成后待激活/待注入）。 */
    @Query("""
        SELECT * FROM adventure_dungeon
        WHERE room_id = :roomId AND status = 'PENDING'
        ORDER BY created_at DESC LIMIT 1
    """)
    suspend fun getLatestPendingByRoom(roomId: String): AdventureDungeonEntity?

    /**
     * 查询房间下未完结副本（PENDING/ACTIVE）：副本生成的幂等检查——
     * 发起生成前查此列表，非空则跳过（防冷启动与完成触发双生成竞态）。
     */
    @Query("""
        SELECT * FROM adventure_dungeon
        WHERE room_id = :roomId AND status IN ('PENDING', 'ACTIVE')
        ORDER BY created_at DESC
    """)
    suspend fun getUnfinishedByRoom(roomId: String): List<AdventureDungeonEntity>

    /** 查询房间下全部副本（含已完结/放弃），供回合快照整表捕获与恢复。 */
    @Query("SELECT * FROM adventure_dungeon WHERE room_id = :roomId ORDER BY created_at ASC")
    suspend fun getByRoom(roomId: String): List<AdventureDungeonEntity>

    /** 新副本落库前把房间下所有 PENDING 置 ABANDONED（双生成防御：保留最新一条）。 */
    @Query("""
        UPDATE adventure_dungeon
        SET status = 'ABANDONED', updated_at = :now
        WHERE room_id = :roomId AND status = 'PENDING'
    """)
    suspend fun abandonAllPendingByRoom(roomId: String, now: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AdventureDungeonEntity)

    @Update
    suspend fun update(entity: AdventureDungeonEntity)

    /** 按房间清理所有副本（重置对话时归零）。 */
    @Query("DELETE FROM adventure_dungeon WHERE room_id = :roomId")
    suspend fun deleteByRoom(roomId: String): Int

    /**
     * 重回快照恢复前置清理：仅删未完结（PENDING/ACTIVE），保留已完结历史。
     * 与 [deleteByRoom] 的「归零」不同，这是「回滚到快照时刻」的前半步（后半步由 Repository 原子重插）。
     */
    @Query("DELETE FROM adventure_dungeon WHERE room_id = :roomId AND status IN ('PENDING', 'ACTIVE')")
    suspend fun deleteUnfinishedByRoom(roomId: String): Int
}
