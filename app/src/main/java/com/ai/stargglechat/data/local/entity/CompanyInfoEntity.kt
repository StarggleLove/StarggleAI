// data/local/entity/CompanyInfoEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 大模型运营商信息表
 */
@Entity(
    tableName = "company_info",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["com_name"])
    ]
)
data class CompanyInfoEntity(
    @PrimaryKey
    @ColumnInfo(name = "com_id")
    val comId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "com_name")
    val comName: String,

    @ColumnInfo(name = "com_url")
    val comUrl: String,

    @ColumnInfo(name = "api_key")
    val apiKey: String = "",  // 仅存储标记 "SECURE"；真实密钥在 SecureStorage 中

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)