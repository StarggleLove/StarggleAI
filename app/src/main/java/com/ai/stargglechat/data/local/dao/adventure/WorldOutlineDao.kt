// data/local/dao/adventure/WorldOutlineDao.kt
package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity

@Dao
interface WorldOutlineDao {

    /**
     * 查询房间下唯一的大纲行（单行制兜底：UNIQUE(room_id)）。
     * Phase 6.9 生成幂等检查与每轮导演 A 注入共用此入口；生成即 ACTIVE，无 PENDING 态。
     */
    @Query("SELECT * FROM adventure_world_outline WHERE room_id = :roomId LIMIT 1")
    suspend fun getByRoom(roomId: String): AdventureWorldOutlineEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AdventureWorldOutlineEntity)

    @Update
    suspend fun update(entity: AdventureWorldOutlineEntity)

    /** 按房间清理（重置对话时归零，重开故事重新生成）。 */
    @Query("DELETE FROM adventure_world_outline WHERE room_id = :roomId")
    suspend fun deleteByRoom(roomId: String): Int
}
