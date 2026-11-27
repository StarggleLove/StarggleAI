package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.adventure.RoomMapRoleInfoDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleInfoEntity

class RoomMapRoleInfoRepository(private val dao: RoomMapRoleInfoDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(roleId: String) = dao.getById(roleId)

    suspend fun getAll(
        roomId: String? = null,
        sceneId: String? = null,
        roleName: String? = null,
        nowMapId: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapRoleInfoEntity> = dao.getAll(roomId, sceneId, roleName, nowMapId, limit, offset)

    suspend fun getByRoomId(roomId: String): List<RoomMapRoleInfoEntity> = dao.getByRoomId(roomId)

    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMapRoleInfoEntity> =
        dao.getByRoomAndScene(roomId, sceneId)

    suspend fun create(entity: RoomMapRoleInfoEntity): RoomMapRoleInfoEntity {
        val final = if (entity.roleId.isBlank()) entity.copy(roleId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun save(entity: RoomMapRoleInfoEntity) = dao.insert(entity)

    suspend fun saveAll(entities: List<RoomMapRoleInfoEntity>) = dao.insertAll(entities)

    suspend fun update(entity: RoomMapRoleInfoEntity) = dao.update(entity)

    suspend fun deleteById(roleId: String): Boolean = dao.deleteById(roleId) > 0

    suspend fun deleteByRoleRoomScene(roleId: String, roomId: String, sceneId: String): Int =
        dao.deleteByRoleRoomScene(roleId, roomId, sceneId)

    suspend fun deleteByRoomId(roomId: String): Int = dao.deleteByRoomId(roomId)

    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)

    suspend fun deleteTemplateByRoomId(roomId: String): Int =
        dao.deleteTemplateByRoomId(roomId)

    /** scene 优先 + 模板回退查询 */
    suspend fun getByRoomAndSceneWithFallback(roomId: String, sceneId: String): List<RoomMapRoleInfoEntity> =
        dao.getByRoomAndSceneWithFallback(roomId, sceneId)

    suspend fun count(roomId: String? = null): Int = dao.count(roomId)

    suspend fun searchByKeyword(
        roomId: String, sceneId: String, keyword: String, limit: Int = 20
    ): List<RoomMapRoleInfoEntity> = dao.searchByKeyword(roomId, sceneId, keyword, limit)

    suspend fun searchByMapAndPower(
        roomId: String, sceneId: String,
        homeMapName: String?, powerKeyword: String?,
        limit: Int = 20
    ): List<RoomMapRoleInfoEntity> = dao.searchByMapAndPower(roomId, sceneId, homeMapName, powerKeyword, limit)

    suspend fun getUnintroducedNpcsByMap(
        roomId: String, sceneId: String, mapName: String, limit: Int = 5
    ): List<RoomMapRoleInfoEntity> = dao.getUnintroducedNpcsByMap(roomId, sceneId, mapName, limit)

    suspend fun getAppearedNpcsExcluding(
        roomId: String, sceneId: String,
        excludeRoleIds: List<String>,
        limit: Int = 20
    ): List<RoomMapRoleInfoEntity> = dao.getAppearedNpcsExcluding(
        roomId, sceneId,
        excludeRoleIds.ifEmpty { listOf("") },
        limit
    )
}
