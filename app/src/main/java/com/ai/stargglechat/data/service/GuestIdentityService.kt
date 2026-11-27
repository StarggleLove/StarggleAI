package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.repository.UserInfoRepository

/**
 * 访客本地身份：保证每个 localUserId 都有一条 user_info 行。
 *
 * 许多既有逻辑（聊天室初始化、个人中心、模型解析）都假定 user_info 存在，
 * 因此访客身份必须在进入任何内容页之前落库。该操作幂等。
 */
class GuestIdentityService(
    private val userInfoRepo: UserInfoRepository
) {
    suspend fun ensureGuestUser(localUserId: String): UserInfoEntity? {
        if (localUserId.isBlank()) return null
        userInfoRepo.getByUserId(localUserId)?.let { return it }

        val guest = UserInfoEntity(
            userId = localUserId,
            userName = GUEST_NAME,
            userHeadImg = "default-avatar.png",
            loginId = "guest_$localUserId",
            password = "",
            email = "guest_$localUserId@local.invalid"
        )

        val created = userInfoRepo.createUser(guest)
        return if (created.isSuccess) {
            created.getOrNull()
        } else {
            // 并发/重复调用时另一条路径可能已插入，回读一次即可
            userInfoRepo.getByUserId(localUserId)
        }
    }

    companion object {
        const val GUEST_NAME = "旅人"
    }
}
