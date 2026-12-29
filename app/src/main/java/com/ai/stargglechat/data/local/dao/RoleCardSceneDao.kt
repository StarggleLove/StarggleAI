// data/local/dao/RoleCardSceneDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity

@Dao
interface RoleCardSceneDao {

    @Query("SELECT * FROM role_card_scene WHERE scene_id = :sceneId")
    suspend fun getById(sceneId: String): RoleCardSceneEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(scene: RoleCardSceneEntity)

    @Update
    suspend fun update(scene: RoleCardSceneEntity)

    @Query("DELETE FROM role_card_scene WHERE scene_id = :sceneId")
    suspend fun deleteById(sceneId: String): Int

    @Query("SELECT scene_id FROM role_card_scene WHERE user_id = :userId AND role_id = :roleId ORDER BY scene_id ASC LIMIT 1")
    suspend fun getMinSceneId(userId: String, roleId: String): String?

    /** 最近创建的会话：主页角色卡进入时优先续上它，而不是最早的那条 */
    @Query("SELECT scene_id FROM role_card_scene WHERE user_id = :userId AND role_id = :roleId ORDER BY scene_id DESC LIMIT 1")
    suspend fun getLatestSceneId(userId: String, roleId: String): String?

    /** 定向覆盖滚动角色认知（总结任务写回，避免整实体 copy 覆盖并发写：编辑中的字段、回复长度等） */
    @Query("""
        UPDATE role_card_scene
        SET user_perception = :userPerception, updated_at = :updatedAt
        WHERE scene_id = :sceneId
    """)
    suspend fun updateUserPerception(sceneId: String, userPerception: String, updatedAt: Long): Int

    /** 定向清空滚动角色认知（回滚到「首次总结前」状态时恢复为 NULL，而非空串遮蔽角色卡回退） */
    @Query("""
        UPDATE role_card_scene
        SET user_perception = NULL, updated_at = :updatedAt
        WHERE scene_id = :sceneId
    """)
    suspend fun clearUserPerception(sceneId: String, updatedAt: Long): Int
}