// data/repository/RoomMemberRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.RoomMemberDao
import com.ai.stargglechat.data.local.entity.RoomMemberEntity

class RoomMemberRepository(private val dao: RoomMemberDao) {

    suspend fun getMembersByRoom(roomId: String): List<RoomMemberEntity> =
        dao.getByRoomId(roomId)

    suspend fun getMemberByRoomAndRole(roomId: String, roleId: String): RoomMemberEntity? =
        dao.getByRoomAndRole(roomId, roleId)

    suspend fun addMember(member: RoomMemberEntity) = dao.insert(member)

    suspend fun addMembers(members: List<RoomMemberEntity>) = dao.insertAll(members)

    suspend fun updateMember(member: RoomMemberEntity) = dao.update(member)

    suspend fun updateMemberInfo(
        roomId: String,
        roleId: String,
        roleName: String,
        roleHeadImg: String
    ): Boolean = dao.updateMemberInfo(roomId, roleId, roleName, roleHeadImg) > 0

    suspend fun deleteMember(roomId: String, roleId: String): Boolean =
        dao.deleteMember(roomId, roleId) > 0

    suspend fun deleteMembersByRoom(roomId: String): Int = dao.deleteByRoom(roomId)

    suspend fun countMembersByRoom(roomId: String): Int = dao.countByRoom(roomId)

    suspend fun updateRoleHeadImgByRoleId(roleId: String, newHeadImg: String): Int =
        dao.updateRoleHeadImgByRoleId(roleId, newHeadImg)

    suspend fun updateRoleNameByRoleId(roleId: String, newName: String): Int =
        dao.updateRoleNameByRoleId(roleId, newName)
}