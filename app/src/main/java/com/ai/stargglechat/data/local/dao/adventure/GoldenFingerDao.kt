// data/local/dao/adventure/GoldenFingerDao.kt
package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity

@Dao
interface GoldenFingerDao {

    /**
     * 查询房间下唯一的金手指行（常态唯一兜底：UNIQUE(room_id)）。
     * 种子提取幂等检查与每轮导演注入共用此入口；含 SEED 态（防场景重跑反复改写）。
     */
    @Query("SELECT * FROM adventure_golden_finger WHERE room_id = :roomId LIMIT 1")
    suspend fun getByRoom(roomId: String): AdventureGoldenFingerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AdventureGoldenFingerEntity)

    @Update
    suspend fun update(entity: AdventureGoldenFingerEntity)

    /** 按房间清理（重置对话时归零，重开故事重新种子）。 */
    @Query("DELETE FROM adventure_golden_finger WHERE room_id = :roomId")
    suspend fun deleteByRoom(roomId: String): Int
}
