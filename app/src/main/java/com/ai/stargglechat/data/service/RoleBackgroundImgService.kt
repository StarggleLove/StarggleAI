// services/RoleBackgroundImgService.kt
package com.ai.stargglechat.services

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.repository.RoleCardRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * chatScree个人聊天背景图片处理
 */
class RoleBackgroundImgService(
    private val roleCardRepository: RoleCardRepository,
    private val backgroundStorageDir: File // 例如: context.filesDir/avatars/backgroundimg/
) {

    companion object {
        private const val TAG = "RoleBackgroundImgService"
    }

    /**
     * 上传角色背景图片
     * @param userId 用户ID
     * @param roleId 角色ID
     * @param imageBytes 图片字节数据
     * @param fileExtension 文件扩展名，如 ".jpg", ".png"
     * @return Result 包含数据库中存储的相对路径
     */
    suspend fun uploadBackground(
        userId: String,
        roleId: String,
        imageBytes: ByteArray,
        fileExtension: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            // 1. 校验图片数据
            if (imageBytes.isEmpty()) {
                throw IllegalArgumentException("文件为空")
            }

            // 2. 验证角色所有权
            val role = roleCardRepository.getByRoleId(roleId)
                ?: throw NoSuchElementException("未找到角色信息")
            if (role.userId != userId) {
                throw SecurityException("无权限为该角色上传背景图片")
            }

            // 3. 确保存储目录存在
            if (!backgroundStorageDir.exists() && !backgroundStorageDir.mkdirs()) {
                throw IOException("无法创建文件存储目录")
            }

            // 4. 生成唯一文件名：background_{roleId}_{timestamp}.ext
            val timestamp = System.currentTimeMillis()
            val ext = if (fileExtension.startsWith(".")) fileExtension else ".$fileExtension"
            val fileName = "background_${roleId}_${timestamp}$ext"
            val file = File(backgroundStorageDir, fileName)

            // 5. 保存文件
            file.writeBytes(imageBytes)

            if (!file.exists() || file.length() == 0L) {
                // 保存失败
                file.delete()
                throw IOException("文件保存失败")
            }

            // 6. 计算相对路径（相对于 app 内部存储根目录，这里使用 backgroundStorageDir 的绝对路径但不一定适合展示）
            // 原服务器存的是 "avatars/backgroundimg/filename"，我们保持一致
            val relativePath = "avatars/backgroundimg/$fileName"

            // 7. 更新角色背景图字段
            val updated = role.copy(roleBackImg = relativePath)
            roleCardRepository.updateRole(updated)

            AppLogger.d(TAG, "角色背景图片上传成功，roleId=$roleId, path=$relativePath")
            Result.success(relativePath)

        } catch (e: Exception) {
            AppLogger.e(TAG, "上传角色背景图片失败", e)
            Result.failure(e)
        }
    }

    /**
     * 获取角色背景图片
     * @param roleId 角色ID
     * @return Result 包含图片的绝对路径（存在且可访问）；若没有背景图或文件不存在则失败
     */
    suspend fun getBackground(roleId: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            // 1. 获取角色
            val role = roleCardRepository.getByRoleId(roleId)
                ?: throw NoSuchElementException("未找到角色信息")

            val relativePath = role.roleBackImg
            if (relativePath.isNullOrBlank()) {
                throw NoSuchElementException("未找到背景图")
            }

            // 2. 构建绝对路径（假设 backgroundStorageDir 外层的根目录与相对路径对齐）
            // 这里我们直接拼接 backgroundStorageDir 父目录 + 相对路径
            // 因为 backgroundStorageDir 指向 "avatars/backgroundimg/" 目录，其父目录即 "avatars"
            // 我们也可以直接用 File(backgroundStorageDir, File(relativePath).name) 但更灵活的是基于根目录
            val actualFile = File(backgroundStorageDir.parent, relativePath)
            // 或者简单使用 backgroundStorageDir 的绝对路径，结合文件名
            // 另一种方式：val fileName = File(relativePath).name; val file = File(backgroundStorageDir, fileName)
            // 为确保解析正确，我们这样：
            val fileName = File(relativePath).name
            val file = File(backgroundStorageDir, fileName)

            // 3. 检查文件存在性
            if (!file.exists()) {
                throw IOException("背景图文件不存在")
            }
            if (file.length() == 0L) {
                throw IOException("背景图文件损坏")
            }

            Result.success(file.absolutePath)

        } catch (e: Exception) {
            AppLogger.e(TAG, "获取角色背景图片失败", e)
            Result.failure(e)
        }
    }
}