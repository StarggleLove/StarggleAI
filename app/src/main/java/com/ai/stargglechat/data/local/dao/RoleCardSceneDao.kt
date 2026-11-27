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
}