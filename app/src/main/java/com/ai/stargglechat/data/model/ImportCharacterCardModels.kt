package com.ai.stargglechat.data.model

import com.google.gson.annotations.SerializedName

data class ImportCharacterCardResponse(
    @SerializedName("code") val code: Int,
    @SerializedName("msg") val msg: String?,
    @SerializedName("data") val data: ImportCharacterCardData?
)

data class ImportCharacterCardData(
    @SerializedName("success") val success: Boolean?,
    @SerializedName("roleName") val roleName: String?,
    @SerializedName("roleId") val roleId: String?
)