// data/local/dao/CompanyInfoDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.CompanyInfoEntity

@Dao
interface CompanyInfoDao {

    @Query("SELECT * FROM company_info WHERE com_id = :comId")
    suspend fun getById(comId: String): CompanyInfoEntity?

    @Query("SELECT * FROM company_info WHERE user_id = :userId ORDER BY com_name")
    suspend fun getByUserId(userId: String): List<CompanyInfoEntity>

    @Query("SELECT * FROM company_info WHERE com_name = :comName LIMIT 1")
    suspend fun getByComName(comName: String): CompanyInfoEntity?

    @Query("SELECT * FROM company_info WHERE (:userId IS NULL OR user_id = :userId) AND (:comName IS NULL OR com_name LIKE '%' || :comName || '%') ORDER BY com_name LIMIT :limit OFFSET :offset")
    suspend fun getByConditions(
        userId: String? = null,
        comName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<CompanyInfoEntity>

    // 新增：条件计数
    @Query("SELECT COUNT(*) FROM company_info WHERE (:userId IS NULL OR user_id = :userId) AND (:comName IS NULL OR com_name LIKE '%' || :comName || '%')")
    suspend fun countByConditions(
        userId: String? = null,
        comName: String? = null
    ): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(company: CompanyInfoEntity)

    @Update
    suspend fun update(company: CompanyInfoEntity)

    @Query("DELETE FROM company_info WHERE com_id = :comId")
    suspend fun deleteById(comId: String): Int

    @Query("SELECT COUNT(*) FROM company_info WHERE user_id = :userId")
    suspend fun countByUserId(userId: String): Int

    @Query("SELECT COUNT(*) FROM company_info WHERE com_id = :comId AND (:userId IS NULL OR user_id = :userId)")
    suspend fun checkExists(comId: String, userId: String? = null): Boolean

    /** 获取所有运营商（用于 API Key 迁移） */
    @Query("SELECT * FROM company_info")
    suspend fun getAllRaw(): List<CompanyInfoEntity>

    /** 更新 api_key 列（迁移明文 Key 到 SecureStorage 后标记为 SECURE） */
    @Query("UPDATE company_info SET api_key = :apiKey WHERE com_id = :comId")
    suspend fun updateApiKeyColumn(comId: String, apiKey: String)
}