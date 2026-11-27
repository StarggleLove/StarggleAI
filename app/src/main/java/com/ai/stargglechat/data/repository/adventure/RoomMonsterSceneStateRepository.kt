package com.ai.stargglechat.data.repository.adventure

import com.ai.stargglechat.data.local.dao.adventure.RoomMonsterSceneStateDao
import com.ai.stargglechat.data.local.entity.adventure.RoomMonsterSceneStateEntity

class RoomMonsterSceneStateRepository(private val dao: RoomMonsterSceneStateDao) {

    suspend fun getByMonsterAndScene(monsterId: String, roomId: String, sceneId: String): RoomMonsterSceneStateEntity? =
        dao.getByMonsterAndScene(monsterId, roomId, sceneId)

    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMonsterSceneStateEntity> =
        dao.getByRoomAndScene(roomId, sceneId)

    suspend fun save(entity: RoomMonsterSceneStateEntity) = dao.insert(entity)

    suspend fun update(entity: RoomMonsterSceneStateEntity) = dao.update(entity)

    suspend fun deleteByPK(monsterId: String, roomId: String, sceneId: String): Int =
        dao.deleteByPK(monsterId, roomId, sceneId)

    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
        dao.deleteByRoomAndScene(roomId, sceneId)

    suspend fun deleteByRoomId(roomId: String): Int =
        dao.deleteByRoomId(roomId)
}
