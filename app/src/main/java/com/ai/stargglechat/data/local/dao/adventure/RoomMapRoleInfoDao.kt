package com.ai.stargglechat.data.local.dao.adventure

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleInfoEntity

@Dao
interface RoomMapRoleInfoDao {

    @Query("SELECT * FROM room_map_role_info WHERE role_id = :roleId")
    suspend fun getById(roleId: String): RoomMapRoleInfoEntity?

    @Query("""
        SELECT * FROM room_map_role_info
        WHERE (:roomId IS NULL OR room_id = :roomId)
          AND (:sceneId IS NULL OR scene_id = :sceneId)
          AND (:roleName IS NULL OR role_name LIKE '%' || :roleName || '%')
          AND (:nowMapId IS NULL OR now_map_id = :nowMapId)
        ORDER BY role_name ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAll(
        roomId: String? = null,
        sceneId: String? = null,
        roleName: String? = null,
        nowMapId: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomMapRoleInfoEntity>

    @Query("SELECT * FROM room_map_role_info WHERE room_id = :roomId")
    suspend fun getByRoomId(roomId: String): List<RoomMapRoleInfoEntity>

    @Query("SELECT * FROM room_map_role_info WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun getByRoomAndScene(roomId: String, sceneId: String): List<RoomMapRoleInfoEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: RoomMapRoleInfoEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<RoomMapRoleInfoEntity>)

    @Update
    suspend fun update(entity: RoomMapRoleInfoEntity)

    @Query("DELETE FROM room_map_role_info WHERE role_id = :roleId")
    suspend fun deleteById(roleId: String): Int

    /** 按复合主键 (roleId, roomId, sceneId) 精确定位删除，避免误删同 roleId 的模板行/其他场景行 */
    @Query("DELETE FROM room_map_role_info WHERE role_id = :roleId AND room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoleRoomScene(roleId: String, roomId: String, sceneId: String): Int

    @Query("DELETE FROM room_map_role_info WHERE room_id = :roomId")
    suspend fun deleteByRoomId(roomId: String): Int

    @Query("DELETE FROM room_map_role_info WHERE room_id = :roomId AND scene_id = :sceneId")
    suspend fun deleteByRoomAndScene(roomId: String, sceneId: String): Int

    /** 只删除模板行（scene_id为空），保留场景特定数据 */
    @Query("DELETE FROM room_map_role_info WHERE room_id = :roomId AND scene_id = ''")
    suspend fun deleteTemplateByRoomId(roomId: String): Int

    /**
     * scene 优先 + 模板回退查询。
     * 先取 scene 特定数据，若某 role_id 在 scene 层不存在则从模板层（scene_id=''）补齐。
     */
    @Query("""
        SELECT * FROM room_map_role_info WHERE room_id = :roomId AND scene_id = :sceneId
        UNION
        SELECT * FROM room_map_role_info WHERE room_id = :roomId AND scene_id = ''
          AND role_id NOT IN (
              SELECT role_id FROM room_map_role_info WHERE room_id = :roomId AND scene_id = :sceneId
          )
        ORDER BY role_name ASC
    """)
    suspend fun getByRoomAndSceneWithFallback(roomId: String, sceneId: String): List<RoomMapRoleInfoEntity>

    @Query("SELECT COUNT(*) FROM room_map_role_info WHERE (:roomId IS NULL OR room_id = :roomId)")
    suspend fun count(roomId: String? = null): Int

    /** 按关键词模糊搜索NPC：匹配 roleName / codeName / identity / roleDesc */
    @Query("""
        SELECT * FROM room_map_role_info
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND (role_name LIKE '%' || :keyword || '%'
               OR code_name LIKE '%' || :keyword || '%'
               OR identity LIKE '%' || :keyword || '%'
               OR role_desc LIKE '%' || :keyword || '%')
        ORDER BY role_name ASC
        LIMIT :limit
    """)
    suspend fun searchByKeyword(
        roomId: String, sceneId: String, keyword: String, limit: Int = 20
    ): List<RoomMapRoleInfoEntity>

    /** 按常驻地图 + 实力关键词筛选NPC */
    @Query("""
        SELECT * FROM room_map_role_info
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND (:homeMapName IS NULL OR home_map_name LIKE '%' || :homeMapName || '%')
          AND (:powerKeyword IS NULL OR power_desc LIKE '%' || :powerKeyword || '%')
        ORDER BY role_name ASC
        LIMIT :limit
    """)
    suspend fun searchByMapAndPower(
        roomId: String, sceneId: String,
        homeMapName: String?, powerKeyword: String?,
        limit: Int = 20
    ): List<RoomMapRoleInfoEntity>

    /** 按当前地图模糊匹配常驻地图，随机获取尚未与用户交互（relation_memory 为空）的存活 NPC */
    @Query("""
        SELECT * FROM room_map_role_info
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND (home_map_name LIKE '%' || :mapName || '%' OR :mapName LIKE '%' || home_map_name || '%')
          AND (relation_memory IS NULL OR relation_memory = '')
          AND (role_status IS NULL OR (role_status NOT LIKE '%死%' AND role_status NOT LIKE '%亡%' AND role_status NOT LIKE '%濒%'))
        ORDER BY random()
        LIMIT :limit
    """)
    suspend fun getUnintroducedNpcsByMap(
        roomId: String, sceneId: String, mapName: String, limit: Int = 5
    ): List<RoomMapRoleInfoEntity>

    /** 获取已登场（有交互记忆）的存活 NPC，排除指定 roleId，随机排序 */
    @Query("""
        SELECT * FROM room_map_role_info
        WHERE room_id = :roomId AND scene_id = :sceneId
          AND (relation_memory IS NOT NULL AND relation_memory != '')
          AND (role_status IS NULL OR (role_status NOT LIKE '%死%' AND role_status NOT LIKE '%亡%' AND role_status NOT LIKE '%濒%'))
          AND role_id NOT IN (:excludeRoleIds)
        ORDER BY random()
        LIMIT :limit
    """)
    suspend fun getAppearedNpcsExcluding(
        roomId: String, sceneId: String,
        excludeRoleIds: List<String>,
        limit: Int = 20
    ): List<RoomMapRoleInfoEntity>
}
