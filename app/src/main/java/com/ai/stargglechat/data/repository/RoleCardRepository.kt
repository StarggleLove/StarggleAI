// data/repository/RoleCardRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import androidx.sqlite.db.SimpleSQLiteQuery
import com.ai.stargglechat.data.local.dao.RoleCardDao
import com.ai.stargglechat.data.local.entity.RoleCardEntity

class RoleCardRepository(
    private val dao: RoleCardDao
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    // ========== 基础 CRUD ==========
    suspend fun getByRoleId(roleId: String) = dao.getByRoleId(roleId)

    /** 通过 room_members 关联查 room 成员的 role_card（精准匹配，避免同名歧义） */
    suspend fun getByRoomMember(roleName: String, roomId: String) = dao.getByRoomMember(roleName, roomId)

    suspend fun createRole(role: RoleCardEntity): RoleCardEntity {
        val final = if (role.roleId.isBlank()) role.copy(roleId = snowflakeIdGenerator.nextIdString()) else role
        dao.insert(final)
        return final
    }

    suspend fun updateRole(role: RoleCardEntity) = dao.update(role)

    suspend fun deleteRole(roleId: String): Boolean = dao.deleteByRoleId(roleId) > 0

    // ========== 查询 ==========
    suspend fun getRoles(
        userId: String? = null,
        sceneType: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity> = dao.getAllWithFilters(userId = userId, sceneType = sceneType, limit = limit, offset = offset)

    suspend fun getRolesOrdered(
        userId: String? = null,
        sceneType: String? = null,
        orderDesc: Boolean = true,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity> = dao.getAllOrdered(userId = userId, sceneType = sceneType, orderDesc = orderDesc, limit = limit, offset = offset)

    suspend fun countRoles(userId: String? = null): Int = dao.count(userId)

    // ========== 搜索 ==========
    suspend fun searchRoles(
        roleName: String? = null,
        sceneType: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity> = dao.search(roleName = roleName, sceneType = sceneType, limit = limit, offset = offset)

    /**
     * 增强搜索（处理多个搜索参数），对应后端 advanced_search
     * 现在支持多个关键词的 OR 模糊搜索
     */
    suspend fun advancedSearch(
        roleName: String? = null,
        userId: String? = null,
        sceneType: String? = "public",
        searchParams: List<String?>? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoleCardEntity> {
        // 分离性别和关键词
        var sex1: String? = null
        var sex2: String? = null
        val keywords = mutableListOf<String>()

        searchParams?.filterNotNull()?.forEach { param ->
            when (param.trim()) {
                "男性" -> { sex1 = sex1 ?: "男" }
                "女性" -> { sex2 = sex2 ?: "女" }
                "男" -> { sex1 = sex1 ?: "男" }
                "女" -> { sex2 = sex2 ?: "女" }
                else -> if (param.isNotBlank()) keywords.add(param.trim())
            }
        }

        // 如果没有关键词或关键词只有一个，仍使用静态查询（性能更优）
        if (keywords.isEmpty() || keywords.size == 1) {
            val keyword = if (keywords.isNotEmpty()) keywords.first() else null
            return dao.advancedSearch(
                userId = userId,
                sceneType = sceneType ?: "public",
                roleName = roleName,
                sex1 = sex1,
                sex2 = sex2,
                keyword = keyword,
                limit = limit,
                offset = offset
            )
        }

        // 动态构建多关键词 OR 条件 SQL
        val whereClauses = mutableListOf<String>()
        val args = mutableListOf<Any?>()

        if (!userId.isNullOrBlank()) {
            whereClauses.add("user_id = ?")
            args.add(userId)
        }
        if (!sceneType.isNullOrBlank()) {
            whereClauses.add("scene_type = ?")
            args.add(sceneType)
        }
        if (!roleName.isNullOrBlank()) {
            whereClauses.add("role_name LIKE ?")
            args.add("%$roleName%")
        }
        // 性别条件（使用 LIKE 模糊匹配，兼容 男/男性/male 和 女/女性/female 等多种写法）
        if (sex1 != null || sex2 != null) {
            val sexConditions = mutableListOf<String>()
            sex1?.let {
                sexConditions.add("role_sex LIKE ?")
                args.add("%$it%")
            }
            sex2?.let {
                sexConditions.add("role_sex LIKE ?")
                args.add("%$it%")
            }
            if (sexConditions.isNotEmpty()) {
                whereClauses.add("(${sexConditions.joinToString(" OR ")})")
            }
        }
        // 多关键词 OR 条件
        if (keywords.isNotEmpty()) {
            val likeConditions = keywords.map { "custom_content LIKE ?" }
            whereClauses.add("(${likeConditions.joinToString(" OR ")})")
            keywords.forEach { args.add("%$it%") }
        }

        val whereSQL = if (whereClauses.isNotEmpty()) "WHERE ${whereClauses.joinToString(" AND ")}" else ""
        val sql = "SELECT * FROM role_card $whereSQL ORDER BY updated_at DESC LIMIT ? OFFSET ?"
        args.add(limit)
        args.add(offset)

        val query = SimpleSQLiteQuery(sql, args.toTypedArray())
        return dao.advancedSearchRaw(query)
    }

    // ========== 聊天角色列表（带统计） ==========
    suspend fun getRoleChatList(userId: String, limit: Int = 100, offset: Int = 0): List<RoleCardDao.RoleCardChatItem> =
        dao.getRoleChatList(userId, limit, offset)

    // ========== 业务方法 对应原getAllCharacter==========
    suspend fun getPublicRoles(sceneType: String = "public", limit: Int = 100, offset: Int = 0) =
        getRolesOrdered(sceneType = sceneType, orderDesc = true, limit = limit, offset = offset)

    suspend fun getUserRoles(userId: String, limit: Int = 100, offset: Int = 0) =
        getRolesOrdered(userId = userId, orderDesc = true, limit = limit, offset = offset)

    suspend fun updateUserPerception(roleId: String, userPerception: String): Boolean {
        val role = dao.getByRoleId(roleId) ?: return false
        val updated = role.copy(userPerception = userPerception, updatedAt = System.currentTimeMillis())
        dao.update(updated)
        return true
    }

    suspend fun clearMemory(roleId: String, userId: String): Boolean {
        val role = dao.getByRoleId(roleId) ?: return false
        if (role.userId != userId) return false
        val updated = role.copy(sceneSummary = null, userPerception = null, updatedAt = System.currentTimeMillis())
        dao.update(updated)
        return true
    }

    /**
     * 更新角色在对话历史表中的头像
     * 对应后端 update_role_head_img_in_history
     * @param roleId 角色ID
     * @param newHeadImg 新头像URL
     * @param roomHistoryRepo 对话历史仓库实例
     * @return 是否成功（至少更新一条记录）
     */
    suspend fun updateRoleHeadImgInHistory(
        roleId: String,
        newHeadImg: String,
        roomHistoryRepo: RoomDialogueHistoryRepository
    ): Boolean {
        val count = roomHistoryRepo.updateRoleHeadImgByRoleId(roleId, newHeadImg)
        return count > 0
    }
}