//package com.ai.stargglechat.data.repository
//
//import com.ai.stargglechat.data.local.dao.RoomMemberSceneDataDao
//import com.ai.stargglechat.data.local.entity.RoomMemberSceneDataEntity
//
//class RoomMemberSceneDataRepository(private val dao: RoomMemberSceneDataDao) {
//
//    suspend fun getByPK(sceneId: String, roomId: String, roleId: String): RoomMemberSceneDataEntity? =
//        dao.getByPK(sceneId, roomId, roleId)
//
//    suspend fun getByUserId(userId: String): List<RoomMemberSceneDataEntity> =
//        dao.getByUserId(userId)
//
//    suspend fun getByRoomId(roomId: String): List<RoomMemberSceneDataEntity> =
//        dao.getByRoomId(roomId)
//
//    suspend fun getBySceneId(sceneId: String): List<RoomMemberSceneDataEntity> =
//        dao.getBySceneId(sceneId)
//
//    suspend fun save(entity: RoomMemberSceneDataEntity) =
//        dao.insert(entity)
//
//    suspend fun saveAll(entities: List<RoomMemberSceneDataEntity>) =
//        dao.insertAll(entities)
//
//    suspend fun update(entity: RoomMemberSceneDataEntity) =
//        dao.update(entity)
//
//    suspend fun deleteByPK(sceneId: String, roomId: String, roleId: String): Boolean =
//        dao.deleteByPK(sceneId, roomId, roleId) > 0
//
//    suspend fun deleteByRoomId(roomId: String): Int =
//        dao.deleteByRoomId(roomId)
//
//    suspend fun deleteByRoomAndRole(roomId: String, roleId: String): Boolean =
//        dao.deleteByRoomAndRole(roomId, roleId) > 0
//
//    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int =
//        dao.deleteByRoomAndScene(roomId, sceneId)
//}
