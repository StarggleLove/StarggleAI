// data/repository/RoleCardSceneRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.RoleCardSceneDao
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import com.ai.stargglechat.data.util.DataTool

class RoleCardSceneRepository(private val dao: RoleCardSceneDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getSceneById(sceneId: String): RoleCardSceneEntity? =
        dao.getById(sceneId)

    suspend fun getMinSceneId(userId: String, roleId: String): String? =
        dao.getMinSceneId(userId, roleId)

    suspend fun getLatestSceneId(userId: String, roleId: String): String? =
        dao.getLatestSceneId(userId, roleId)

    /**
     * 根据角色信息创建场景副本
     */
    suspend fun createSceneFromRole(
        userId: String,
        roleId: String,
        dialogueScene: String? = null,
        openingLine: String? = null,
        alternateGreetings: String? = null,
        userPerception: String? = null,
        sceneType: String = "private",
        sceneSummary: String? = null,
        specialContentSupplement: String? = null,
        roleBackImg: String? = null
    ): RoleCardSceneEntity {
        val sceneId = snowflakeIdGenerator.nextIdString()
        val entity = RoleCardSceneEntity(
            sceneId = sceneId,
            userId = userId,
            roleId = roleId,
            dialogueScene = dialogueScene,
            openingLine = openingLine,
            alternateGreetings = alternateGreetings,
            userPerception = userPerception,
            sceneType = sceneType,
            sceneSummary = sceneSummary,
            specialContentSupplement = specialContentSupplement,
            roleBackImg = roleBackImg,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        dao.insert(entity)
        return entity
    }

    /**
     * 保存或更新场景（先查询，若不存在则创建）
     */
    suspend fun saveScene(
        sceneId: String,
        userId: String,
        roleId: String,
        dialogueScene: String? = null,
        openingLine: String? = null,
        alternateGreetings: String? = null,
        specialContentSupplement: String? = null,
        userPerception: String? = null,
        sceneSummary: String? = null
    ): Boolean {
        val existing = dao.getById(sceneId)
        if (existing != null) {
            if (existing.userId != userId || existing.roleId != roleId) return false
            val updated = existing.copy(
                dialogueScene = dialogueScene ?: existing.dialogueScene,
                openingLine = openingLine ?: existing.openingLine,
                alternateGreetings = alternateGreetings ?: existing.alternateGreetings,   // null=保留原值
                specialContentSupplement = specialContentSupplement ?: existing.specialContentSupplement,
                userPerception = userPerception ?: existing.userPerception,   // 新增：支持更新
                sceneSummary = sceneSummary ?: existing.sceneSummary,         // 新增：支持更新
                updatedAt = System.currentTimeMillis()
            )
            dao.update(updated)
        } else {
            val entity = RoleCardSceneEntity(
                sceneId = sceneId,
                userId = userId,
                roleId = roleId,
                dialogueScene = dialogueScene,
                openingLine = openingLine,
                alternateGreetings = alternateGreetings,
                specialContentSupplement = specialContentSupplement,
                userPerception = userPerception,           // 创建时也会写入
                sceneSummary = sceneSummary,               // 创建时也会写入
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
            dao.insert(entity)
        }
        return true
    }

    /**
     * 删除场景（验证权限）
     */
    suspend fun deleteScene(sceneId: String, userId: String, roleId: String): Boolean {
        val scene = dao.getById(sceneId) ?: return false
        if (scene.userId != userId || scene.roleId != roleId) return false
        return dao.deleteById(sceneId) > 0
    }

    // ============ 新增：更新场景的 userPerception 字段 ============
    /** 定向 UPDATE 只改 user_perception 一列，签名不变、调用方零改动 */
    suspend fun updateUserPerception(sceneId: String, userPerception: String) {
        dao.updateUserPerception(sceneId, userPerception, System.currentTimeMillis())
    }

    /** 定向清空场景的 user_perception（撤回回滚到首次总结前状态） */
    suspend fun clearUserPerception(sceneId: String) {
        dao.clearUserPerception(sceneId, System.currentTimeMillis())
    }

    // ============ 新增：更新场景的 specialContentSupplement 字段（备将来使用） ============
    suspend fun updateSpecialContentSupplement(sceneId: String, content: String) {
        val existing = dao.getById(sceneId) ?: return
        dao.update(existing.copy(specialContentSupplement = content, updatedAt = System.currentTimeMillis()))
    }

    suspend fun updateRoleReplyLength(sceneId: String, roleReplyLength: Int) {
        val existing = dao.getById(sceneId) ?: return
        dao.update(existing.copy(roleReplyLength = roleReplyLength, updatedAt = System.currentTimeMillis()))
    }
}