// data/local/dao/adventure/ActorSchemeDao.kt
package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.adventure.ActorSchemeEntity

@Dao
interface ActorSchemeDao {

    /**
     * 查询房间下所有活跃谋划，按最近更新升序（老谋划在前，供导演跨轮追踪推进节奏）。
     */
    @Query("""
        SELECT * FROM adventure_actor_scheme
        WHERE room_id = :roomId AND status = 'ACTIVE'
        ORDER BY updated_at ASC
    """)
    suspend fun getActiveByRoom(roomId: String): List<ActorSchemeEntity>

    /**
     * 查询房间下全部谋划（含已收束/放弃），用于幂等 upsert 时复用 schemeId 与 created_at。
     */
    @Query("SELECT * FROM adventure_actor_scheme WHERE room_id = :roomId ORDER BY updated_at ASC")
    suspend fun getByRoom(roomId: String): List<ActorSchemeEntity>

    /**
     * 按房间清理所有谋划（整表重写前清理；正常流程用 insertAll 幂等 upsert，不需清理）。
     */
    @Query("DELETE FROM adventure_actor_scheme WHERE room_id = :roomId")
    suspend fun deleteByRoom(roomId: String): Int

    /**
     * 批量 upsert：唯一索引（actor_name, room_id）→ REPLACE 幂等覆盖同名 actor 的行。
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<ActorSchemeEntity>)
}
