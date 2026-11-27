package com.ai.stargglechat.network

import android.util.Log
import com.google.gson.GsonBuilder
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object RetrofitClient {
    var BASE_URL = "http://10.0.2.2:8000"

    // Phase 1 安全加固：release 模式关闭 BODY 日志（默认 NONE，调试时改为 BODY）
    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor(HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.NONE  // 生产环境不打印请求/响应体
        })
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private var retrofit: Retrofit? = null
    private var apiService: ApiService? = null

    fun init(baseUrl: String) {
        BASE_URL = baseUrl
        Log.d("RetrofitClient", "初始化 Retrofit，baseUrl: $baseUrl")
        retrofit = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create(GsonBuilder().create()))
            .build()
        apiService = retrofit?.create(ApiService::class.java)
    }

    fun getApiService(): ApiService {
        return apiService ?: throw IllegalStateException("RetrofitClient not initialized. Call init(baseUrl) first.")
    }

    /**
     * 将相对路径或服务器路径转换为完整可访问的 URL。
     * - 如果已经是 http 开头，直接返回。
     * - 否则移除前导斜杠，在前面补上 BASE_URL + "/chat/" 。
     * 这样保证与 Web 端的路径规则一致。
     */
    fun resolveUrl(path: String?): String {
        if (path.isNullOrBlank()) return ""
        if (path.startsWith("http")) return path
        val trimmed = path.trimStart('/')
        return "$BASE_URL/chat/$trimmed"
    }
}