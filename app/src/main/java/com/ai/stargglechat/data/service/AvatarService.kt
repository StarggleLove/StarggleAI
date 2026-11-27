// data/service/AvatarService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoomCardRepository
import com.ai.stargglechat.data.repository.RoomDialogueHistoryRepository
import com.ai.stargglechat.data.repository.RoomMemberRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 头像服务（对应原 avatar_controller.py 逻辑）
 * 负责上传、保存头像文件并更新对应实体（用户/角色/房间）的头像字段。
 */
class AvatarService(
    private val context: Context,
    private val userInfoRepo: UserInfoRepository,
    private val roleCardRepo: RoleCardRepository,
    private val roomCardRepo: RoomCardRepository,
    private val roomDialogueHistoryRepo: RoomDialogueHistoryRepository,
    private val roomMemberRepo: RoomMemberRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "AvatarService"
    }

    /** 头像存储目录（应用私有目录下的 avatars 文件夹） */
    private val avatarsDir: File by lazy {
        File(context.filesDir, "avatars").also {
            if (!it.exists()) it.mkdirs()
        }
    }

    /**
     * 上传头像并更新对应记录
     * @param avatarUri  内容 URI（如 content://...）
     * @param userIdEnc  加密的用户 ID（可能为空）
     * @param roleId     角色 ID
     * @param roomId     房间 ID
     * @return 上传结果，包含成功标志、文件路径、更新实体列表等
     */
    suspend fun uploadAvatar(
        avatarUri: Uri,
        userId: String?,
        roleId: String?,
        roomId: String?
    ): Result<Map<String, Any?>> {
        return withContext(Dispatchers.IO) {
            try {
                if (userId == null && roleId.isNullOrBlank() && roomId.isNullOrBlank()) {
                    AppLogger.e(TAG, "上传头像参数无效：userIdEnc、roleId、roomId 均为空")
                    return@withContext Result.failure(IllegalArgumentException("用户ID、角色ID和房间ID不能同时为空"))
                }

                // 2. 验证文件是否为图片
                val mimeType = context.contentResolver.getType(avatarUri)
                if (!isImageMimeType(mimeType)) {
                    AppLogger.e(TAG, "文件类型不支持: mimeType=$mimeType")
                    return@withContext Result.failure(IllegalArgumentException("仅支持图片文件上传 (JPEG, PNG, GIF, WEBP, SVG)"))
                }

                // 3. 保存图片到本地 avatars 目录
                val savedFile = saveImageToFile(avatarUri)
                val relativePath = "avatars/${savedFile.name}"    // 相对路径，与后端 /avatars/xxx 对应

                // 4. 根据规则更新对应实体的头像
                val updatedEntities = mutableListOf<String>()
                var updateSuccess = false

                if (!roleId.isNullOrBlank() && userId != null) {
                    // 规则1：roleId 不为空 → 更新角色头像
                    if (updateRoleAvatar(userId, roleId, relativePath)) {
                        updatedEntities.add("角色")
                        updateSuccess = true
                    }
                } else if (!roomId.isNullOrBlank() && userId != null) {
                    // 规则2：roomId 不为空 → 更新房间头像
                    if (updateRoomAvatar(userId, roomId, relativePath)) {
                        updatedEntities.add("房间")
                        updateSuccess = true
                    }
                } else if (userId != null) {
                    // 规则3：否则更新用户头像
                    if (updateUserAvatar(userId, relativePath)) {
                        updatedEntities.add("用户")
                        updateSuccess = true
                    }
                }

                if (!updateSuccess) {
                    AppLogger.e(TAG, "头像文件已保存，但更新数据库失败: relativePath=$relativePath")
                }

                val resultMap = mapOf(
                    "url" to relativePath,
                    "success" to updateSuccess,
                    "updated_entities" to updatedEntities,
                    "file_info" to mapOf(
                        "filename" to savedFile.name,
                        "size" to savedFile.length(),
                        "content_type" to mimeType
                    )
                )

                // 统一转换为驼峰键
                val camelResult = DataTool.toCamelKeys(resultMap) as Map<String, Any?>

                if (updateSuccess) {
                    Result.success(camelResult)
                } else {
                    Result.failure(Exception("文件上传成功，但更新数据库失败"))
                }
            } catch (e: Exception) {
                AppLogger.e(TAG, "头像上传失败", e)
                Result.failure(e)
            }
        }
    }

    // ---------- 头像更新辅助方法 ----------

    private suspend fun updateUserAvatar(userId: String, avatarPath: String): Boolean {
        val existing = userInfoRepo.getByUserId(userId)
        if (existing == null) {
            AppLogger.e(TAG, "更新用户头像失败：用户不存在, userId=$userId")
            return false
        }
        userInfoRepo.updateUser(userId, userName = null, userHeadImg = avatarPath)
        return true
    }

    private suspend fun updateRoleAvatar(userId: String, roleId: String, avatarPath: String): Boolean {
        val role = roleCardRepo.getByRoleId(roleId)
        if (role == null) {
            AppLogger.e(TAG, "更新角色头像失败：角色不存在, roleId=$roleId")
            return false
        }
        if (role.userId != userId) {
            AppLogger.e(TAG, "更新角色头像失败：无权操作, roleId=$roleId, userId=$userId")
            return false
        }
        // 更新角色卡头像
        roleCardRepo.updateRole(role.copy(roleHeadImg = avatarPath))
        // 同步更新所有房间对话历史中的该角色头像
        roomDialogueHistoryRepo.updateRoleHeadImgByRoleId(roleId, avatarPath)
        // 同步更新所有房间成员中的该角色头像
        roomMemberRepo.updateRoleHeadImgByRoleId(roleId, avatarPath)
        return true
    }

    private suspend fun updateRoomAvatar(userId: String, roomId: String, avatarPath: String): Boolean {
        val room = roomCardRepo.getByUserAndRoomId(userId, roomId)
        if (room == null) {
            AppLogger.e(TAG, "更新房间头像失败：房间不存在或无权访问, roomId=$roomId, userId=$userId")
            return false
        }
        roomCardRepo.updateRoom(room.copy(roomHeadImg = avatarPath))
        return true
    }

    // ---------- 文件操作辅助 ----------

    private fun saveImageToFile(uri: Uri): File {
        val extension = getImageExtension(context.contentResolver.getType(uri))
        val filename = "avatar_${snowflakeIdGenerator.nextIdString()}.$extension"
        val destFile = File(avatarsDir, filename)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        } ?: run {
            AppLogger.e(TAG, "无法读取图片文件: uri=$uri")
            throw IllegalStateException("无法读取图片文件")
        }
        return destFile
    }

    private fun isImageMimeType(mime: String?): Boolean {
        if (mime == null) return false
        return mime.startsWith("image/")
    }

    private fun getImageExtension(mime: String?): String {
        return when (mime) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/svg+xml" -> "svg"
            else -> "jpg"
        }
    }
}