// data/service/UserInfoService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool

/**
 * 用户信息服务（对应原 user_info_controller.py 的复杂逻辑）
 * 包含参数校验、解密、业务编排，方法入口给 ViewModel 调用
 */
class UserInfoService(
    private val userRepo: UserInfoRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "UserInfoService"
    }

    // ==================== 连接检查 ====================
    /**
     * 连接检查接口（本地实现）
     * 对应 Python: check_link
     */
    fun checkLink(): Map<String, Any> {
        return mapOf(
            "code" to 200,
            "message" to "连接正常",
            "data" to mapOf("status" to "yes")
        )
    }

    // ==================== 获取用户信息 ====================
    /**
     * 根据加密的用户 ID 获取用户信息
     * 对应 Python: get_user_info_post
     */
    suspend fun getUserInfo(userId: String): Map<String, Any?> {
        if (userId.isBlank()) {
            AppLogger.e(TAG, "获取用户信息失败：用户ID为空")
            throw IllegalArgumentException("用户ID不能为空")
        }

        val user = userRepo.getByUserId(userId)
            ?: throw NoSuchElementException("用户不存在").also {
                AppLogger.e(TAG, "用户不存在: userId=$userId")
            }

        return userToMap(user)
    }

    // ==================== 更新用户信息 ====================
    /**
     * 更新用户个人信息
     * 对应 Python: update_user_info_post
     */
    suspend fun updateUserInfo(
        userId: String,
        userName: String? = null,
        userHeadImg: String? = null,
        userBasicInfo: String? = null,
        systemSettings: String? = null,
        compulsorySettings: String? = null,
        ctrlByScene: Int? = null,
        autoScroll: Int? = null,
        fontSize: Int? = null,
        bubbleAlpha: Int? = null,
        replyLengthStart: String? = null,
        replyLengthEnd: String? = null,
        password: String? = null,
        phone: String? = null,
        email: String? = null,
        ipAddr: String? = null,
        routingModelId: String? = null
    ): Boolean {
        if (userId.isBlank()) {
            AppLogger.e(TAG, "更新用户信息失败：用户ID为空")
            throw IllegalArgumentException("用户ID不能为空")
        }

        val updated = userRepo.updateUser(
            userId = userId,
            userName = userName,
            userHeadImg = userHeadImg,
            userBasicInfo = userBasicInfo,
            systemSettings = systemSettings,
            compulsorySettings = compulsorySettings,
            ctrlByScene = ctrlByScene,
            autoScroll = autoScroll,
            fontSize = fontSize,
            bubbleAlpha = bubbleAlpha,
            replyLengthStart = replyLengthStart,
            replyLengthEnd = replyLengthEnd,
            password = password,
            phone = phone,
            email = email,
            ipAddr = ipAddr,
            routingModelId = routingModelId
        )
        if (updated == null) {
            AppLogger.e(TAG, "更新用户信息失败：用户不存在或更新出错: userId=$userId")
        }
        return updated != null
    }

    // ==================== 获取所有用户（分页） ====================
    /**
     * 获取所有用户（分页）
     * 对应 Python: get_all_users
     */
    suspend fun getAllUsers(limit: Int = 100, offset: Int = 0): List<Map<String, Any?>> {
        val users = userRepo.getAll(limit, offset)
        return users.map { userToMap(it) }
    }

    // ==================== 根据 ID 获取用户 ====================
    /**
     * 根据用户 ID 获取用户信息（无需解密，直接传入明文 ID）
     * 对应 Python: get_user_by_id
     */
    suspend fun getUserById(userId: String): Map<String, Any?> {
        val user = userRepo.getByUserId(userId)
            ?: throw NoSuchElementException("用户不存在").also {
                AppLogger.e(TAG, "用户不存在: userId=$userId")
            }
        return userToMap(user)
    }

    // ==================== 创建新用户 ====================
    /**
     * 创建新用户（本地注册逻辑，可用于离线场景）
     * 对应 Python: create_user
     */
    suspend fun createUser(userData: Map<String, String>): Map<String, Any?> {
        // 注意：创建用户包含唯一性校验，Repository 已处理
        val entity = UserInfoEntity(
            userId = snowflakeIdGenerator.nextIdString(),
            userName = userData["userName"] ?: "",
            userHeadImg = userData["userHeadImg"] ?: "default-avatar.png",
            userBasicInfo = userData["userBasicInfo"],
            systemSettings = userData["systemSettings"] ?: "{沉浸式角色扮演}",
            compulsorySettings = userData["compulsorySettings"],
            replyLengthStart = userData["replyLengthStart"] ?: "1",
            replyLengthEnd = userData["replyLengthEnd"] ?: "5000",
            loginId = userData["loginId"] ?: "",
            password = userData["password"] ?: "",
            phone = userData["phone"]?.trim()?.ifBlank { null } ?: null,
            email = userData["email"] ?: "",
            ipAddr = userData["ipAddr"] ?: "127.0.0.1"
        )
        val result = userRepo.createUser(entity)
        return if (result.isSuccess) {
            userToMap(result.getOrNull()!!)
        } else {
            val error = result.exceptionOrNull()
            AppLogger.e(TAG, "创建用户失败: ${error?.message}", error)
            throw IllegalArgumentException(error?.message ?: "创建失败")
        }
    }

    // ==================== 更新用户（全量/部分） ====================
    /**
     * 更新用户信息（支持任意字段）
     * 对应 Python: update_user (PUT)
     */
    suspend fun updateUser(userId: String, updateData: Map<String, String>): Map<String, Any?> {
        val updated = userRepo.updateUser(
            userId = userId,
            userName = updateData["userName"],
            userHeadImg = updateData["userHeadImg"],
            userBasicInfo = updateData["userBasicInfo"],
            systemSettings = updateData["systemSettings"],
            compulsorySettings = updateData["compulsorySettings"],
            replyLengthStart = updateData["replyLengthStart"],
            replyLengthEnd = updateData["replyLengthEnd"],
            password = updateData["password"],
            phone = updateData["phone"],
            email = updateData["email"],
            ipAddr = updateData["ipAddr"],
            routingModelId = updateData["routingModelId"]
        )
            ?: throw NoSuchElementException("用户不存在").also {
                AppLogger.e(TAG, "更新用户失败，用户不存在: userId=$userId")
            }
        return userToMap(updated)
    }

    // ==================== 删除用户 ====================
    /**
     * 删除用户
     * 对应 Python: delete_user
     */
    suspend fun deleteUser(userId: String): Boolean {
        val success = userRepo.deleteUser(userId)
        if (!success) {
            AppLogger.e(TAG, "删除用户失败，用户不存在: userId=$userId")
            throw NoSuchElementException("用户不存在")
        }
        return true
    }

    // ==================== 搜索用户 ====================
    /**
     * 根据关键字搜索用户（支持用户名或登录ID模糊匹配）
     * 对应 Python: search_users
     */
    suspend fun searchUsers(keyword: String, limit: Int = 100, offset: Int = 0): Pair<List<Map<String, Any?>>, Int> {
        val (users, total) = userRepo.search(keyword, limit, offset)
        return users.map { userToMap(it) } to total
    }

    // ==================== 验证用户信息（多条件） ====================
    /**
     * 多条件查询用户，用于检查账号是否存在
     * 对应 Python: check_user_info
     */
    suspend fun checkUserInfo(
        loginId: String? = null,
        phone: String? = null,
        email: String? = null,
        password: String? = null
    ): Map<String, Any?>? {
        // Repository 未直接提供组合查询，但可通过逐个字段查询实现
        // 原 Python 逻辑：如果多个条件都传了，取第一个匹配的
        if (!loginId.isNullOrBlank()) {
            val user = userRepo.getByLoginId(loginId)
            if (user != null) return userToMap(user)
        }
        if (!phone.isNullOrBlank()) {
            val user = userRepo.getByPhone(phone)
            if (user != null) return userToMap(user)
        }
        if (!email.isNullOrBlank()) {
            val user = userRepo.getByEmail(email)
            if (user != null) return userToMap(user)
        }
        return null
    }

    // ==================== 用户登录认证 ====================
    /**
     * 本地登录认证（明文密码验证）
     * 对应 Python: login_user
     */
    suspend fun loginUser(account: String, password: String): Map<String, Any?>? {
        val user = userRepo.authenticate(account, password)
        if (user != null) {
            return userToMap(user)
        }
        return null
    }

    // ==================== 统计用户数量 ====================
    suspend fun getUserCount(): Int {
        return userRepo.count()
    }

    // ==================== 工具方法 ====================
    /**
     * 将 UserInfoEntity 转换为 Map（驼峰命名，模拟原 model_dump(by_alias=True)）
     */
    private fun userToMap(user: UserInfoEntity): MutableMap<String, Any?> {
        return mutableMapOf(
            "userId" to user.userId,
            "userName" to user.userName,
            "userHeadImg" to user.userHeadImg,
            "userBasicInfo" to user.userBasicInfo,
            "systemSettings" to user.systemSettings,
            "compulsorySettings" to user.compulsorySettings,
            "ctrlByScene" to user.ctrlByScene,
            "autoScroll" to user.autoScroll,
            "fontSize" to user.fontSize,
            "bubbleAlpha" to user.bubbleAlpha,
            "replyLengthStart" to user.replyLengthStart,
            "replyLengthEnd" to user.replyLengthEnd,
            "loginId" to user.loginId,
            "password" to user.password,
            "phone" to user.phone,
            "email" to user.email,
            "ipAddr" to user.ipAddr,
            "routingModelId" to user.routingModelId,
            "createdAt" to user.createdAt,
            "updatedAt" to user.updatedAt
        )
    }
}