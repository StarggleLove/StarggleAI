// data/service/RoomRoleSettingsService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoomCardRepository
import com.ai.stargglechat.data.repository.RoomMemberRepository
import kotlinx.coroutines.CancellationException

/**
 * 聊天室成员配置管理
 */
class RoomRoleSettingsService(
    private val roleCardRepository: RoleCardRepository,
    private val roomCardRepository: RoomCardRepository,
    private val roomMemberRepository: RoomMemberRepository
) {

    companion object {
        private const val TAG = "RoomRoleSettingsService"
    }

    /**
     * 获取角色卡列表（支持按名称和用户ID筛选）
     * 对应 Python: POST /getRoleCardList
     */
    suspend fun getRoleCardList(
        roleName: String? = null,
        userId: String? = null
    ): Result<List<RoleCardEntity>> = runCatching {
        val roles = roleCardRepository.getRolesOrdered(
            userId = userId,
            limit = 100
        )

        if (roleName.isNullOrBlank()) {
            roles
        } else {
            roles.filter { it.roleName.contains(roleName, ignoreCase = true) }
        }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取角色卡列表失败: roleName=$roleName, userId=$userId", e)
    }

    /**
     * 获取指定聊天室的角色卡列表
     * 对应 Python: POST /getRoomRoleCardList
     */
    suspend fun getRoomRoleCardList(
        roomId: String,
        userId: String
    ): Result<List<RoleCardEntity>> = runCatching {
        // 验证聊天室是否存在且属于该用户
        val room = roomCardRepository.getByUserAndRoomId(userId, roomId)
            ?: throw NoSuchElementException("聊天室不存在")

        // 获取房间成员
        val members = roomMemberRepository.getMembersByRoom(roomId)
        val roleIds = members.map { it.roleId }

        // 批量获取角色卡
        roleIds.mapNotNull { roleId ->
            roleCardRepository.getByRoleId(roleId)
        }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取聊天室角色卡列表失败: roomId=$roomId, userId=$userId", e)
    }

    /**
     * 保存聊天室角色列表（全量替换）
     * 对应 Python: POST /saveRoomRoles
     */
    suspend fun saveRoomRoles(
        roomId: String,
        userId: String,
        roleIds: List<String>
    ): Result<Boolean> = runCatching {
        // 验证房间所有权
        if (!roomCardRepository.isOwner(userId, roomId)) {
            AppLogger.e(TAG, "无权修改聊天室: roomId=$roomId, userId=$userId")
            throw SecurityException("无权修改该聊天室")
        }

        // 验证所有角色存在，并获取名称/头像
        val rolesInfo = roleIds.map { roleId ->
            val role = roleCardRepository.getByRoleId(roleId)
                ?: throw IllegalArgumentException("角色ID $roleId 不存在")
            role
        }

        // 删除现有成员
        roomMemberRepository.deleteMembersByRoom(roomId)

        // 批量插入新成员
        if (rolesInfo.isNotEmpty()) {
            val members = rolesInfo.map { role ->
                RoomMemberEntity(
                    roomId = roomId,
                    userId = userId,
                    roleId = role.roleId,
                    roleName = role.roleName,
                    roleHeadImg = role.roleHeadImg ?: ""
                )
            }
            roomMemberRepository.addMembers(members)
        }

        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "保存聊天室角色失败: roomId=$roomId, userId=$userId", e)
    }
}