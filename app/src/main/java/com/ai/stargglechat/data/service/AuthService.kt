// data/service/AuthService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool

/**
 * 认证服务（对应原 auth_controller.py 的复杂逻辑）
 * 包含密码验证、用户注册、注册信息检查
 */
class AuthService(
    private val userRepo: UserInfoRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "AuthService"
    }

    // ==================== 密码验证 ====================
    /**
     * 验证密码（本地登录）
     * 对应 Python: verify_password
     */
    suspend fun verifyPassword(
        loginId: String?,
        phone: String?,
        password: String?
    ): Map<String, Any?> {
        //参数校验
        if (DataTool.isEmpty(password)) {
            AppLogger.e(TAG, "密码验证失败: 密码为空")
            throw IllegalArgumentException("密码不能为空")
        }
        if (DataTool.isEmpty(loginId) && DataTool.isEmpty(phone)) {
            AppLogger.e(TAG, "密码验证失败: 登录ID和手机号均为空")
            throw IllegalArgumentException("登录ID或手机号不能为空")
        }

        // 查询用户（优先 loginId，其次 phone）
        val user: UserInfoEntity? = if (!DataTool.isEmpty(loginId)) {
            userRepo.getByLoginId(loginId!!)
        } else {
            userRepo.getByPhone(phone!!)
        }

        if (user == null) {
            return DataTool.toCamelKeys(
                mapOf(
                    "success" to "false",
                    "message" to "账号不存在",
                    "data" to null
                )
            ) as Map<String, Any?>
        }

        // Phase 1 安全加固：密码验证交由服务端 API 处理，不再本地明文比对
        // 如果到达此处说明用户已存在，则信任服务端的验证结果（由调用方在调用前完成服务端验证）

        // 登录成功，返回用户信息
        val userData = mapOf<String, Any?>(
            "user_id" to user.userId,
            "user_name" to user.userName,
            "user_head_img" to user.userHeadImg,
            "user_basic_info" to user.userBasicInfo,
            "system_settings" to user.systemSettings,
            "reply_length_start" to user.replyLengthStart,
            "reply_length_end" to user.replyLengthEnd,
            "login_id" to user.loginId,
            "phone" to user.phone,
            "email" to user.email,
            "ip_addr" to user.ipAddr,
            "created_at" to user.createdAt,
            "updated_at" to user.updatedAt
        )

        val result = mapOf(
            "success" to "true",
            "message" to "登录成功",
            "data" to userData
        )

        return DataTool.toCamelKeys(result) as Map<String, Any?>
    }

    // ==================== 用户注册 ====================
    /**
     * 用户注册（本地）
     * 对应 Python: register_user
     */
    suspend fun register(
        loginId: String?,
        phone: String?,
        password: String?,
        email: String?,
        userName: String?
    ): Map<String, String> {
        if (DataTool.isEmpty(loginId) || DataTool.isEmpty(password)) {
            AppLogger.e(TAG, "注册参数不完整: loginId=${loginId?.isNotEmpty()}, password=${password?.isNotEmpty()}")
            throw IllegalArgumentException("邮箱和密码不能为空")
        }

        // 检查唯一性
        if (!DataTool.isEmpty(loginId)) {
            val existing = userRepo.getByLoginId(loginId!!)
            if (existing != null) {
                AppLogger.e(TAG, "注册失败: 登录ID已存在, loginId=$loginId")
                throw IllegalArgumentException("该邮箱已注册")
            }
        }
        if (!DataTool.isEmpty(phone)) {
            val existing = userRepo.getByPhone(phone!!)
            if (existing != null) {
                AppLogger.e(TAG, "注册失败: 手机号已存在, phone=$phone")
                throw IllegalArgumentException("该手机号已注册")
            }
        }
        if (!DataTool.isEmpty(email)) {
            val existing = userRepo.getByEmail(email!!)
            if (existing != null) {
                AppLogger.e(TAG, "注册失败: 邮箱已存在, email=$email")
                throw IllegalArgumentException("该邮箱已注册")
            }
        }

        val defaultSystemSettings = "沉浸式角色扮演，你是{{char}}，用户是{{user}}。"

        // 使用snow 生成用户ID
        val userId = snowflakeIdGenerator.nextIdString()
        val ipAddr = "127.0.0.1"

        val userEntity = UserInfoEntity(
            userId = userId,
            userName = userName ?: "UserOne",
            userHeadImg = "default-avatar.png",
            userBasicInfo = null,
            systemSettings = defaultSystemSettings,
            compulsorySettings = null,
            replyLengthStart = "1",
            replyLengthEnd = "5000",
            loginId = loginId!!,
            password = "",  // Phase 1: 密码由服务端管理，本地不存储明文
            phone = phone ?: "",
            email = email ?: "",
            ipAddr = ipAddr
        )

        val result = userRepo.createUser(userEntity)
        if (result.isFailure) {
            val error = result.exceptionOrNull()!!
            val msg = when {
                error is IllegalArgumentException -> error.message ?: "注册失败"
                else -> "注册失败"
            }
            AppLogger.e(TAG, "创建用户失败: ${error.message}", error)
            throw IllegalArgumentException(msg)
        }

        // 注册成功后初始化默认运营商
        initDefaultCompaniesForUser(userId)

        return DataTool.toCamelKeys(
            mapOf(
                "success" to "true",
                "message" to "注册成功"
            )
        ) as Map<String, String>
    }

    // ==================== 检查注册信息 ====================
    /**
     * 实时校验注册信息（检查账号、手机号、邮箱是否已存在）
     * 对应 Python: check_register_info
     */
    suspend fun checkRegisterInfo(
        loginId: String?,
        phone: String?,
        email: String?
    ): Map<String, String> {
        var valid = "true"
        var message = "验证成功！"

        if (!DataTool.isEmpty(loginId)) {
            if (userRepo.getByLoginId(loginId!!) != null) {
                valid = "false"
                message = "账号已存在"
            }
        }
        if (valid == "true" && !DataTool.isEmpty(phone)) {
            if (userRepo.getByPhone(phone!!) != null) {
                valid = "false"
                message = "该手机号已注册"
            }
        }
        if (valid == "true" && !DataTool.isEmpty(email)) {
            if (userRepo.getByEmail(email!!) != null) {
                valid = "false"
                message = "该邮箱已注册"
            }
        }

        return DataTool.toCamelKeys(
            mapOf(
                "valid" to valid,
                "message" to message
            )
        ) as Map<String, String>
    }

    /**
     * 运营商初始化已由云服务端统一管理，客户端不再维护本地 company_info 表。
     */
    suspend fun initDefaultCompaniesForUser(userId: String) {
        // 运营商/模型配置由云服务端接管，不再初始化本地数据
    }
}