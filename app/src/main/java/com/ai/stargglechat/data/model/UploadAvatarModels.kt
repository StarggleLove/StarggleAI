package com.ai.stargglechat.data.model

import com.google.gson.annotations.SerializedName

data class UploadAvatarResponse(
    @SerializedName("code") val code: Int,
    @SerializedName("msg") val msg: String?,
    @SerializedName("data") val data: UploadAvatarData?
)

data class UploadAvatarData(
    @SerializedName("url") val url: String
)