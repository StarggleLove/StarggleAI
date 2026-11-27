// data/BaseResponse.kt
package com.ai.stargglechat.data.model

data class BaseResponse<T>(
    val code: Int,
    val msg: String? = null,
    val data: T? = null
)
