// data/repository/UserInfoRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.UserInfoDao
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.util.DataTool

class UserInfoRepository(private val userInfoDao: UserInfoDao) {

    // ========== 基础查询 ==========
    suspend fun getByUserId(userId: String): UserInfoEntity? =
        userInfoDao.getByUserId(userId)

    suspend fun getByLoginId(loginId: String): UserInfoEntity? =
        userInfoDao.getByLoginId(loginId)

    suspend fun getByEmail(email: String): UserInfoEntity? =
        userInfoDao.getByEmail(email)

    suspend fun getByPhone(phone: String): UserInfoEntity? =
        userInfoDao.getByPhone(phone)

    suspend fun getByUserName(userName: String): UserInfoEntity? =
        userInfoDao.getByUserName(userName)

    suspend fun getAll(limit: Int = 100, offset: Int = 0): List<UserInfoEntity> =
        userInfoDao.getAll(limit, offset)

    suspend fun search(keyword: String, limit: Int = 100, offset: Int = 0): Pair<List<UserInfoEntity>, Int> {
        val list = userInfoDao.search(keyword, limit, offset)
        val total = userInfoDao.searchCount(keyword)
        return list to total
    }

    suspend fun count(): Int = userInfoDao.count()

    // ========== 用户创建 (带唯一性校验) ==========
    /**
     * 创建用户，返回 Result<UserInfoEntity>
     * 失败时 Result.failure(IllegalArgumentException) 包含错误信息
     */
    suspend fun createUser(user: UserInfoEntity): Result<UserInfoEntity> {
        return try {
            // 检查唯一约束
            userInfoDao.getByLoginId(user.loginId)?.let {
                return Result.failure(IllegalArgumentException("登录ID已存在"))
            }
//            userInfoDao.getByPhone(user.phone)?.let {
//                return Result.failure(IllegalArgumentException("手机号已存在"))
//            }
            userInfoDao.getByEmail(user.email)?.let {
                return Result.failure(IllegalArgumentException("邮箱已存在"))
            }

            // 插入
            userInfoDao.insert(user)
            Result.success(user)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ========== 用户更新 (带字段变更检查) ==========
    /**
     * 更新用户信息，返回更新后的实体
     * 若 userId 不存在，返回 null
     */
    suspend fun updateUser(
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
        isThink: Int? = null,
        replyLengthStart: String? = null,
        replyLengthEnd: String? = null,
        password: String? = null,
        phone: String? = null,
        email: String? = null,
        ipAddr: String? = null,
        routingModelId: String? = null
    ): UserInfoEntity? {
        val existing = userInfoDao.getByUserId(userId) ?: return null

        // 校验修改后唯一性冲突（仅当新值与现有不同时才检查）
        val newPhone = phone ?: existing.phone
        val newEmail = email ?: existing.email
        val newLoginId = existing.loginId // login_id 一般不允许修改，这里保持不变

//        if (newPhone != existing.phone) {
//            userInfoDao.getByPhone(newPhone)?.let {
//                throw IllegalArgumentException("手机号已存在")
//            }
//        }
        if (newEmail != existing.email) {
            userInfoDao.getByEmail(newEmail)?.let {
                throw IllegalArgumentException("邮箱已存在")
            }
        }

        val updated = existing.copy(
            userName = userName ?: existing.userName,
            userHeadImg = userHeadImg ?: existing.userHeadImg,
            userBasicInfo = userBasicInfo ?: existing.userBasicInfo,
            systemSettings = systemSettings ?: existing.systemSettings,
            compulsorySettings = compulsorySettings ?: existing.compulsorySettings,
            ctrlByScene = ctrlByScene ?: existing.ctrlByScene,
            autoScroll = autoScroll ?: existing.autoScroll,
            fontSize = fontSize ?: existing.fontSize,
            bubbleAlpha = bubbleAlpha ?: existing.bubbleAlpha,
            isThink = isThink ?: existing.isThink,
            replyLengthStart = replyLengthStart ?: existing.replyLengthStart,
            replyLengthEnd = replyLengthEnd ?: existing.replyLengthEnd,
            password = password ?: existing.password,
            phone = newPhone,
            email = newEmail,
            ipAddr = ipAddr ?: existing.ipAddr,
            routingModelId = routingModelId ?: existing.routingModelId,
            updatedAt = System.currentTimeMillis()
        )

        userInfoDao.update(updated)
        return updated
    }

    // ========== 删除 ==========
    suspend fun deleteUser(userId: String): Boolean =
        userInfoDao.deleteByUserId(userId) > 0

    // ========== 主键迁移 ==========
    /**
     * 将用户行迁移到新的 userId（云端 userId 变化时保留本地头像/基本设定等数据）
     */
    suspend fun rekeyUser(oldUserId: String, newUserId: String): Boolean =
        userInfoDao.rekeyUser(oldUserId, newUserId) > 0

    // ========== 认证 ==========
    /**
     * 用户名/手机号 + 密码 认证
     * 成功返回 UserInfoEntity，失败返回 null
     */
    suspend fun authenticate(account: String, password: String): UserInfoEntity? {
        // 先按 loginId 查，若未找到则按 phone 查（兼容手机号登录）
        val user = userInfoDao.getByLoginId(account)
            ?: userInfoDao.getByPhone(account)
            ?: return null

        return if (user.password == password) user else null
    }
}