package com.ai.stargglechat.data.model

import com.google.gson.annotations.SerializedName

// 运营商信息
data class CompanyInfo(
    @SerializedName("comId") val comId: String,
    @SerializedName("comName") val comName: String
)

// 模型信息
data class ModelInfo(
    @SerializedName("aiModelId") val aiModelId: String,
    @SerializedName("comId") val comId: String,
    @SerializedName("comName") val comName: String?,
    @SerializedName("aiModelName") val aiModelName: String,
    @SerializedName("aiModelType") val aiModelType: String = "0", // "0"=文本，"2"=语音
    @SerializedName("isUsing") val isUsing: String = "0",
    @SerializedName("extraConfig") val extraConfig: String? = null // JSON: { voiceTone, speed, pitch }
)

// 运营商列表响应
data class CompanyListResponse(
    val code: Int,
    val msg: String?,
    val data: List<CompanyInfo>?
)

// 模型列表响应
data class ModelListResponse(
    val code: Int,
    val msg: String?,
    val data: List<ModelInfo>?
)

// 保存/更新模型的响应
data class SaveModelResponse(
    val code: Int,
    val msg: String?
)

// 删除模型的响应
data class DeleteModelResponse(
    val code: Int,
    val msg: String?
)

// 语音试听请求的额外参数（TTS 接口已在 ApiService 中定义，这里复用）