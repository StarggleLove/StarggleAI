// data/service/AdventureSyncService.kt
package com.ai.stargglechat.data.service

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoomCardEntity
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.data.local.entity.adventure.*
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoomCardRepository
import com.ai.stargglechat.data.repository.RoomMemberRepository
import com.ai.stargglechat.data.repository.adventure.*
import org.json.JSONObject

/**
 * 故事冒险云端全量数据同步服务
 * 解析 GET /adventure/getAllRoomInfo 返回的数据并持久化到本地 Room 数据库
 *
 * 对齐 FastAPI: adventure_controller.py -> GET /getAllRoomInfo
 *
 * 注意：HTTP 请求由 ViewModel 层发起，本服务仅负责数据解析和存储
 *
 * @param db 可选注入 RoomDatabase：注入后单房间数据（卡片/成员/冒险六表）在事务内整体写入，
 *           中途失败回滚，不留"旧数据已清、新数据未写"的空房间；为 null 维持逐条写
 */
class AdventureSyncService(
    private val roomCardRepo: RoomCardRepository,
    private val roomMemberRepo: RoomMemberRepository,
    private val roleCardRepo: RoleCardRepository,
    private val roomMapRepo: RoomMapRepository,
    private val roomMapMonsterRepo: RoomMapMonsterRepository,
    private val roomMapItemRepo: RoomMapItemRepository,
    private val roomMapEquipRepo: RoomMapEquipRepository,
    private val roomMapPowerRepo: RoomMapPowerRepository,
    private val roomMapRoleInfoRepo: RoomMapRoleInfoRepository,
    private val db: RoomDatabase? = null
) {
    companion object {
        private const val TAG = "AdventureSyncService"
    }

    data class SyncResult(
        val success: Boolean,
        val roomCount: Int = 0,
        val totalCount: Int = 0,
        val mapCount: Int = 0,
        val monsterCount: Int = 0,
        val itemCount: Int = 0,
        val equipCount: Int = 0,
        val powerCount: Int = 0,
        val roleInfoCount: Int = 0,
        val error: String? = null
    )

    /**
     * 同步所有房间的全量冒险数据到本地数据库
     * @param userId 当前用户ID
     * @param data 云端返回的 data 字段（已解析为 Map），包含 rooms 数组
     * @return 同步结果
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun syncAllRooms(userId: String, data: Map<String, Any?>): SyncResult {
        val rooms = data["rooms"] as? List<Map<String, Any?>>
        if (rooms.isNullOrEmpty()) {
            AppLogger.d(TAG, "同步完成：云端无冒险房间数据")
            return SyncResult(success = true)
        }

        var totalRooms = 0
        var totalMaps = 0
        var totalMonsters = 0
        var totalItems = 0
        var totalEquips = 0
        var totalPowers = 0
        var totalRoleInfos = 0
        var failedRooms = 0

        for (room in rooms) {
            val roomId = room["roomId"] as? String ?: continue
            try {
                // 单房间整体事务写入：中途失败回滚，不留"旧数据已清、新数据未写"的空房间
                val counts = if (db != null) {
                    db.withTransaction { syncOneRoom(roomId, room) }
                } else {
                    syncOneRoom(roomId, room)
                }
                totalRooms++
                totalMaps += counts.maps
                totalMonsters += counts.monsters
                totalItems += counts.items
                totalEquips += counts.equips
                totalPowers += counts.powers
                totalRoleInfos += counts.roleInfos
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failedRooms++
                AppLogger.e(TAG, "同步房间数据失败: room=${room["roomId"]}", e)
            }
        }

        val total = totalMaps + totalMonsters + totalItems + totalEquips + totalPowers + totalRoleInfos
        return SyncResult(
            success = failedRooms == 0,
            roomCount = totalRooms,
            totalCount = total,
            mapCount = totalMaps,
            monsterCount = totalMonsters,
            itemCount = totalItems,
            equipCount = totalEquips,
            powerCount = totalPowers,
            roleInfoCount = totalRoleInfos,
            error = if (failedRooms > 0) "$failedRooms 个房间同步失败" else null
        ).also {
            AppLogger.d(TAG, "同步完成: $it")
        }
    }

    /** 单房间同步的写入行数统计 */
    private data class RoomSyncCounts(
        val maps: Int,
        val monsters: Int,
        val items: Int,
        val equips: Int,
        val powers: Int,
        val roleInfos: Int
    )

    /** 同步单个房间：卡片、成员、清空旧冒险数据、写入六表。由调用方包事务执行。 */
    @Suppress("UNCHECKED_CAST")
    private suspend fun syncOneRoom(roomId: String, room: Map<String, Any?>): RoomSyncCounts {
        // 同步房间卡片
        syncRoomCard(room)

        // 同步房间成员
        syncRoomMembers(roomId, room)

        // 清空该房间旧冒险数据
        clearRoomAdventureData(roomId)

        var maps = 0
        var monsters = 0
        var items = 0
        var equips = 0
        var powers = 0
        var roleInfos = 0

        // 同步地图
        val mapList = room["roomMaps"] as? List<Map<String, Any?>>
        if (!mapList.isNullOrEmpty()) {
            val entities = mapList.mapNotNull { parseRoomMap(it, roomId) }
            if (entities.isNotEmpty()) {
                roomMapRepo.saveAll(entities)
                maps = entities.size
            }
        }

        // 同步怪物
        val monsterList = room["roomMapMonster"] as? List<Map<String, Any?>>
        if (!monsterList.isNullOrEmpty()) {
            val entities = monsterList.mapNotNull { parseRoomMapMonster(it, roomId) }
            if (entities.isNotEmpty()) {
                roomMapMonsterRepo.saveAll(entities)
                monsters = entities.size
            }
        }

        // 同步道具
        val itemList = room["roomMapItem"] as? List<Map<String, Any?>>
        if (!itemList.isNullOrEmpty()) {
            val entities = itemList.mapNotNull { parseRoomMapItem(it, roomId) }
            if (entities.isNotEmpty()) {
                roomMapItemRepo.saveAll(entities)
                items = entities.size
            }
        }

        // 同步装备
        val equipList = room["roomMapEquip"] as? List<Map<String, Any?>>
        if (!equipList.isNullOrEmpty()) {
            val entities = equipList.mapNotNull { parseRoomMapEquip(it, roomId) }
            if (entities.isNotEmpty()) {
                roomMapEquipRepo.saveAll(entities)
                equips = entities.size
            }
        }

        // 同步力量等级
        val powerList = room["roomMapPower"] as? List<Map<String, Any?>>
        if (!powerList.isNullOrEmpty()) {
            val entities = powerList.mapNotNull { parseRoomMapPower(it, roomId) }
            if (entities.isNotEmpty()) {
                roomMapPowerRepo.saveAll(entities)
                powers = entities.size
            }
        }

        // 同步角色信息
        val roleInfoList = room["roomMapRoleInfo"] as? List<Map<String, Any?>>
        if (!roleInfoList.isNullOrEmpty()) {
            val entities = roleInfoList.mapNotNull { parseRoomMapRoleInfo(it, roomId) }
            if (entities.isNotEmpty()) {
                roomMapRoleInfoRepo.saveAll(entities)
                roleInfos = entities.size
            }
        }

        return RoomSyncCounts(maps, monsters, items, equips, powers, roleInfos)
    }

    // ==================== 私有解析方法 ====================

    @Suppress("UNCHECKED_CAST")
    private suspend fun syncRoomCard(room: Map<String, Any?>) {
        val roomCardData = room["roomCard"] as? Map<String, Any?>
        val roomId = room["roomId"] as? String ?: return
        if (roomCardData == null) return

        // 仅存储相对路径，加载时由 ImagePathResolver 拼装完整 URL
        val headImg = roomCardData["roomHeadImg"] as? String
        AppLogger.d(TAG, "syncRoomCard roomId=$roomId, roomHeadImg=$headImg")

        // 尝试更新已有房间卡，不存在则创建
        val existing = roomCardRepo.getByRoomId(roomId)
        if (existing != null) {
            roomCardRepo.updateRoom(
                existing.copy(
                    roomName = roomCardData["roomName"] as? String ?: existing.roomName,
                    roleContent = roomCardData["roleContent"] as? String ?: existing.roleContent,
                    roomHeadImg = headImg ?: existing.roomHeadImg,
                    roomContent = roomCardData["roomContent"] as? String ?: existing.roomContent,
                    roomOpeningLine = roomCardData["roomOpeningLine"] as? String ?: existing.roomOpeningLine,
                    sceneType = roomCardData["sceneType"] as? String ?: existing.sceneType,
                    roomType = "adventure",
                    sceneSummary = roomCardData["sceneSummary"] as? String ?: existing.sceneSummary,
                    specialContentSupplement = roomCardData["specialContentSupplement"] as? String ?: existing.specialContentSupplement,
                    tagList = roomCardData["tagList"] as? String ?: existing.tagList,
                    roomPowerDesc = roomCardData["roomPowerDesc"] as? String ?: existing.roomPowerDesc,
                    userMainSettings = roomCardData["userMainSettings"] as? String ?: existing.userMainSettings,
                    updatedAt = System.currentTimeMillis()
                )
            )
        } else {
            roomCardRepo.createRoom(
                RoomCardEntity(
                    roomId = roomId,
                    userId = roomCardData["userId"] as? String ?: "",
                    roomName = roomCardData["roomName"] as? String ?: "",
                    roleContent = roomCardData["roleContent"] as? String,
                    roomHeadImg = headImg,
                    roomContent = roomCardData["roomContent"] as? String,
                    roomOpeningLine = roomCardData["roomOpeningLine"] as? String,
                    sceneType = roomCardData["sceneType"] as? String ?: "private",
                    roomType = "adventure",
                    sceneSummary = roomCardData["sceneSummary"] as? String,
                    specialContentSupplement = roomCardData["specialContentSupplement"] as? String,
                    tagList = roomCardData["tagList"] as? String,
                    roomPowerDesc = roomCardData["roomPowerDesc"] as? String,
                    userMainSettings = roomCardData["userMainSettings"] as? String
                )
            )
        }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun syncRoomMembers(roomId: String, room: Map<String, Any?>) {
        val members = room["roomMembers"] as? List<Map<String, Any?>>
        if (members.isNullOrEmpty()) return

        // 先删除旧成员
        roomMemberRepo.deleteMembersByRoom(roomId)

        val entities = members.map { member ->
            RoomMemberEntity(
                roleId = member["roleId"] as? String ?: "",
                roomId = roomId,
                roleName = member["roleName"] as? String ?: "",
                roleHeadImg = member["roleHeadImg"] as? String ?: "",
                userId = member["userId"] as? String ?: ""
            )
        }
        roomMemberRepo.addMembers(entities)

        // 同步成员的 role_card 数据到本地 role_card 表
        syncMemberRoleCards(members)
    }

    /**
     * 从 roomMembers 中提取每个成员的 roleCard 并 upsert 到本地 role_card 表
     */
    @Suppress("UNCHECKED_CAST")
    private suspend fun syncMemberRoleCards(members: List<Map<String, Any?>>) {
        for (member in members) {
            val roleCardData = member["roleCard"] as? Map<String, Any?> ?: continue
            val roleId = (roleCardData["roleId"] as? String)
                ?: (roleCardData["role_id"] as? String) ?: continue
            if (roleId.isBlank()) continue

            val entity = RoleCardEntity(
                roleId = roleId,
                userId = (roleCardData["userId"] as? String)
                    ?: (roleCardData["user_id"] as? String) ?: "",
                roleName = (roleCardData["roleName"] as? String)
                    ?: (roleCardData["role_name"] as? String) ?: "",
                roleSex = (roleCardData["roleSex"] as? String)
                    ?: (roleCardData["role_sex"] as? String) ?: "",
                roleAge = (roleCardData["roleAge"] as? String)
                    ?: (roleCardData["role_age"] as? String) ?: "",
                roleHeadImg = (roleCardData["roleHeadImg"] as? String)
                    ?: (roleCardData["role_head_img"] as? String) ?: "",
                roleBackImg = (roleCardData["roleBackImg"] as? String)
                    ?: (roleCardData["role_back_img"] as? String),
                customContent = (roleCardData["customContent"] as? String)
                    ?: (roleCardData["custom_content"] as? String),
                dialogueScene = (roleCardData["dialogueScene"] as? String)
                    ?: (roleCardData["dialogue_scene"] as? String),
                openingLine = (roleCardData["openingLine"] as? String)
                    ?: (roleCardData["opening_line"] as? String),
                userPerception = (roleCardData["userPerception"] as? String)
                    ?: (roleCardData["user_perception"] as? String),
                sceneType = (roleCardData["sceneType"] as? String)
                    ?: (roleCardData["scene_type"] as? String) ?: "public",
                sceneSummary = (roleCardData["sceneSummary"] as? String)
                    ?: (roleCardData["scene_summary"] as? String),
                specialContentSupplement = (roleCardData["specialContentSupplement"] as? String)
                    ?: (roleCardData["special_content_supplement"] as? String),
                voiceType = (roleCardData["voiceType"] as? String)
                    ?: (roleCardData["voice_type"] as? String)
            )
            // insert uses REPLACE strategy → upsert by primary key
            roleCardRepo.createRole(entity)
        }
    }

    suspend fun clearRoomAdventureData(roomId: String) {
        roomMapRepo.deleteByRoomId(roomId)
        roomMapMonsterRepo.deleteByRoomId(roomId)
        roomMapItemRepo.deleteByRoomId(roomId)
        roomMapEquipRepo.deleteByRoomId(roomId)
        roomMapPowerRepo.deleteByRoomId(roomId)
        roomMapRoleInfoRepo.deleteTemplateByRoomId(roomId)
    }

    private val now: Long get() = System.currentTimeMillis()

    private fun parseRoomMap(data: Map<String, Any?>, roomId: String): RoomMapEntity? {
        val mapId = data["mapId"] as? String ?: data["map_id"] as? String ?: return null
        return RoomMapEntity(
            mapId = mapId,
            parentMapId = (data["parentMapId"] ?: data["parent_map_id"]) as? String,
            mapLevel = (data["mapLevel"] as? Number)?.toInt() ?: (data["map_level"] as? Number)?.toInt() ?: 0,
            roomId = roomId,
            sceneId = (data["sceneId"] ?: data["scene_id"]) as? String ?: "",
            mapName = (data["mapName"] ?: data["map_name"]) as? String ?: "",
            mapDesc = (data["mapDesc"] ?: data["map_desc"]) as? String,
            mapScope = (data["mapScope"] ?: data["map_scope"]) as? String,
            mapFirstMessage = (data["mapFirstMessage"] ?: data["map_first_message"]) as? String,
            createdAt = data["createdAt"]?.let { parseTimestamp(it) } ?: now,
            updatedAt = data["updatedAt"]?.let { parseTimestamp(it) } ?: now
        )
    }

    private fun parseRoomMapMonster(data: Map<String, Any?>, roomId: String): RoomMapMonsterEntity? {
        val monsterId = data["monsterId"] as? String ?: data["monster_id"] as? String ?: return null
        return RoomMapMonsterEntity(
            monsterId = monsterId,
            mapId = (data["mapId"] ?: data["map_id"]) as? String ?: "",
            roomId = roomId,
            monsterName = (data["monsterName"] ?: data["monster_name"]) as? String ?: "",
            monsterType = (data["monsterType"] ?: data["monster_type"]) as? String,
            monsterDesc = (data["monsterDesc"] ?: data["monster_desc"]) as? String,
            powerLevel = (data["powerLevel"] as? Number)?.toInt() ?: (data["power_level"] as? Number)?.toInt(),
            dropList = (data["dropList"] ?: data["drop_list"]) as? String,
            createdAt = data["createdAt"]?.let { parseTimestamp(it) } ?: now,
            updatedAt = data["updatedAt"]?.let { parseTimestamp(it) } ?: now
        )
    }

    private fun parseRoomMapItem(data: Map<String, Any?>, roomId: String): RoomMapItemEntity? {
        val itemId = data["itemId"] as? String ?: data["item_id"] as? String ?: return null
        return RoomMapItemEntity(
            itemId = itemId,
            roomId = roomId,
            mapId = (data["mapId"] ?: data["map_id"]) as? String ?: "",
            itemName = (data["itemName"] ?: data["item_name"]) as? String ?: "",
            itemDesc = (data["itemDesc"] ?: data["item_desc"]) as? String,
            acquireType = (data["acquireType"] ?: data["acquire_type"]) as? String,
            createdAt = data["createdAt"]?.let { parseTimestamp(it) } ?: now,
            updatedAt = data["updatedAt"]?.let { parseTimestamp(it) } ?: now
        )
    }

    private fun parseRoomMapEquip(data: Map<String, Any?>, roomId: String): RoomMapEquipEntity? {
        val equipId = data["equipId"] as? String ?: data["equip_id"] as? String ?: return null
        return RoomMapEquipEntity(
            equipId = equipId,
            roomId = roomId,
            mapId = (data["mapId"] ?: data["map_id"]) as? String ?: "",
            equipName = (data["equipName"] ?: data["equip_name"]) as? String ?: "",
            equipDesc = (data["equipDesc"] ?: data["equip_desc"]) as? String,
            acquireType = (data["acquireType"] ?: data["acquire_type"]) as? String,
            createdAt = data["createdAt"]?.let { parseTimestamp(it) } ?: now,
            updatedAt = data["updatedAt"]?.let { parseTimestamp(it) } ?: now
        )
    }

    private fun parseRoomMapPower(data: Map<String, Any?>, roomId: String): RoomMapPowerEntity? {
        val powerId = data["powerId"] as? String ?: data["power_id"] as? String ?: return null
        return RoomMapPowerEntity(
            powerId = powerId,
            roomId = roomId,
            mapId = (data["mapId"] ?: data["map_id"]) as? String ?: "",
            powerLevel = (data["powerLevel"] as? Number)?.toInt() ?: (data["power_level"] as? Number)?.toInt() ?: 1,
            powerName = (data["powerName"] ?: data["power_name"]) as? String ?: "",
            powerDesc = (data["powerDesc"] ?: data["power_desc"]) as? String,
            acquireWay = (data["acquireWay"] ?: data["acquire_way"]) as? String,
            createdAt = data["createdAt"]?.let { parseTimestamp(it) } ?: now,
            updatedAt = data["updatedAt"]?.let { parseTimestamp(it) } ?: now
        )
    }

    /**
     * 解析云端 roomMapRoleInfo 数据为本地实体。
     *
     * 兜底策略：如果某个文本字段的值本身是一个 JSON 对象字符串（如 role_desc 存了完整的
     * PersonaExtractionService LLM 输出），则尝试从中提取真正的字段值。
     * 这种情况发生在云端数据未正确拆分 JSON 字段时。
     */
    private fun parseRoomMapRoleInfo(data: Map<String, Any?>, roomId: String): RoomMapRoleInfoEntity? {
        val roleId = data["roleId"] as? String ?: data["role_id"] as? String ?: return null

        // 解析原始字段值
        val rawRoleDesc = (data["roleDesc"] ?: data["role_desc"]) as? String
        val rawRelationDesc = (data["relationDesc"] ?: data["relation_desc"]) as? String
        val rawCodeName = (data["codeName"] ?: data["code_name"]) as? String
        val rawHomeMapName = (data["homeMapName"] ?: data["home_map_name"]) as? String
        val rawIdentity = data["identity"] as? String
        val rawSecretPlan = (data["secretPlan"] ?: data["secret_plan"]) as? String
        val rawMartialArt = (data["martialArt"] ?: data["martial_art"]) as? String
        val rawRoleDisposition = (data["roleDisposition"] ?: data["role_disposition"]) as? String
        val rawRoleTags = (data["roleTags"] ?: data["role_tags"]) as? String

        // 检测并解包：如果某个字段的值是 JSON 对象字符串，尝试从中提取真实值
        // 优先检查 roleDesc，因为 PersonaExtractionService 的 LLM 输出最常出现在此字段
        val unpacked = if (rawRoleDesc != null && rawRoleDesc.trimStart().startsWith("{") &&
            (rawRoleDesc.contains("\"role_desc\"") || rawRoleDesc.contains("\"roleDesc\""))) {
            unpackJsonRoleInfo(rawRoleDesc)
        } else null

        return RoomMapRoleInfoEntity(
            roleId = roleId,
            roomId = roomId,
            sceneId = "",  // 云端数据始终作为 room 级模板，不绑定具体 scene
            roleName = (data["roleName"] ?: data["role_name"]) as? String ?: "",
            // 优先使用解包后的值，其次用原始值
            roleDesc = unpacked?.roleDesc ?: rawRoleDesc,
            powerDesc = unpacked?.powerDesc
                ?: (data["powerDesc"] as? String)
                ?: (data["power_desc"] as? String),
            itemList = unpacked?.itemList ?: ((data["itemList"] ?: data["item_list"]) as? String),
            equipList = unpacked?.equipList ?: ((data["equipList"] ?: data["equip_list"]) as? String),
            roleStatus = unpacked?.roleStatus ?: ((data["roleStatus"] ?: data["role_status"]) as? String),
            nowMapId = unpacked?.nowMapId ?: ((data["nowMapId"] ?: data["now_map_id"]) as? String),
            homeMapName = unpacked?.homeMapName ?: rawHomeMapName,
            identity = unpacked?.identity ?: rawIdentity,
            relationDesc = unpacked?.relationDesc ?: rawRelationDesc,
            codeName = unpacked?.codeName ?: rawCodeName,
            secretPlan = unpacked?.secretPlan ?: rawSecretPlan,
            martialArt = unpacked?.martialArt ?: rawMartialArt,
            roleDisposition = unpacked?.roleDisposition ?: rawRoleDisposition,
            roleTags = unpacked?.roleTags ?: rawRoleTags,
            createdAt = data["createdAt"]?.let { parseTimestamp(it) } ?: now,
            updatedAt = data["updatedAt"]?.let { parseTimestamp(it) } ?: now
        )
    }

    /**
     * 尝试将 JSON 字符串解包为字段值。
     * 用于清理那些被错误存储为 JSON 字符串而非独立字段的云端数据。
     *
     * 例如，roleDesc 字段可能存的是：
     * {"role_desc":"蛇姐是...","relation_desc":"与用户...","code_name":"蛇姐",...}
     * 而不是纯文本 "蛇姐是..."。
     */
    private fun unpackJsonRoleInfo(jsonStr: String): UnpackedRoleInfo? {
        return try {
            val json = JSONObject(jsonStr)
            UnpackedRoleInfo(
                roleDesc = json.optString("role_desc", "").takeIf { it.isNotBlank() }
                    ?: json.optString("roleDesc", "").takeIf { it.isNotBlank() },
                relationDesc = json.optString("relation_desc", "").takeIf { it.isNotBlank() }
                    ?: json.optString("relationDesc", "").takeIf { it.isNotBlank() },
                codeName = json.optString("code_name", "").takeIf { it.isNotBlank() }
                    ?: json.optString("codeName", "").takeIf { it.isNotBlank() },
                homeMapName = json.optString("home_map_name", "").takeIf { it.isNotBlank() }
                    ?: json.optString("homeMapName", "").takeIf { it.isNotBlank() },
                identity = json.optString("identity", "").takeIf { it.isNotBlank() },
                powerDesc = json.optString("power_desc", "").takeIf { it.isNotBlank() }
                    ?: json.optString("powerDesc", "").takeIf { it.isNotBlank() },
                secretPlan = json.optString("secret_plan", "").takeIf { it.isNotBlank() }
                    ?: json.optString("secretPlan", "").takeIf { it.isNotBlank() },
                martialArt = json.optString("martial_art", "").takeIf { it.isNotBlank() }
                    ?: json.optString("martialArt", "").takeIf { it.isNotBlank() },
                roleDisposition = json.optString("role_disposition", "").takeIf { it.isNotBlank() }
                    ?: json.optString("roleDisposition", "").takeIf { it.isNotBlank() },
                roleTags = json.optString("role_tags", "").takeIf { it.isNotBlank() }
                    ?: json.optString("roleTags", "").takeIf { it.isNotBlank() },
                itemList = json.optString("item_list", "").takeIf { it.isNotBlank() }
                    ?: json.optString("itemList", "").takeIf { it.isNotBlank() },
                equipList = json.optString("equip_list", "").takeIf { it.isNotBlank() }
                    ?: json.optString("equipList", "").takeIf { it.isNotBlank() },
                roleStatus = json.optString("role_status", "").takeIf { it.isNotBlank() }
                    ?: json.optString("roleStatus", "").takeIf { it.isNotBlank() },
                nowMapId = json.optString("now_map_id", "").takeIf { it.isNotBlank() }
                    ?: json.optString("nowMapId", "").takeIf { it.isNotBlank() }
            )
        } catch (_: Exception) {
            AppLogger.d(TAG, "unpackJsonRoleInfo: JSON 解析失败，保持原始值")
            null
        }
    }

    /** 从 JSON 字符串中解包出的字段值 */
    private data class UnpackedRoleInfo(
        val roleDesc: String? = null,
        val relationDesc: String? = null,
        val codeName: String? = null,
        val homeMapName: String? = null,
        val identity: String? = null,
        val powerDesc: String? = null,
        val secretPlan: String? = null,
        val martialArt: String? = null,
        val roleDisposition: String? = null,
        val roleTags: String? = null,
        val itemList: String? = null,
        val equipList: String? = null,
        val roleStatus: String? = null,
        val nowMapId: String? = null
    )

    private fun parseTimestamp(value: Any): Long = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull() ?: now
        else -> now
    }
}
