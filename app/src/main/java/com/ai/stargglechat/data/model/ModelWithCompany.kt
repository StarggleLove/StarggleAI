// data/model/ModelWithCompany.kt
package com.ai.stargglechat.data.model

import androidx.room.ColumnInfo

data class ModelWithCompany(
    // AiModelInfo 字段
    @ColumnInfo(name = "ai_model_id")
    val aiModelId: String,
    @ColumnInfo(name = "com_id")
    val comId: String,
    @ColumnInfo(name = "user_id")
    val userId: String,
    @ColumnInfo(name = "com_name")
    val comName: String,           // 模型中存储的运营商名称（冗余字段）
    @ColumnInfo(name = "ai_model_name")
    val aiModelName: String,
    @ColumnInfo(name = "ai_model_type")
    val aiModelType: String,
    @ColumnInfo(name = "is_using")
    val isUsing: String,
    @ColumnInfo(name = "is_think")
    val isThink: String,
    @ColumnInfo(name = "extra_config")
    val extraConfig: String?,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,

    // 运营商详细信息（来自 company_info）
    @ColumnInfo(name = "company_com_name")   // 别名，避免与 comName 冲突
    val companyComName: String?,
    @ColumnInfo(name = "com_url")
    val comUrl: String?,
    @ColumnInfo(name = "company_api_key")    // 别名，与 ai_model_info 无冲突
    val companyApiKey: String?
)