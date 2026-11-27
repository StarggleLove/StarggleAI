// data/local/dao/LorebookDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.LorebookEntity

@Dao
interface LorebookDao {

    @Query("SELECT * FROM lorebook WHERE lorebook_id = :lorebookId")
    suspend fun getById(lorebookId: String): LorebookEntity?

    @Query("SELECT * FROM lorebook WHERE role_id = :roleId")
    suspend fun getByRoleId(roleId: String): List<LorebookEntity>

    /** 房间模式 union 多角色世界书用（调用方保证列表非空） */
    @Query("SELECT * FROM lorebook WHERE role_id IN (:roleIds)")
    suspend fun getByRoleIds(roleIds: List<String>): List<LorebookEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(book: LorebookEntity)

    @Update
    suspend fun update(book: LorebookEntity)

    @Query("DELETE FROM lorebook WHERE lorebook_id = :lorebookId")
    suspend fun deleteById(lorebookId: String): Int

    @Query("DELETE FROM lorebook WHERE role_id = :roleId")
    suspend fun deleteByRoleId(roleId: String): Int
}
