package com.ai.stargglechat.data.model

import com.google.gson.annotations.SerializedName

data class SuggestionResponse(
    val code: Int,
    val msg: String?,
    val data: SuggestionData?
)

data class SuggestionData(
    @SerializedName("suggestions")
    val suggestions: List<String>? = emptyList()
)