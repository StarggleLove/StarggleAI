// data/local/dao/UserInfoDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.UserInfoEntity

@Dao
interface UserInfoDao {

    // ========== 基础查询 ==========
    @Query("SELECT * FROM user_info WHERE user_id = :userId")
    suspend fun getByUserId(userId: String): UserInfoEntity?

    @Query("SELECT * FROM user_info WHERE login_id = :loginId")
    suspend fun getByLoginId(loginId: String): UserInfoEntity?

    @Query("SELECT * FROM user_info WHERE email = :email")
    suspend fun getByEmail(email: String): UserInfoEntity?

    @Query("SELECT * FROM user_info WHERE phone = :phone")
    suspend fun getByPhone(phone: String?): UserInfoEntity?

    @Query("SELECT * FROM user_info WHERE user_name = :userName")
    suspend fun getByUserName(userName: String): UserInfoEntity?

    @Deprecated("Phase 1 安全加固：移除明文密码验证，改用服务端 Token")
    @Query("SELECT * FROM user_info WHERE login_id = :loginId AND password = :password")
    suspend fun authenticate(loginId: String, password: String): UserInfoEntity? = null

    // ========== 列表与搜索 ==========
    @Query("SELECT * FROM user_info ORDER BY user_name LIMIT :limit OFFSET :offset")
    suspend fun getAll(limit: Int = 100, offset: Int = 0): List<UserInfoEntity>

    @Query("SELECT * FROM user_info WHERE user_name LIKE '%' || :keyword || '%' OR login_id LIKE '%' || :keyword || '%' ORDER BY user_name LIMIT :limit OFFSET :offset")
    suspend fun search(keyword: String, limit: Int = 100, offset: Int = 0): List<UserInfoEntity>

    @Query("SELECT COUNT(*) FROM user_info")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM user_info WHERE user_name LIKE '%' || :keyword || '%' OR login_id LIKE '%' || :keyword || '%'")
    suspend fun searchCount(keyword: String): Int

    /**
     * 动态筛选查询（简易实现，复杂筛选可在上层 Repository 处理）
     * 参数为 null 时忽略该条件
     */
    @Query("""
        SELECT * FROM user_info 
        WHERE (:userName IS NULL OR user_name LIKE '%' || :userName || '%')
          AND (:loginId IS NULL OR login_id = :loginId)
          AND (:phone IS NULL OR phone = :phone)
          AND (:email IS NULL OR email = :email)
        ORDER BY user_name
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getWithFilters(
        userName: String? = null,
        loginId: String? = null,
        phone: String? = null,
        email: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<UserInfoEntity>

    @Query("""
        SELECT COUNT(*) FROM user_info 
        WHERE (:userName IS NULL OR user_name LIKE '%' || :userName || '%')
          AND (:loginId IS NULL OR login_id = :loginId)
          AND (:phone IS NULL OR phone = :phone)
          AND (:email IS NULL OR email = :email)
    """)
    suspend fun countWithFilters(
        userName: String? = null,
        loginId: String? = null,
        phone: String? = null,
        email: String? = null
    ): Int

    // ========== 增删改 ==========
    @Insert(onConflict = OnConflictStrategy.ABORT) // 违反唯一约束时抛出异常，由上层处理
    suspend fun insert(user: UserInfoEntity)

    @Update
    suspend fun update(user: UserInfoEntity)

    @Query("DELETE FROM user_info WHERE user_id = :userId")
    suspend fun deleteByUserId(userId: String): Int

    /**
     * 迁移用户主键：将用户行从旧 userId 改到新 userId（保留行内全部数据）。
     * 用于云端 userId 变化时本地行跟随，避免"删除重建"丢失头像/基本设定。
     */
    @Query("UPDATE user_info SET user_id = :newUserId WHERE user_id = :oldUserId")
    suspend fun rekeyUser(oldUserId: String, newUserId: String): Int
}