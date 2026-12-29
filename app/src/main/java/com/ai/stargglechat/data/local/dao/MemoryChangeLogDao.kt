// data/local/dao/MemoryChangeLogDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity

@Dao
interface MemoryChangeLogDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: MemoryChangeLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(logs: List<MemoryChangeLogEntity>)

    /**
     * 取截止时间前最近一条可回滚的 perception 状态（ADD/MOD）。
     * 排除 DEL：回滚本身追加 DEL 行，若包含会选中刚写回的值。
     * 时间戳并列时按 log_id（雪花 ID 单调递增）兜底。
     */
    @Query("""
        SELECT * FROM memory_change_log
        WHERE table_name = 'user_perception'
            AND role_id = :roleId AND user_id = :userId AND scene_id = :sceneId
            AND op IN ('ADD', 'MOD')
            AND created_at <= :cutoff
        ORDER BY created_at DESC, log_id DESC
        LIMIT 1
    """)
    suspend fun getLatestPerceptionStateBefore(
        roleId: String,
        userId: String,
        sceneId: String,
        cutoff: Long
    ): MemoryChangeLogEntity?

    /**
     * 通用版本：按 table_name 取截止时间前最近一条可回滚状态（ADD/MOD，排除 DEL）。
     * 供 role_live_state 等强状态表回滚使用。
     */
    @Query("""
        SELECT * FROM memory_change_log
        WHERE table_name = :tableName
            AND role_id = :roleId AND user_id = :userId AND scene_id = :sceneId
            AND op IN ('ADD', 'MOD')
            AND created_at <= :cutoff
        ORDER BY created_at DESC, log_id DESC
        LIMIT 1
    """)
    suspend fun getLatestStateBefore(
        tableName: String,
        roleId: String,
        userId: String,
        sceneId: String,
        cutoff: Long
    ): MemoryChangeLogEntity?

    /** 按溯源对话记录取日志（审计用） */
    @Query("""
        SELECT * FROM memory_change_log
        WHERE source_history_id = :historyId
        ORDER BY created_at ASC, log_id ASC
    """)
    suspend fun getBySourceHistoryId(historyId: String): List<MemoryChangeLogEntity>
}
