package com.ai.stargglechat.data.model

import com.google.gson.annotations.SerializedName

/**
 * 完整运营商信息（用于运营商管理界面）
 */
data class CompanyFullInfo(
    @SerializedName("comId") val comId: String,
    @SerializedName("comName") val comName: String,
    @SerializedName("comUrl") val comUrl: String,
    @SerializedName("apiKey") val apiKey: String
)

// 运营商列表响应
data class CompanyFullListResponse(
    val code: Int,
    val msg: String?,
    val data: List<CompanyFullInfo>?
)

// 保存/更新响应
data class CompanySaveResponse(
    val code: Int,
    val msg: String?,
    val data: CompanyFullInfo? = null
)