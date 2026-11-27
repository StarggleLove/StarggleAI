package com.ai.stargglechat.ui.util

import android.content.Context
import android.util.Log
import com.ai.stargglechat.config.ServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * 统一的图片路径解析工具。
 * 所有 ViewModel 的图片 URL 构造都应通过此类，避免各处重复实现。
 */
object ImagePathResolver {
    private const val TAG = "ImagePathResolver"

    /** 复用的 OkHttp 客户端，用于头像下载 */
    private val downloadClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 仅解析本地图片路径（本地文件或 HTTP URL）。
     * 无法在本地找到时返回空字符串，不构造远程 URL。
     * 适用于仅存储在本地、服务端没有副本的图片（如本地角色头像）。
     */
    fun resolveLocal(context: Context, path: String?): String {
        if (path.isNullOrBlank()) return ""
        if (path.startsWith("http")) return path
        val file = File(path)
        if (file.isAbsolute && file.exists()) return path
        val avatarsDir = File(context.filesDir, "avatars")
        val fileName = File(path).name
        val resolved = File(avatarsDir, fileName)
        return if (resolved.exists()) resolved.absolutePath else ""
    }

    /**
     * 解析图片路径：优先本地文件 → 服务端 URL 兜底。
     * 适用于可能从云端同步的图片（如房间头像、成员头像）。
     */
    fun resolve(context: Context, path: String?): String {
        val local = resolveLocal(context, path)
        if (local.isNotBlank() && (local.startsWith("http") || File(local).exists())) {
            Log.d(TAG, "resolve path=$path → local=$local")
            return local
        }
        val serverUrl = ServerConfig.resolveImageUrl(path)
        Log.d(TAG, "resolve path=$path → server=$serverUrl")
        return serverUrl
    }

    /**
     * 将相对路径图片从服务器下载到本地 avatars 目录。
     * 文件已存在时默认跳过；forceRefresh=true 时强制重新下载。
     * 下载失败不抛异常。
     *
     * @param forceRefresh 为 true 时删除已有文件后重新下载，用于云端图片可能已更新的场景
     * @return true 表示本地已有缓存（已存在或下载成功）
     */
    suspend fun downloadToLocal(context: Context, path: String?, forceRefresh: Boolean = false): Boolean {
        if (path.isNullOrBlank()) return false
        if (path.startsWith("http")) return false // 已是完整 URL，无需下载

        val url = ServerConfig.resolveImageUrl(path)
        if (url.isBlank()) return false

        val avatarsDir = File(context.filesDir, "avatars").also {
            if (!it.exists()) it.mkdirs()
        }
        val fileName = File(path).name
        val destFile = File(avatarsDir, fileName)
        if (destFile.exists() && !forceRefresh) {
            Log.d(TAG, "downloadToLocal: already cached → ${destFile.absolutePath}")
            return true
        }
        if (forceRefresh && destFile.exists()) {
            destFile.delete()
            Log.d(TAG, "downloadToLocal: force refresh, deleted old → ${destFile.absolutePath}")
        }

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                val response = downloadClient.newCall(request).execute()
                if (response.isSuccessful) {
                    response.body?.byteStream()?.use { input ->
                        FileOutputStream(destFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    Log.d(TAG, "downloadToLocal: downloaded $url → ${destFile.absolutePath}")
                    true
                } else {
                    Log.w(TAG, "downloadToLocal: HTTP ${response.code} for $url")
                    false
                }
            } catch (e: Exception) {
                Log.w(TAG, "downloadToLocal: failed $url", e)
                false
            }
        }
    }
}
