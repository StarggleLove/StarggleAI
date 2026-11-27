// data/service/RoomAdventureService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.data.local.entity.adventure.*
import com.ai.stargglechat.data.repository.RoomMemberRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.adventure.*
import com.ai.stargglechat.embedding.VectorCodec
import com.ai.stargglechat.network.service.RoomAdventureCallService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray

/**
 * 群聊冒险模式本地数据服务
 * 封装所有冒险相关实体的 CRUD 操作，对齐 FastAPI adventure services
 */
class RoomAdventureService(
    private val roomMapRepo: RoomMapRepository,
    private val roomMapRoleInfoRepo: RoomMapRoleInfoRepository,
    private val roomMapRoleMemoryRepo: RoomMapRoleMemoryRepository,
    private val roomRagIndexRepo: RoomRagIndexRepository,
    private val entityEventMemoryRepo: EntityEventMemoryRepository,
    private val foreshadowingRepo: ForeshadowingRepository,
    private val roomRoleTaskRepo: RoomRoleTaskRepository,
    private val roomMemberRepo: RoomMemberRepository,
    private val roomAdventureSnapshotRepo: RoomAdventureSnapshotRepository,
    private val roleCardRepo: RoleCardRepository,
    // 角色/势力独立谋划仓库（可空，未初始化时降级：回合快照不捕获/不恢复 actor_schemes，
    // 与 AdventureAgentService 对 actorSchemeRepo 的「可空降级」口径一致）
    private val actorSchemeRepo: com.ai.stargglechat.data.repository.adventure.ActorSchemeRepository? = null,
    // 完整副本仓库（可空，降级口径同上：回合快照不捕获/不恢复副本推进态）
    private val dungeonRepo: com.ai.stargglechat.data.repository.adventure.DungeonRepository? = null,
    // 金手指仓库（可空，降级口径同上：回合快照不捕获/不恢复金手指推进态）
    private val goldenFingerRepo: com.ai.stargglechat.data.repository.adventure.GoldenFingerRepository? = null,
    // 全书大纲仓库（可空，降级口径同上：回合快照不捕获/不恢复大纲推进态）
    private val worldOutlineRepo: com.ai.stargglechat.data.repository.adventure.WorldOutlineRepository? = null
) {
    // PlayerStateCache 引用，由 AdventureAgentService 在每次对话轮次中注入
    // 用于替代 room_user_adventure + room_user_asset 两张已废弃的表
    @Volatile
    var playerCache: PlayerStateCache? = null

    /**
     * room_map_role_info 异步写入通道（Actor 模式）。
     *
     * 由外部 ViewModel 在 init 中创建并注入，绑定 ViewModel 的 CoroutineScope。
     * 注入后所有 room_map_role_info 的 update/insertAll/delete 均走通道，
     * 确保单消费者顺序写入、去重合并、失败隔离。
     *
     * 未注入时降级为同步写入（向后兼容）。
     */
    @Volatile
    var roleInfoUpdateChannel: RoomMapRoleInfoUpdateChannel? = null
    companion object {
        private const val TAG = "RoomAdventureService"
        /** 场景层 parentMapId 追溯的最大深度，防止异常深链导致的过多 DB 查询 */
        private const val MAX_PARENT_TRACE_DEPTH = 20
        /**
         * 场景 NPC 完整摘要展示的活跃 Top-N。
         * buildSceneNpcSummary 用它限制完整摘要数量，buildAppearedNpcList 用它作为"已展示"排除集，
         * 两者必须一致，否则活跃度在 (N, buildAppearedNpcList.maxCount] 之间的 NPC 会两端都不展示。
         */
        private const val SCENE_SUMMARY_TOP_N = 5

        /**
         * 选择「当前场景NPC设定列表」的展示集（纯函数，供测试）：
         * - 有交互记忆（topActiveRoleIds 非空）：按活跃 Top-N roleId 过滤，保持入参原序（现行为）；
         * - 无交互记忆：默认返回空（未登场预设 NPC 不得混入「当前场景NPC」节，渐进引入归
         *   buildUnintroducedNpcSummary）；includeWithoutMemory=true 时按 roleName 字母序
         *   回退取 Top-N——首轮/重回首轮兜底：开场白 NPC 已注册但 room_map_role_memory 必空，
         *   交互门控会把该节整节清空（2026-09-12 首轮主LLM/导演拿不到场景NPC的根因）。
         */
        fun selectSceneSummaryNpcs(
            sceneNpcs: List<RoomMapRoleInfoEntity>,
            topActiveRoleIds: Set<String>,
            topN: Int,
            includeWithoutMemory: Boolean
        ): List<RoomMapRoleInfoEntity> {
            return if (topActiveRoleIds.isEmpty()) {
                if (!includeWithoutMemory) emptyList()
                else sceneNpcs.sortedBy { it.roleName }.take(topN)
            } else {
                sceneNpcs.filter { it.roleId in topActiveRoleIds }
            }
        }
    }

    // ==================== 地图 ====================

    suspend fun getMapById(mapId: String): RoomMapEntity? = roomMapRepo.getById(mapId)

    suspend fun getMapsByRoomId(roomId: String): List<RoomMapEntity> = roomMapRepo.getByRoomId(roomId)

    suspend fun getMapsByRoomAndScene(roomId: String, sceneId: String): List<RoomMapEntity> =
        roomMapRepo.getByRoomAndScene(roomId, sceneId)

    suspend fun getSubMaps(parentMapId: String): List<RoomMapEntity> = roomMapRepo.getByParentMapId(parentMapId)

    suspend fun getMapsByLevel(roomId: String, level: Int): List<RoomMapEntity> =
        roomMapRepo.getAll(roomId = roomId, mapLevel = level)

    suspend fun createMap(entity: RoomMapEntity): Result<RoomMapEntity> = runCatching {
        roomMapRepo.create(entity)
    }.onFailure { e -> AppLogger.e(TAG, "创建地图失败", e) }

    suspend fun updateMap(entity: RoomMapEntity) = roomMapRepo.update(entity)

    suspend fun deleteMap(mapId: String): Boolean = roomMapRepo.deleteById(mapId)

    suspend fun deleteMapsByRoomAndScene(roomId: String, sceneId: String): Int =
        roomMapRepo.deleteByRoomAndScene(roomId, sceneId)

    /**
     * 从模板层（sceneId=""）复制地图数据到场景层（sceneId=sceneId）。
     *
     * 幂等：场景已有地图记录时跳过。
     * 复制时重新生成 mapId，并将 parentMapId 重定向到新 ID。
     * 与 [copyTemplateNpcsToScene] 的模板→场景复制模式对称。
     */
    suspend fun copyTemplateMapsToScene(roomId: String, sceneId: String) {
        try {
            // 幂等检查
            val existing = roomMapRepo.getByRoomAndScene(roomId, sceneId)
            if (existing.isNotEmpty()) {
                AppLogger.d(TAG, "场景层地图已存在，跳过模板复制: sceneId=$sceneId")
                return
            }
            // 查询模板层地图
            val templateMaps = roomMapRepo.getByRoomAndScene(roomId, "")
            if (templateMaps.isEmpty()) {
                AppLogger.d(TAG, "模板层无地图数据，跳过复制")
                return
            }
            // 生成新旧 mapId 映射
            val idMapping = mutableMapOf<String, String>()
            templateMaps.forEach { idMapping[it.mapId] = roomMapRepo.create(RoomMapEntity(mapId = "", roomId = roomId, mapName = "_temp")).mapId }
            // 创建场景副本，重定向 parentMapId
            val now = System.currentTimeMillis()
            val sceneMaps = templateMaps.map { template ->
                template.copy(
                    mapId = idMapping[template.mapId]!!,
                    parentMapId = template.parentMapId?.let { idMapping[it] },
                    sceneId = sceneId,
                    createdAt = now,
                    updatedAt = now
                )
            }
            roomMapRepo.saveAll(sceneMaps)
            AppLogger.d(TAG, "模板层地图已复制到场景层: ${sceneMaps.size} 个, sceneId=$sceneId")
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "复制模板层地图到场景层失败: ${e.message}")
        }
    }

    // ==================== 角色状态 ====================

    suspend fun getRoleInfoById(roleId: String): RoomMapRoleInfoEntity? = roomMapRoleInfoRepo.getById(roleId)

    suspend fun getRoleInfosByRoomId(roomId: String): List<RoomMapRoleInfoEntity> = roomMapRoleInfoRepo.getByRoomId(roomId)

    suspend fun getRoleInfosByRoomAndScene(roomId: String, sceneId: String): List<RoomMapRoleInfoEntity> =
        roomMapRoleInfoRepo.getByRoomAndSceneWithFallback(roomId, sceneId)

    /** 异步创建角色信息（需立即获取生成的 roleId 时使用，同步执行） */
    suspend fun createRoleInfo(entity: RoomMapRoleInfoEntity): Result<RoomMapRoleInfoEntity> = runCatching {
        roomMapRoleInfoRepo.create(entity)
    }.onFailure { e -> AppLogger.e(TAG, "创建角色信息失败", e) }

    /**
     * 异步更新角色信息（fire-and-forget，走 channel 字段级去重合并）。
     *
     * @param entity 要更新的完整 entity 快照
     * @param updatedFields 本次变更的字段名集合：
     *   - null = 整体替换（用于首次创建、seed 骨架写入等场景）
     *   - 非空 = 仅合并指定字段到 pending entity，其他字段保留前序更新的值，
     *     防止同一 NPC 的多字段 update（如 update_relation + update_identity）互相覆盖
     */
    fun updateRoleInfoAsync(entity: RoomMapRoleInfoEntity, updatedFields: Set<String>? = null) {
        val ch = roleInfoUpdateChannel
        if (ch != null) {
            ch.update(entity, updatedFields)
        } else {
            runBlocking { roomMapRoleInfoRepo.update(entity) }
        }
    }

    /** 同步更新角色信息（向后兼容，需要立即落盘时使用） */
    suspend fun updateRoleInfo(entity: RoomMapRoleInfoEntity) = roomMapRoleInfoRepo.update(entity)

    /** 异步删除角色信息 */
    fun deleteRoleInfoAsync(roleId: String, roomId: String, sceneId: String) {
        roleInfoUpdateChannel?.delete(roleId, roomId, sceneId)
            ?: runBlocking { roomMapRoleInfoRepo.deleteById(roleId) }
    }

    /** 同步删除角色信息（向后兼容） */
    suspend fun deleteRoleInfo(roleId: String): Boolean = roomMapRoleInfoRepo.deleteById(roleId)

    /** 异步批量插入角色信息（种子、对账等批量场景） */
    fun insertRoleInfosAsync(entities: List<RoomMapRoleInfoEntity>) {
        if (entities.isEmpty()) return
        roleInfoUpdateChannel?.insertAll(entities)
            ?: runBlocking { roomMapRoleInfoRepo.saveAll(entities) }
    }

    /** 异步删除场景级角色数据 */
    fun deleteRoleInfosByRoomAndSceneAsync(roomId: String, sceneId: String) {
        roleInfoUpdateChannel?.deleteAll(roomId, sceneId)
            ?: runBlocking { roomMapRoleInfoRepo.deleteByRoomAndScene(roomId, sceneId) }
    }

    /**
     * 等待所有 pending 的 room_map_role_info 异步写入落盘。
     * 在构建 system prompt 或 player snapshot 前调用，确保读到最新数据。
     */
    suspend fun flushRoleInfoUpdates() {
        roleInfoUpdateChannel?.flush()
    }

    // ==================== NPC 交互记忆 ====================

    /**
     * 持久化单条 NPC 交互记忆。
     * 同一 (roleId, historyId) 已存在记录时先删除再插入（幂等）。
     */
    suspend fun persistRoleMemory(
        roleId: String,
        roleName: String,
        roomId: String,
        sceneId: String,
        historyId: Int,
        relationMemory: String
    ) {
        try {
            // 幂等：已存在则删除旧记录
            roomMapRoleMemoryRepo.deleteByRoleIdAndHistoryId(roleId, historyId)
            val entity = RoomMapRoleMemoryEntity(
                roleMemoryId = "",
                roleId = roleId,
                roleName = roleName,
                roomId = roomId,
                sceneId = sceneId,
                historyId = historyId,
                relationMemory = relationMemory
            )
            roomMapRoleMemoryRepo.create(entity)
            AppLogger.d(TAG, "NPC记忆已持久化: $roleName, historyId=$historyId, len=${relationMemory.length}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "持久化NPC记忆失败: $roleName, ${e.message}")
        }
    }

    /**
     * 按 historyIds 加载 NPC 交互记忆，格式化为 system prompt 可注入文本。
     * 由 [AdventureAgentService] 在 Phase 4 调用，传入滑动窗口选中的 historyIds。
     */
    suspend fun loadNpcMemoriesForPrompt(historyIds: List<Int>): String {
        if (historyIds.isEmpty()) return ""
        val memories = try {
            roomMapRoleMemoryRepo.getByHistoryIds(historyIds)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "加载NPC记忆失败: ${e.message}")
            return ""
        }
        if (memories.isEmpty()) return ""
        return buildString {
            append("## NPC过往交互记忆[P2]\n")
            append("以下是此前剧情中 NPC 与用户的交互记忆，基于此保持角色行为和关系的连续性：\n")
            memories.forEach { m ->
                append("- 「${m.roleName}」${m.relationMemory}\n")
            }
        }
    }

    // ==================== 用户冒险状态（已迁移至 PlayerStateCache） ====================

    /**
     * 已废弃：使用 [initPlayerStateFromSnapshot] 替代。
     * 保留方法签名以兼容旧调用方，但不再写入数据库。
     */
    @Deprecated("Use initPlayerStateFromSnapshot instead", ReplaceWith("initPlayerStateFromSnapshot(roomId, latestSnapshot)"))
    suspend fun initUserAdventureIfNeeded(
        userId: String,
        roomId: String,
        sceneId: String
    ): PlayerStateCache? {
        return initPlayerStateFromSnapshot(roomId, null)
    }

    /**
     * 从 playerSnapshot 文本初始化 PlayerStateCache（内存缓存）。
     *
     * 用于替代 initUserAdventureIfNeeded 的数据库写入路径。
     * snapshot 为空时使用默认值初始化（首轮场景）。
     */
    suspend fun initPlayerStateFromSnapshot(
        roomId: String,
        latestSnapshot: String?
    ): PlayerStateCache {
        val cache = PlayerStateCache()
        if (!latestSnapshot.isNullOrBlank()) {
            cache.loadFromSnapshot(latestSnapshot)
            // nowMapName → nowMapId 转换
            // 支持三种格式：单名 "渔村"、层级名 "幽暗森林-渔村"、深层 "大陆-王国-酒馆"
            val mapName = cache.nowMapName
            if (mapName != null && cache.nowMapId == null) {
                val maps = try { roomMapRepo.getByRoomId(roomId) } catch (_: Exception) { emptyList() }
                // 1. 精确单名匹配（向后兼容旧快照）
                cache.nowMapId = maps.find { it.mapName == mapName }?.mapId
                // 2. 层级格式：取最后一段（叶子名）匹配
                if (cache.nowMapId == null && mapName.contains('-')) {
                    val leafName = mapName.substringAfterLast('-').trim()
                    cache.nowMapId = maps.find {
                        it.mapName.equals(leafName, ignoreCase = true)
                    }?.mapId
                }
                // 3. 最终回退：双向模糊匹配
                if (cache.nowMapId == null) {
                    cache.nowMapId = maps.find { m ->
                        m.mapName.contains(mapName, ignoreCase = true) ||
                        mapName.contains(m.mapName, ignoreCase = true)
                    }?.mapId
                }
            }
        } else {
            val firstMap = try { roomMapRepo.getByRoomId(roomId).firstOrNull() } catch (_: Exception) { null }
            cache.nowMapId = firstMap?.mapId
            cache.nowMapName = firstMap?.mapName
            cache.healthStatus = "健康"
            cache.powerDescription = null
            cache.wealthDescription = "0"
        }
        this.playerCache = cache
        AppLogger.d(TAG, "玩家状态缓存已初始化: assets=${cache.assets.size}, map=${cache.nowMapName}, health=${cache.healthStatus}")
        return cache
    }

    // ==================== 用户资产（已迁移至 PlayerStateCache） ====================

    // ==================== 任务 ====================

    suspend fun getTaskById(taskId: String): RoomRoleTaskEntity? = roomRoleTaskRepo.getById(taskId)

    suspend fun getTasksByRoleId(roleId: String): List<RoomRoleTaskEntity> = roomRoleTaskRepo.getByRoleId(roleId)

    suspend fun getTasksByRoomAndScene(roomId: String, sceneId: String): List<RoomRoleTaskEntity> =
        roomRoleTaskRepo.getByRoomAndScene(roomId, sceneId)

    suspend fun createTask(entity: RoomRoleTaskEntity): Result<RoomRoleTaskEntity> = runCatching {
        roomRoleTaskRepo.create(entity)
    }.onFailure { e -> AppLogger.e(TAG, "创建任务失败", e) }

    suspend fun updateTask(entity: RoomRoleTaskEntity) = roomRoleTaskRepo.update(entity)

    suspend fun deleteTask(taskId: String): Boolean = roomRoleTaskRepo.deleteById(taskId)

    // ==================== 场景数据（已废弃，表 room_member_scene_data 已移除） ====================

    // ==================== 便捷方法 ====================

    /** 获取用户完整冒险状态（从 PlayerStateCache + tasks 构建） */
    suspend fun getUserFullState(userId: String, roomId: String, sceneId: String): Map<String, Any?>? {
        val cache = playerCache ?: return null
        return mapOf(
            "adventure" to mapOf(
                "now_map_id" to (cache.nowMapId ?: ""),
                "health_status" to (cache.healthStatus ?: ""),
                "power_level" to (cache.powerDescription ?: ""),
                "currency" to (cache.wealthDescription ?: "")
            ),
            "assets" to cache.assets.map {
                mapOf(
                    "assetName" to it.name,
                    "assetType" to it.type,
                    "quantity" to it.quantity.toString(),
                    "assetDesc" to (it.desc ?: ""),
                    "isCore" to it.isCore
                )
            },
            "tasks" to roomRoleTaskRepo.getAll(roomId = roomId, sceneId = sceneId, roleId = userId)
                .map { mapOf("taskName" to it.taskName, "taskStatus" to (it.taskStatus ?: "进行中")) }
        )
    }

    // ==================== Agent 工具聚合查询 ====================

    /**
     * 结构化 NPC 检索（L1 SQL 层）：支持按关键词、常驻地图、实力关键词筛选。
     *
     * 与 [searchWorld] 的 role 分支不同，本方法利用新增的 [identity] 和 [homeMapName] 字段做多维度匹配。
     * 当 L1 SQL 无结果时，调用方（AdventureAgentService）可走 L2 RAG 语义兜底。
     *
     * @param keyword 模糊匹配 roleName / codeName / identity / roleDesc（可选）
     * @param homeMapName NPC 常驻地图名（可选，如"城中心"）
     * @param powerKeyword 实力关键词（可选，模糊匹配实力描述）
     * @return JSON 友好的 Map，含 "roles" 列表和可选的 "hint"，与 [searchWorld] 返回格式一致
     */
    suspend fun searchRole(
        keyword: String?,
        homeMapName: String?,
        powerKeyword: String?,
        roomId: String,
        sceneId: String
    ): Map<String, Any?> {
        val results = mutableListOf<RoomMapRoleInfoEntity>()
        val seenRoleIds = mutableSetOf<String>()

        // L1a: 关键词模糊搜索
        if (!keyword.isNullOrBlank()) {
            try {
                val byKeyword = roomMapRoleInfoRepo.searchByKeyword(roomId, sceneId, keyword)
                byKeyword.forEach { if (seenRoleIds.add(it.roleId)) results.add(it) }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { }
        }

        // L1b: 常驻地图 + 实力关键词筛选
        if (!homeMapName.isNullOrBlank() || !powerKeyword.isNullOrBlank()) {
            try {
                val byMap = roomMapRoleInfoRepo.searchByMapAndPower(
                    roomId, sceneId, homeMapName, powerKeyword
                )
                byMap.forEach { if (seenRoleIds.add(it.roleId)) results.add(it) }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { }
        }

        // 无查询条件
        if (keyword.isNullOrBlank() && homeMapName.isNullOrBlank() && powerKeyword == null) {
            return mapOf("hint" to "search_role 需要至少提供一个查询条件：keyword、homeMapName、powerKeyword")
        }

        return if (results.isNotEmpty()) {
            // 按交互频次降序排列：与用户互动越多的 NPC 越靠前
            val interactionRank = try {
                roomMapRoleMemoryRepo.getTopActiveRoleIds(roomId, sceneId, Int.MAX_VALUE)
                    .withIndex()
                    .associate { (idx, roleId) -> roleId to idx }
            } catch (_: Exception) { emptyMap<String, Int>() }
            val sorted = results.sortedBy { interactionRank[it.roleId] ?: Int.MAX_VALUE }
            mapOf("roles" to sorted.map { summarizeRoleInfo(it) })
        } else {
            mapOf("hint" to buildString {
                append("当前场景未找到匹配的 NPC")
                keyword?.let { append("（关键词: $it）") }
                homeMapName?.let { append("（常驻地图: $it）") }
                powerKeyword?.let { append("（实力关键词: $it）") }
            })
        }
    }

    /**
     * 从 room_map_role_info 加载当前场景所有房间成员的完整角色信息
     *
     * 房间成员在首轮初始化时已通过 seedSceneMembersIfNeeded 写入 room_map_role_info，
     * 此处匹配 room_member.roleId 筛选，始终返回全部房间成员（不受交互历史影响）。
     * 与 buildSceneNpcSummary 互补：后者按交互频率 Top-N 展示场景 NPC。
     */
    suspend fun buildRoomMembersSummary(roomId: String, sceneId: String): String {
        return buildString {
            try {
                val members = roomMemberRepo.getMembersByRoom(roomId)
                if (members.isEmpty()) return@buildString

                val allRoleInfos = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                val memberRoleIds = members.map { it.roleId }.toSet()
                val memberInfos = allRoleInfos.filter { it.roleId in memberRoleIds }
                if (memberInfos.isEmpty()) return@buildString

                append("## 核心NPC设定 [P1]\n")
                memberInfos.forEach { info ->
                    append("- ").append(summarizeRoleInfo(info)).append("\n")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                AppLogger.w(TAG, "构建配角NPC摘要失败: ${e.message}")
            }
        }
    }

    /**
     * 构建世界已知地图列表（「## 世界地图结构」节）。
     *
     * **当前无调用方**（2026-09-11 用户裁决：主LLM 不再加载世界地图结构，注入点已注释，
     * 见 AdventureAgentService 4d 段）。保留实现以便一行取消注释回滚：地图建档/推进机制不依赖
     * 本注入（新地图仍由 6.5d 世界状态对账创建），故停注入不影响玩法。
     *
     * 精简策略（防止地图列表随探索无限膨胀，减少非当前区域地图对 LLM 注意力的消耗）：
     * - 用户当前所在子地图及其所属根地图子树：展示完整层级树（名称+等级+描述）
     * - 其他根地图及其子地图：仅展示名称（保留层级缩进结构，不展示等级和描述）
     * - 当前地图（非模版层时）：补充展示名称+等级+描述
     * - 随机 10 张场景地图：仅名称+等级，排除根地图和当前地图
     */
    suspend fun buildMapNameList(roomId: String, sceneId: String): String {
        return buildString {
            try {
                val currentMapId = playerCache?.nowMapId
                val currentMapName = playerCache?.nowMapName

                // 1. 模板层地图：用户所在子树完整展示，其余仅展示名称
                val templateMaps = roomMapRepo.getByRoomAndScene(roomId, "")
                if (templateMaps.isNotEmpty()) {
                    // 确定用户所属的根地图 ID（在模板层中追溯 parentMapId 链）
                    // 无法确定时返回 null → 回退为全部展示完整信息（与旧行为一致）
                    val userRootMapId = findUserRootMapId(currentMapId, currentMapName, templateMaps)

                    append("【背景参考资料】 ## 世界地图结构（仅供参考，不影响新增地图和场景，前往会自动展开）\n")
                    val childrenByParent = templateMaps
                        .mapNotNull { m -> m.parentMapId?.let { it to m } }
                        .groupBy({ it.first }, { it.second })
                    val rootMaps = templateMaps.filter { it.parentMapId == null }.sortedBy { it.mapLevel }

                    fun appendTree(m: RoomMapEntity, indent: Int, fullDetail: Boolean) {
                        val prefix = "  ".repeat(indent)
                        if (fullDetail) {
                            // 用户所在子树（或回退模式）：完整展示名称+等级+描述
                            append("$prefix- ${m.mapName} (Lv.${m.mapLevel})")
                            m.mapDesc?.takeIf { it.isNotBlank() }?.let { append(" | $it") }
                        } else {
                            // 其他根地图子树：仅展示名称，节省 token
                            append("$prefix- ${m.mapName}")
                        }
                        append("\n")
                        childrenByParent[m.mapId]?.sortedBy { it.mapLevel }?.forEach { child ->
                            appendTree(child, indent + 1, fullDetail)
                        }
                    }

                    rootMaps.forEach { root ->
                        // userRootMapId 为 null 时回退为全部完整展示（兼容首轮/缓存未初始化场景）
                        val isUserRoot = userRootMapId == null || root.mapId == userRootMapId
                        appendTree(root, 0, isUserRoot)
                    }

                    // 标注：仅在确定用户区域且存在其他区域时提示
//                    if (userRootMapId != null && rootMaps.size > 1) {
//                        append("\n**注意**：仅「当前所在区域」的地图展示了完整信息。其他区域的地图可通过 search_world(type=\"map\") 查询详情。\n")
//                    }
                }

                // 2. 当前所在地图（如果非模板层地图，补充展示完整信息）
                val isCurrentMapInTemplate = templateMaps.any { it.mapId == currentMapId }
                if (!currentMapId.isNullOrBlank() && !isCurrentMapInTemplate) {
                    val currentMap = try {
                        roomMapRepo.getById(currentMapId)
                    } catch (_: Exception) { null }
                    if (currentMap != null) {
                        if (templateMaps.isEmpty()) append("## 当前地图\n")
                        else append("\n## 当前所在地图\n")
                        append("- ${currentMap.mapName} (Lv.${currentMap.mapLevel})")
                        currentMap.mapDesc?.takeIf { it.isNotBlank() }?.let { append(" | $it") }
                        append("\n")
                    }
                }

                // 3. 随机 10 张场景地图（仅名称+等级，排除模板层地图和当前地图，同时按名称去重）
                val sceneMaps = try {
                    roomMapRepo.getByRoomAndScene(roomId, sceneId)
                } catch (_: Exception) { emptyList() }
                val rootMapIds = templateMaps.map { it.mapId }.toSet()
                val rootMapNames = templateMaps.map { it.mapName }.toSet()
                val randomCandidates = sceneMaps
                    .filter { it.mapId !in rootMapIds && it.mapId != currentMapId && it.mapName !in rootMapNames }
                    .shuffled()
                    .take(10)
                if (randomCandidates.isNotEmpty()) {
                    append("\n## 其他已知地点[P2]\n")
                    randomCandidates.forEach { m ->
                        append("- ${m.mapName} (Lv.${m.mapLevel})\n")
                    }
                }

                // 提示 AI 可使用层级格式消歧同名子地图
//                append("\n**移动提示**：move 操作支持层级格式（\"根地图-子地图\"如\"幽暗森林-渔村\"）或单名（\"渔村\"）。")
//                append("当不同区域存在同名子地图时，请使用层级格式消歧。\n")
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) {
                AppLogger.w(TAG, "构建地图列表失败: ${e.message}")
            }
        }
    }

    /**
     * 在模板层地图中追溯用户当前所在地图所属的根地图 ID。
     *
     * 逻辑：
     * 1. 通过 currentMapId 查找地图实体
     * 2. 若该地图已在模板层（sceneId=""），直接沿 parentMapId 链追溯至根
     * 3. 若该地图在场景层（sceneId!=""），先按名称匹配模板层中的等价地图，再追溯
     *    （注意：按名称匹配在存在同名地图时可能定位到错误的子树，此时依赖 parentMapId 结构辅助消歧）
     * 4. 若 currentMapId 为空，尝试用 currentMapName 在模板层中匹配
     *
     * @param currentMapId 用户当前地图 ID（来自 PlayerStateCache.nowMapId）
     * @param currentMapName 用户当前地图名（来自 PlayerStateCache.nowMapName，层级格式或单名）
     * @param templateMaps 模板层全部地图（sceneId=""）
     * @return 模板层中用户所属的根地图 ID，无法确定时返回 null
     */
    private suspend fun findUserRootMapId(
        currentMapId: String?,
        currentMapName: String?,
        templateMaps: List<RoomMapEntity>
    ): String? {
        // 策略 1：通过 currentMapId 查找地图实体，然后追溯根
        if (!currentMapId.isNullOrBlank()) {
            // 1a. 直接在模板层中查找
            val templateMatch = templateMaps.find { it.mapId == currentMapId }
            if (templateMatch != null) {
                return traceToRoot(templateMatch.mapId, templateMaps)
            }
            // 1b. 在场景层中查找，然后按名称匹配回模板层
            val sceneMap = try {
                roomMapRepo.getById(currentMapId)
            } catch (_: Exception) { null }
            if (sceneMap != null && sceneMap.sceneId.isNotBlank()) {
                // 按名称匹配模板层等价地图
                val templateEquivalent = templateMaps.find {
                    it.mapName.equals(sceneMap.mapName, ignoreCase = true)
                }
                if (templateEquivalent != null) {
                    return traceToRoot(templateEquivalent.mapId, templateMaps)
                }
                // 回退：沿场景层 parentMapId 追溯，每步尝试名称匹配模板层
                return traceToRootViaName(sceneMap, templateMaps)
            }
        }

        // 策略 2：通过 currentMapName 匹配（支持层级格式"根地图-子地图"和单名）
        if (!currentMapName.isNullOrBlank()) {
            // 层级格式：取首段（根地图名）匹配
            if (currentMapName.contains('-')) {
                val rootName = currentMapName.substringBefore('-').trim()
                val rootMatch = templateMaps.find {
                    it.parentMapId == null &&
                    it.mapName.equals(rootName, ignoreCase = true)
                }
                if (rootMatch != null) return rootMatch.mapId
            }
            // 单名：在模板层中精确匹配，找到后追溯至根
            val nameMatch = templateMaps.find {
                it.mapName.equals(currentMapName, ignoreCase = true)
            }
            if (nameMatch != null) {
                return traceToRoot(nameMatch.mapId, templateMaps)
            }
        }

        // 无法确定用户所属根地图 → 返回 null（调用方回退为全部展示完整信息）
        return null
    }

    /**
     * 在模板层地图中沿 parentMapId 链追溯至根地图。
     * @return 根地图的 mapId，无法追溯至根时返回 null（如 parentMapId 链断裂）
     */
    private fun traceToRoot(mapId: String, templateMaps: List<RoomMapEntity>): String? {
        val visited = mutableSetOf<String>()
        var current: String? = mapId
        while (current != null && visited.add(current)) {
            val map = templateMaps.find { it.mapId == current } ?: return null
            if (map.parentMapId.isNullOrBlank()) return map.mapId  // 已到达根
            current = map.parentMapId
        }
        return null  // 循环引用或链断裂
    }


    /**
     * 沿场景层地图的 parentMapId 链追溯，每步尝试按名称匹配模板层等价地图。
     * 用于场景层地图无法通过单次名称匹配找到模板等价物时的回退策略。
     */
    private suspend fun traceToRootViaName(
        sceneMap: RoomMapEntity,
        templateMaps: List<RoomMapEntity>
    ): String? {
        val visited = mutableSetOf<String>()
        var current: RoomMapEntity? = sceneMap
        var depth = 0
        while (current != null && depth < MAX_PARENT_TRACE_DEPTH) {
            depth++
            val cur = current  // 稳定引用，避免 lambda 内 smart-cast 失效
            if (!visited.add(cur.mapId)) break
            // 尝试按名称匹配模板层
            val templateMatch = templateMaps.find {
                it.mapName.equals(cur.mapName, ignoreCase = true)
            }
            if (templateMatch != null) {
                return traceToRoot(templateMatch.mapId, templateMaps)
            }
            // 上溯到父地图
            val parentId = cur.parentMapId
            current = if (!parentId.isNullOrBlank()) {
                try { roomMapRepo.getById(parentId) } catch (_: Exception) { null }
            } else {
                null
            }
        }
        return null
    }

    /**
     * 构建世界功法品级体系说明（静态参考框架，注入主对话 system prompt）
     *
     * 功法字段 martial_art 格式：
     * "功法名（世界品级名，第X层/共Y层）—效果描述，弱点/克制关系，修炼速度倍数"
     *
     * AI 需根据此框架理解功法品级、层数、威力之间的对应关系。
     */
//    fun buildMartialArtSystemSection(): String = """
//## 功法品级体系
//  功法从低到高共五品，功法品级越高威力越强，修炼速度越快。
//  每门功法有多个层数，修炼层数越高越接近该品级的理论上限。
//  **三个独立维度**：功法品级（理论上限）≠ 当前层数（修炼进度）≠ 修炼者 power_level（整体实力）。
//
//  功法品级威力参考（满层约等同）：
//  - 最低品 → 满层≈Lv2
//  - 次低品 → 满层≈Lv4
//  - 中间品 → 满层≈Lv6
//  - 次高品 → 满层≈Lv8
//  - 最高品 → 满层≈Lv10
//  描述战力时使用世界力量体系中的境界称号，不直接使用数字。
//""".trimIndent()

    //太过精细的计算会严重消耗模型注意力导致其他规则注意力下降，注释保留等以后大模型普遍牛逼了再用
//    fun buildMartialArtSystemSection(): String = """
//## 功法品级体系
//  功法从低到高共五品，品级名称由世界自定（如黄阶/玄阶/地阶/天阶/仙阶，或普通/稀有/史诗/传说/神话）。
//  功法通常设定 3-9 层，常规下品级越高层数越高，实际威力 ≈ 满层威力 × (当前层数 / 总层数)。
//  **三个独立维度**：功法品级（功法理论上限）≠ 当前层数（修炼进度）≠ 修炼者 power_level（整体实力）。低等级者可拥有高品功法但层数低。
//  功法品级威力参考（满层约等同，从低到高递增）：
//  - 最低品(满层为3层) → 3层后期≈Lv2，修炼速度倍率x1
//  - 次低品(满层为4层或5层) → 满层后期≈Lv4，修炼速度倍率x2
//  - 中间品(满层为6层或7层) → 满层后期≈Lv6，修炼速度倍率x4
//  - 次高品(满层为8层) → 8层后期≈Lv8，修炼速度倍率x8
//  - 最高品(满层为9层) → 9层后期≈Lv10，修炼速度倍率x16
//  计算示例：
//  次高品功法，总层数8层，该品级满层标准战力等效Lv8（对应Lv8境界的初期水平）；
//  - 功法二层初期（进度2）：等效战力=Lv8 × (2÷8) ≈ 2（对应Lv2境界初期水平）
//  - 功法二层后期（进度2.9左右）：等效战力=Lv8 × (2.9÷8) = 2.9（对应Lv2境界后期）
//  不要直接抄袭本样例，根据角色实际品级灵活推导。
//  单层明细说明（适用功法和境界）：x.0~x.30初期，x.31~x.60中期，x.61~x.99后期
//  同一品级功法的层数并非绝对固定，极少数低品功法也可拥有更高层数上限，但层数增长需要的修炼投入远超同层数的高品功法。
//  描述战力、境界时，禁止直接抛出Lv数字；仅使用Lv对应的世界设定中的境界称号展示实力层次，数字仅用于后台计算，不对外文本输出。
//""".trimIndent()
    /**
     * 填充场景中空 roleDesc 的 NPC 骨架记录。
     *
     * 在每次构建 system prompt 前调用，尝试为 roleDesc 为空的 NPC 补充角色描述。
     * 降级策略：直接从 role_card.customContent 截取前 300 字写入，无需 LLM 调用。
     *
     * 调用时机：[AdventureAgentService] Phase 2 预加载阶段，在 [buildSceneNpcSummary] 之前。
     *
     * @return 本次填充的 NPC 数量
     */
    suspend fun fillEmptyRoleDescs(roomId: String, sceneId: String): Int {
        var filled = 0
        try {
            val allRoleInfos = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
            for (npc in allRoleInfos) {
                if (!npc.roleDesc.isNullOrBlank()) continue
                try {
                    // 优先按 room_map_role_info.roleId 匹配 role_card（模板 NPC 场景）
                    val customContent = roleCardRepo.getByRoleId(npc.roleId)?.customContent
                        ?.takeIf { it.isNotBlank() }
                        // 回退：通过 room_members 表按 roleName + roomId 关联查 role_card
                        // Phase 6.5c 创建的 NPC 拿到的是自动生成的 roleId，与 role_card 的 roleId 不同，
                        // 但 room_members 中保留了正确的 roleId 映射
                        ?: roleCardRepo.getByRoomMember(npc.roleName, roomId)?.customContent
                            ?.takeIf { it.isNotBlank() }
                    if (customContent != null) {
                        // 截取前 300 字作为角色描述（后续可由 LLM 提取替换为更精炼的版本）
                        val truncated = customContent.take(300)
                        updateRoleInfoAsync(
                            npc.copy(roleDesc = truncated, updatedAt = System.currentTimeMillis()),
                            updatedFields = setOf("roleDesc")
                        )
                        filled++
                        AppLogger.d(TAG, "填充空 roleDesc: 「${npc.roleName}」(len=${truncated.length})")
                    }
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { }
            }
        } catch (e: CancellationException) { throw e }
          catch (e: Exception) {
            AppLogger.w(TAG, "填充空 roleDesc 失败: ${e.message}")
        }
        return filled
    }

    /**
     * 计算 [buildSceneNpcSummary] 实际展示的活跃 NPC roleId 集（top-[SCENE_SUMMARY_TOP_N] 非成员）。
     * [buildAppearedNpcList] 以此作为"已展示"排除集，确保两个 NPC 列表段既不重叠也不遗漏：
     * 活跃度 ≤ top-N 的已由完整摘要展示，> top-N 的进入已登场精简列表。
     */
    private suspend fun getSceneSummaryShownRoleIds(roomId: String, sceneId: String): Set<String> {
        val memberRoleIds = try {
            roomMemberRepo.getMembersByRoom(roomId).map { it.roleId }.toSet()
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { emptySet<String>() }
        val topRoleIds = try {
            roomMapRoleMemoryRepo.getTopActiveRoleIds(
                roomId, sceneId, SCENE_SUMMARY_TOP_N + memberRoleIds.size
            ).toSet()
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { emptySet<String>() }
        return if (memberRoleIds.isNotEmpty()) {
            topRoleIds.filter { it !in memberRoleIds }.take(SCENE_SUMMARY_TOP_N).toSet()
        } else {
            topRoleIds.take(SCENE_SUMMARY_TOP_N).toSet()
        }
    }

    /**
     * 构建当前场景存活 NPC 摘要（预加载到 system prompt，避免 AI 不知场上 NPC 而重复创建）
     *
     * 聚合 room_map_role_info 中当前 room + scene 下所有存活 NPC 的摘要信息，
     * 包括角色设定、状态、等级、对用户的态度/印象/关系，供 AI 叙事时参考。
     *
     * NPC 数量随剧情增长会变得臃肿，因此按交互频率取 Top-5 最活跃 NPC，
     * 交互次数相同的 NPC 按 roleName 字母序排列，保证每次输出顺序一致。
     *
     * @param includeWithoutMemory 无交互记忆（room_map_role_memory 空）时的回退开关：
     *   true 则按 roleName 字母序展示已注册 NPC 的 Top-N——供首轮/重回首轮使用
     *   （开场白 NPC 已由 3.5b/6.5c-3 注册但交互记忆首轮必空，交互门控曾把本节整节清空，
     *   主LLM/导演A/B 首轮拿不到任何场景NPC）；false 维持现行为（返回空串）。
     * @return 精简 NPC 列表，空场景时返回空字符串
     */
    suspend fun buildSceneNpcSummary(
        roomId: String,
        sceneId: String,
        includeOmittedHint: Boolean = true,
        includeWithoutMemory: Boolean = false
    ): String {
        return buildString {
            try {
                val allRoleInfos = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                val aliveNpcs = allRoleInfos.filter { r ->
                    val status = r.roleStatus ?: ""
                    !status.contains("死") && !status.contains("亡") && !status.contains("濒")
                }
                if (aliveNpcs.isEmpty()) return@buildString

                // 排除当前房间的 room_member 成员（由 buildRoomMembersSummary 单独展示）
                val memberRoleIds = try {
                    roomMemberRepo.getMembersByRoom(roomId).map { it.roleId }.toSet()
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { emptySet<String>() }

                val sceneNpcs = if (memberRoleIds.isNotEmpty()) {
                    aliveNpcs.filter { it.roleId !in memberRoleIds }
                } else {
                    aliveNpcs
                }
                if (sceneNpcs.isEmpty()) return@buildString

                // 按交互频率取 Top-N（与 buildAppearedNpcList 的排除集由同一 helper 计算，保证两端精确一致）
                val filteredTopRoleIds = getSceneSummaryShownRoleIds(roomId, sceneId)

                // 无交互记忆时默认不展示（未登场预设 NPC 渐进引入归 buildUnintroducedNpcSummary）；
                // includeWithoutMemory=true 按名称序回退（首轮/重回首轮兜底）
                val selected = selectSceneSummaryNpcs(sceneNpcs, filteredTopRoleIds, SCENE_SUMMARY_TOP_N, includeWithoutMemory)
                if (selected.isEmpty()) return@buildString

                if (filteredTopRoleIds.isEmpty()) {
                    append("## 当前场景NPC设定列表（已在场NPC，最多${SCENE_SUMMARY_TOP_N}位） [P2]\n")
                    append("以下是当前场景已登场的 NPC 设定，请优先围绕他们设计剧情，不影响新增全新NPC：\n")
                } else {
                    append("## 当前场景NPC设定列表（最活跃NPC，最多${SCENE_SUMMARY_TOP_N}位） [P2]\n")
                    append("以下是当前场景中与冒险者互动最频繁的 NPC，请优先围绕他们设计剧情，不影响新增全新NPC：\n")
                }
                selected.forEach { npc ->
                    append("- ")
                    append(summarizeRoleInfo(npc))
                    append("\n")
                }
//                if (includeOmittedHint) {
//                    val omitted = sceneNpcs.size - selected.size
//                    if (omitted > 0) {
//                        append("**此外还有 $omitted 位 NPC 暂未列出（交互较少），但仍在世界中活动。如需引入他们，可通过 search_world 查询。**\n")
//                    }
//                }
                append("**注意：这些 NPC 已存在于世界中，不要重复创建同名 NPC。新 NPC 由系统自动检测并注册。**\n")
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) {
                AppLogger.w(TAG, "构建场景 NPC 摘要失败: ${e.message}")
            }
        }
    }

    /**
     * 构建当前地图未登场 NPC 摘要（随机推荐，供 AI 引入新角色参考）
     *
     * 与 [buildSceneNpcSummary]（按交互频率展现场上活跃 NPC）互补：
     * 本方法按当前地图模糊匹配 [homeMapName]，筛选 [relationMemory] 为空的 NPC，
     * 即预设于该地图但从未在剧情中与用户互动过的角色。
     *
     * 随机返回最多 [maxCount] 位 NPC 的 roleName / identity / 角色标签 / 关系定位 / powerLevel，
     * 引导 AI 随剧情发展逐个自然引入，避免一次性全部登场。
     *
     * @param currentMapName 当前地图名（来自 PlayerStateCache.nowMapName），为空时返回空字符串
     * @param maxCount 最多推荐的 NPC 数量，默认 5
     */
    suspend fun buildUnintroducedNpcSummary(
        roomId: String, sceneId: String, currentMapName: String?, maxCount: Int = 10
    ): String {
        if (currentMapName.isNullOrBlank()) return ""

        return buildString {
            try {
                val memberRoleIds = try {
                    roomMemberRepo.getMembersByRoom(roomId).map { it.roleId }.toSet()
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { emptySet() }

                val excludeIds = memberRoleIds.ifEmpty { setOf("") }.toList()

                // 同城未登场 NPC
                val sameCityNpcs = roomMapRoleInfoRepo.getUnintroducedNpcsByMap(
                    roomId, sceneId, currentMapName, maxCount + excludeIds.size + 5
                ).let { candidates ->
                    if (memberRoleIds.isNotEmpty()) candidates.filter { it.roleId !in memberRoleIds }
                    else candidates
                }.take(maxCount)

                if (sameCityNpcs.isEmpty()) return@buildString

                append("【背景参考资料】 ## 随机未登场预设角色参考，不影响生成全新NPC\n")

                // 同城分组
                if (sameCityNpcs.isNotEmpty()) {
                    val sameCityByArea = sameCityNpcs.groupBy { extractCity(it.homeMapName) }
                    sameCityByArea.forEach { (city, npcs) ->
                        append("### $city（你当前所在区域）\n")
                        npcs.forEach { npc ->
                            append("- 「${npc.roleName}」")
                            npc.identity?.takeIf { it.isNotBlank() }?.let { append(" ($it)") }
                            npc.roleTags?.takeIf { it.isNotBlank() }?.let { append(" [标签:$it]") }
                            npc.attitude?.takeIf { it.isNotBlank() }?.let { append(" [关系:$it]") }
                            npc.powerDesc?.let { append(" $it") }
                            append("\n")
                        }
                    }
                }

                append("**注意：随剧情发展自然登场。**\n")
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) {
                AppLogger.w(TAG, "构建未登场NPC摘要失败: ${e.message}")
            }
        }
    }

    /**
     * 构建已登场角色精简列表（roleName + identity + 角色标签，按城市分组）。
     *
     * 与 [buildSceneNpcSummary]（Top-5 活跃 NPC 完整摘要）互补：
     * 本方法随机选取已登场（有 [relationMemory]）但不在 Top-5 活跃列表中的 NPC，
     * 仅展示名称、身份和角色标签（不展开 desc/性情等细节），让 AI 感知场上还有哪些角色可用、
     * 其性格取向如何、已登场角色分布在哪些城市。
     *
     * @param roomId 房间 ID
     * @param sceneId 场景 ID
     * @param maxCount 最多展示的 NPC 数量，默认 10
     * @return 按城市分组的精简 NPC 列表，空场景时返回空字符串
     */
    suspend fun buildAppearedNpcList(roomId: String, sceneId: String, maxCount: Int = 10): String {
        return buildString {
            try {
                // 排除已由 buildSceneNpcSummary 完整展示的活跃 NPC（同一 helper 计算，保证与展示集精确一致）和房间成员。
                val memberRoleIds = try {
                    roomMemberRepo.getMembersByRoom(roomId).map { it.roleId }.toSet()
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { emptySet() }

                val shownActiveIds = getSceneSummaryShownRoleIds(roomId, sceneId)
                val excludeIds = (memberRoleIds + shownActiveIds).ifEmpty { setOf("") }.toList()

                val candidates = roomMapRoleInfoRepo.getAppearedNpcsExcluding(
                    roomId, sceneId, excludeIds, maxCount * 2
                )
                if (candidates.isEmpty()) return@buildString

                // 按城市分组，每组至多 3 个，总体不超过 maxCount
                val byCity = linkedMapOf<String, MutableList<RoomMapRoleInfoEntity>>()
                var totalAdded = 0
                for (npc in candidates) {
                    if (totalAdded >= maxCount) break
                    val city = extractCity(npc.homeMapName)
                    val group = byCity.getOrPut(city) { mutableListOf() }
                    if (group.size < 3) {
                        group.add(npc)
                        totalAdded++
                    }
                }
                if (byCity.isEmpty()) return@buildString

                append("## 已登场角色[P2]\n")
                byCity.forEach { (city, npcs) ->
                    append("### $city\n")
                    npcs.forEach { npc ->
                        append("- 「${npc.roleName}」")
                        npc.identity?.takeIf { it.isNotBlank() }?.let { append(" ($it)") }
                        npc.roleTags?.takeIf { it.isNotBlank() }?.let { append(" [标签:$it]") }
                        npc.attitude?.takeIf { it.isNotBlank() }?.let { append(" [关系:$it]") }
                        append("\n")
                    }
                }
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) {
                AppLogger.w(TAG, "构建已登场角色列表失败: ${e.message}")
            }
        }
    }


    /**
     * 构建"本轮交互NPC补充信息"section：将 Phase 6.5 从正文中识别出的 NPC roleId
     * 对应的完整 `room_map_role_info` 数据格式化后注入 system prompt。
     *
     * 按名字去重（排除已在核心成员/Top-5/未登场/已登场中出现的 NPC），
     * 确保不向 prompt 注入重复信息。
     */
    suspend fun buildRecentNpcSupplement(
        roomId: String,
        sceneId: String,
        recentNpcIds: String?,
        excludeNames: Set<String>
    ): String {
        if (recentNpcIds.isNullOrBlank()) return ""
        val roleIds = recentNpcIds.split(",").map { it.trim() }.filter { it.isNotBlank() }
        if (roleIds.isEmpty()) return ""
        return buildString {
            try {
                val entities = roleIds.mapNotNull { id ->
                    try {
                        getRoleInfoById(id)
                    } catch (_: Exception) { null }
                }
                // 按名字去重
                val newNpcs = entities.filter { entity ->
                    entity.roleName !in excludeNames &&
                    entity.codeName?.split(",")?.map { it.trim() }?.none { it in excludeNames } ?: true
                }
                if (newNpcs.isEmpty()) return@buildString

                append("## 本轮交互NPC补充信息 [P2]\n")
                append("以下 NPC 在上轮对话中被提及或交互，其最新档案如下（已与主线NPC列表去重）：\n")
                for (npc in newNpcs) {
                    append("- ")
                    append(summarizeRoleInfo(npc))
                    append("\n")
                }
            } catch (e: CancellationException) { throw e }
              catch (e: Exception) {
                AppLogger.w(TAG, "构建交互NPC补充信息失败: ${e.message}")
            }
        }
    }

    // ==================== NPC 名称索引与匹配 ====================

    /** 匹配来源类型 */
    enum class MatchType { ROLE_NAME, CODE_NAME }

    /** NPC 匹配结果：代码层从正文中定位 NPC 后的产物 */
    sealed interface NpcMatchResult {
        /** 代码层精确命中，roleId 唯一确定 */
        data class Exact(
            val entity: RoomMapRoleInfoEntity,
            val matchedTerm: String,
            val matchType: MatchType
        ) : NpcMatchResult

        /** 多个 NPC 共享同一术语（如 codeName="守卫"），需 LLM 消歧 */
        data class Ambiguous(
            val term: String,
            val candidates: List<RoomMapRoleInfoEntity>,
            val contextSnippet: String
        ) : NpcMatchResult
    }

    /** NPC 名称索引：term → roleIds，用于从正文中快速定位 NPC */
    private data class NpcNameIndex(
        val index: Map<String, Set<String>>,
        val entities: Map<String, RoomMapRoleInfoEntity>
    )

    /**
     * 构建 NPC 名称索引。
     * 从 roomId + sceneId 查询所有 NPC，将 roleName 和 codeName（逗号拆分）映射到 term → roleIds。
     * 过滤单字术语（匹配噪声过大）。
     */
    private suspend fun buildNpcNameIndex(roomId: String, sceneId: String): NpcNameIndex {
        val allNpcs = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
        val index = mutableMapOf<String, MutableSet<String>>()
        val entities = mutableMapOf<String, RoomMapRoleInfoEntity>()

        for (npc in allNpcs) {
            entities[npc.roleId] = npc
            // 主名（长度 ≥2 才入索引）
            if (npc.roleName.length >= 2) {
                index.getOrPut(npc.roleName) { mutableSetOf() }.add(npc.roleId)
            }
            // codeName 拆分（每个称号 ≥2 字才入索引）
            npc.codeName?.split(",")?.map { it.trim() }?.filter { it.length >= 2 }
                ?.forEach { cn -> index.getOrPut(cn) { mutableSetOf() }.add(npc.roleId) }
        }
        return NpcNameIndex(index = index, entities = entities)
    }

    /**
     * 从正文中匹配 NPC（DB→正文方向）。
     * 用名称索引中的每个 term 对 fullText 做 contains 匹配：
     * - 命中且 roleIds.size == 1 → [NpcMatchResult.Exact]
     * - 命中且 roleIds.size > 1 → [NpcMatchResult.Ambiguous]
     * 同一 roleId 只匹配一次（先命中先得）。
     */
    private fun matchNpcsWithIndex(
        nameIndex: NpcNameIndex,
        text: String
    ): List<NpcMatchResult> {
        val matched = mutableListOf<NpcMatchResult>()
        val seenRoleIds = mutableSetOf<String>()

        for ((term, roleIds) in nameIndex.index) {
            if (!text.contains(term)) continue

            if (roleIds.size == 1) {
                val roleId = roleIds.first()
                if (seenRoleIds.add(roleId)) {
                    val entity = nameIndex.entities[roleId] ?: continue
                    matched.add(NpcMatchResult.Exact(
                        entity = entity,
                        matchedTerm = term,
                        matchType = if (term == entity.roleName) MatchType.ROLE_NAME else MatchType.CODE_NAME
                    ))
                }
            } else {
                matched.add(NpcMatchResult.Ambiguous(
                    term = term,
                    candidates = roleIds.mapNotNull { nameIndex.entities[it] },
                    contextSnippet = extractContext(text, term)
                ))
            }
        }
        return matched
    }

    /**
     * 一站式 NPC 匹配：构建名称索引 + 从正文匹配。
     * 供 [AdventureAgentService] Phase 6.5e 调用。
     *
     * @param roomId 房间 ID
     * @param sceneId 场景 ID
     * @param text 本轮叙事正文（userMessage + aiReply 拼接，不限长度）
     * @return 匹配到的 NPC 列表（Exact/Ambiguous），未命中任何 term 的 NPC 不出现在列表中
     */
    suspend fun matchNpcsInText(
        roomId: String,
        sceneId: String,
        text: String
    ): List<NpcMatchResult> {
        val nameIndex = buildNpcNameIndex(roomId, sceneId)
        return matchNpcsWithIndex(nameIndex, text)
    }

    /** 提取术语在文本中出现位置的前后各 [window] 字上下文 */
    private fun extractContext(text: String, term: String, window: Int = 50): String {
        val idx = text.indexOf(term)
        if (idx < 0) return ""
        val start = (idx - window).coerceAtLeast(0)
        val end = (idx + term.length + window).coerceAtMost(text.length)
        return text.substring(start, end)
    }

    /**
     * 构建当前场景全部 NPC 的名称索引字符串，供 LLM #3 在判断
     * LLM_EXTRACTED_NEW 时查重，避免重复创建已存在的 NPC。
     *
     * 格式：每行一个 NPC，"roleName [codeName1, codeName2]"
     */
    suspend fun buildAllNpcNameList(roomId: String, sceneId: String): String {
        return buildString {
            try {
                val allNpcs = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                if (allNpcs.isEmpty()) return ""
                append("以下 ${allNpcs.size} 位 NPC 已注册在库，请勿重复创建：\n")
                for (npc in allNpcs) {
                    append("- ${npc.roleName}")
                    npc.codeName?.takeIf { it.isNotBlank() }?.let {
                        append(" [${it.split(",").joinToString(", ") { cn -> cn.trim() }}]")
                    }
                    append("\n")
                }
            } catch (_: Exception) { /* 查不到不影响主流程 */ }
        }
    }

    /** 将 [RoomMapRoleInfoEntity] 转为结构化 DB 快照，供 [RoomAdventureCallService.reconcileNpcInfo] 使用 */
    fun toStructuredSnapshot(entity: RoomMapRoleInfoEntity): RoomAdventureCallService.StructuredDbSnapshot {
        return RoomAdventureCallService.StructuredDbSnapshot(
            roleId = entity.roleId,
            roleName = entity.roleName,
            codeName = entity.codeName,
            roleDesc = entity.roleDesc,
            powerDesc = entity.powerDesc,
            itemList = entity.itemList,
            equipList = entity.equipList,
            roleStatus = entity.roleStatus,
            nowMapId = entity.nowMapId,
            homeMapName = entity.homeMapName,
            relationDesc = entity.relationDesc,
            impression = entity.impression,
            attitude = entity.attitude,
            relationMemory = entity.relationMemory,
            identity = entity.identity,
            secretPlan = entity.secretPlan,
            martialArt = entity.martialArt,
            roleDisposition = entity.roleDisposition,
            roleTags = entity.roleTags
        )
    }

    /**
     * 执行 NPC 对账决策：根据 AI 生成的 CREATE/UPDATE/SKIP 决策批量创建/更新 NPC 档案。
     *
     * @param decisions NPC 对账决策列表（来自 [RoomAdventureCallService.reconcileNpcInfo]）
     * @param roomId 房间 ID
     * @param sceneId 场景 ID
     */
    suspend fun reconcileNpcs(
        decisions: List<RoomAdventureCallService.NpcReconciliationDecision>,
        roomId: String,
        sceneId: String
    ) {
        // 延迟加载场景 NPC，需处理 suspend 函数
        var sceneRoles: List<RoomMapRoleInfoEntity>? = null
        suspend fun getSceneRoles(): List<RoomMapRoleInfoEntity> {
            if (sceneRoles == null) {
                sceneRoles = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
            }
            return sceneRoles!!
        }

        // 按 name + codeName 三层模糊匹配，查找已存在的 NPC（DELETE/UPDATE/CREATE 共用）
        fun matchNpc(
            roles: List<RoomMapRoleInfoEntity>,
            name: String,
            codeName: String?
        ): RoomMapRoleInfoEntity? {
            return roles.find { r ->
                // 1. 按 roleName 匹配
                r.roleName.equals(name, ignoreCase = true) ||
                r.roleName.contains(name, ignoreCase = true) ||
                name.contains(r.roleName, ignoreCase = true) ||
                // 2. 按 codeName 匹配：LLM 返回的 name/codeName 与 DB 中存储的 codeName 互查
                (!codeName.isNullOrBlank() && run {
                    val searchCodes = codeName.split(",").map { it.trim() }.filter { it.isNotBlank() }
                    val entityCodes = r.codeName?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
                    searchCodes.any { sc ->
                        entityCodes.any { ec ->
                            sc.equals(ec, ignoreCase = true) ||
                            sc.contains(ec, ignoreCase = true) ||
                            ec.contains(sc, ignoreCase = true)
                        }
                    }
                }) ||
                // 3. LLM 返回的 name 与 DB 中 codeName 互查
                (!r.codeName.isNullOrBlank() && run {
                    val entityCodes = r.codeName.split(",").map { it.trim() }.filter { it.isNotBlank() }
                    entityCodes.any { ec ->
                        name.equals(ec, ignoreCase = true) ||
                        name.contains(ec, ignoreCase = true) ||
                        ec.contains(name, ignoreCase = true)
                    }
                })
            }
        }

        // 合并更新：Copy-on-Write + 字段级智能合并
        suspend fun applyNpcUpdate(
            matched: RoomMapRoleInfoEntity,
            data: RoomAdventureCallService.NpcReconciliationData
        ): RoomMapRoleInfoEntity {
            // Copy-on-Write: 模板 NPC（sceneId=""）首次被修改时，先 clone 到 scene 层
            val target = if (matched.sceneId.isBlank()) {
                AppLogger.d(TAG, "NPC对账: 模板 NPC「${matched.roleName}」首次写入 scene 层")
                val cloned = matched.copy(sceneId = sceneId, updatedAt = System.currentTimeMillis())
                updateRoleInfoAsync(cloned)
                cloned
            } else {
                matched
            }

            val updated = target.copy(
                attitude = data.attitude ?: matched.attitude,
                impression = if (!data.impression.isNullOrBlank() && data.impression.length > 1) {
                    data.impression  // 全量覆盖（印象是当前快照，不需保留历史）
                } else if (!data.impression.isNullOrBlank()) {
                    matched.impression  // 过短不可信，保留旧值
                } else {
                    matched.impression
                },
                relationDesc = if (!data.relationDesc.isNullOrBlank() && data.relationDesc.length > 10) {
                    data.relationDesc  // 全量覆盖（LLM prompt 要求输出整合后的完整当前状态，≤200字）
                } else if (!data.relationDesc.isNullOrBlank()) {
                    matched.relationDesc  // ≤10字不可信，保留旧值
                } else {
                    matched.relationDesc  // null/blank → 保留旧值
                },
                relationMemory = if (!data.relationMemory.isNullOrBlank() && data.relationMemory.length > 5) {
                    data.relationMemory  // 全量覆盖（LLM prompt 要求输出完整状态）
                } else if (!data.relationMemory.isNullOrBlank()) {
                    matched.relationMemory  // ≤5 字不可信，保留旧值
                } else {
                    matched.relationMemory  // null/blank → 保留旧值
                },
                codeName = if (!data.codeName.isNullOrBlank()) {
                    val existingNames = matched.codeName?.split(",")
                        ?.map { it.trim() }?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
                    val newNames = data.codeName.split(",")
                        .map { it.trim() }.filter { it.isNotBlank() && it !in existingNames }
                    if (newNames.isEmpty()) matched.codeName
                    else (existingNames + newNames).joinToString(",")
                } else matched.codeName,
                roleDesc = if (!data.desc.isNullOrBlank()) {
                    val existingLen = matched.roleDesc?.length ?: 0
                    val newLen = data.desc.length
                    when {
                        existingLen == 0 -> data.desc
                        newLen > existingLen * 1.5 -> data.desc
                        newLen <= 60 -> matched.roleDesc
                        existingLen < 100 && newLen > existingLen -> data.desc
                        else -> matched.roleDesc
                    }
                } else {
                    matched.roleDesc
                },
                powerDesc = if (!data.powerDesc.isNullOrBlank() && data.powerDesc.length > 5) {
                    data.powerDesc
                } else if (!data.powerDesc.isNullOrBlank()) {
                    matched.powerDesc  // ≤5 字不可信，保留旧值
                } else {
                    matched.powerDesc
                },
                itemList = data.items ?: matched.itemList,
                equipList = data.equips ?: matched.equipList,
                roleStatus = data.status ?: matched.roleStatus,
                nowMapId = data.nowMapId ?: matched.nowMapId,
                homeMapName = data.homeMapName ?: matched.homeMapName,
                identity = if (!data.identity.isNullOrBlank()) data.identity else matched.identity,
                // secret_plan / martial_art / role_disposition：LLM prompt 已要求输出完整当前状态，
                // 无变化时留空（→ null → 保留旧值），代码侧仅做最低字数合理性检查
                secretPlan = if (!data.secretPlan.isNullOrBlank() && data.secretPlan.length > 10) {
                    data.secretPlan
                } else if (!data.secretPlan.isNullOrBlank()) {
                    matched.secretPlan  // ≤10 字不可信，保留旧值
                } else {
                    matched.secretPlan
                },
                martialArt = if (!data.martialArt.isNullOrBlank() && data.martialArt.length > 10) {
                    data.martialArt
                } else if (!data.martialArt.isNullOrBlank()) {
                    matched.martialArt
                } else {
                    matched.martialArt
                },
                roleDisposition = if (!data.roleDisposition.isNullOrBlank() && data.roleDisposition.length > 10) {
                    data.roleDisposition
                } else if (!data.roleDisposition.isNullOrBlank()) {
                    matched.roleDisposition
                } else {
                    matched.roleDisposition
                },
                // role_tags：标签集是当前快照，LLM 输出完整标签集时全量覆盖（同 identity/attitude），无变化保留旧值
                roleTags = if (!data.roleTags.isNullOrBlank()) data.roleTags else matched.roleTags,
                updatedAt = System.currentTimeMillis()
            )
            updateRoleInfoAsync(updated, updatedFields = buildSet {
                if (data.attitude != null) add("attitude")
                if (!data.impression.isNullOrBlank()) add("impression")
                if (!data.relationDesc.isNullOrBlank()) add("relationDesc")
                if (!data.relationMemory.isNullOrBlank()) add("relationMemory")
                if (!data.codeName.isNullOrBlank()) add("codeName")
                if (!data.desc.isNullOrBlank()) add("roleDesc")
                if (data.powerDesc != null) add("powerDesc")
                if (data.items != null) add("itemList")
                if (data.equips != null) add("equipList")
                if (data.status != null) add("roleStatus")
                if (data.nowMapId != null) add("nowMapId")
                if (data.homeMapName != null) add("homeMapName")
                if (!data.identity.isNullOrBlank()) add("identity")
                if (!data.secretPlan.isNullOrBlank()) add("secretPlan")
                if (!data.martialArt.isNullOrBlank()) add("martialArt")
                if (!data.roleDisposition.isNullOrBlank()) add("roleDisposition")
                if (!data.roleTags.isNullOrBlank()) add("roleTags")
            })
            AppLogger.d(TAG, "NPC对账: 更新 NPC「${updated.roleName}」" +
                if (!data.impression.isNullOrBlank()) " impression" else "" +
                if (!data.relationMemory.isNullOrBlank()) " memory" else "" +
                if (!data.codeName.isNullOrBlank()) " codeName" else "" +
                if (!data.homeMapName.isNullOrBlank()) " homeMap→${data.homeMapName}" else "" +
                if (!data.identity.isNullOrBlank()) " identity" else "" +
                if (!data.secretPlan.isNullOrBlank()) " secretPlan" else "" +
                if (!data.martialArt.isNullOrBlank()) " martialArt" else "" +
                if (!data.roleDisposition.isNullOrBlank()) " roleDisposition" else "" +
                if (!data.roleTags.isNullOrBlank()) " roleTags" else "" +
                if (!data.powerDesc.isNullOrBlank()) " powerDesc" else ""
            )
            return updated
        }

        for (decision in decisions) {
            try {
                when (decision.action) {
                    "CREATE" -> {
                        val data = decision.npcData ?: continue
                        // 防御性查重：按 name + codeName 检查是否已有同名 NPC
                        // 防止因名称变更（如"前台客服"→"李娜"）导致 LLM 错误判 CREATE 而重复创建
                        val duplicate = matchNpc(getSceneRoles(), data.name, data.codeName)
                        if (duplicate != null) {
                            AppLogger.d(TAG, "NPC对账: CREATE 拦截 → 已存在「${duplicate.roleName}」" +
                                if (!data.codeName.isNullOrBlank()) " [${data.codeName}]" else "" +
                                "，转为合并更新")
                            applyNpcUpdate(duplicate, data)
                        } else {
                            val entity = RoomMapRoleInfoEntity(
                                roleId = "",
                                roomId = roomId,
                                sceneId = sceneId,
                                roleName = data.name,
                                roleDesc = data.desc,
                                powerDesc = data.powerDesc,
                                itemList = data.items,
                                equipList = data.equips,
                                roleStatus = data.status ?: "健康",
                                nowMapId = data.nowMapId,
                                homeMapName = data.homeMapName,
                                identity = data.identity,
                                attitude = data.attitude,
                                impression = data.impression,
                                relationDesc = data.relationDesc,
                                relationMemory = data.relationMemory,
                                codeName = data.codeName,
                                secretPlan = data.secretPlan,
                                martialArt = data.martialArt,
                                roleDisposition = data.roleDisposition,
                                roleTags = data.roleTags
                            )
                            val created = roomMapRoleInfoRepo.create(entity)
                            AppLogger.d(TAG, "NPC对账: 创建 NPC「${created.roleName}」roleId=${created.roleId}")
                        }
                    }
                    "UPDATE" -> {
                        val data = decision.npcData ?: continue
                        val matched = matchNpc(getSceneRoles(), data.name, data.codeName)
                        if (matched == null) {
                            AppLogger.w(TAG, "NPC对账: UPDATE 未匹配到 NPC「${data.name}」" +
                                if (!data.codeName.isNullOrBlank()) " [${data.codeName}]" else "" +
                                "，跳过")
                            continue
                        }
                        applyNpcUpdate(matched, data)
                    }
                    "SKIP" -> {
                        AppLogger.d(TAG, "NPC对账: 跳过「${decision.npcData?.name ?: "未知"}」(无变化)")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "NPC对账执行失败: ${decision.npcData?.name}, action=${decision.action}, ${e.message}")
            }
        }
        // 确保异步写入落盘，后续 buildSceneNpcSummary 可读到最新数据
        flushRoleInfoUpdates()
    }

    /**
     * 应用世界状态变更（仅支持安全的有限操作）
     * @return 操作结果描述
     */
    suspend fun applyWorldUpdate(
        action: String,
        target: String,
        value: String?,
        userId: String,
        roomId: String,
        sceneId: String,
        cache: PlayerStateCache? = null  // 请求级缓存，优先于 this.playerCache 共享字段
    ): String {
        // 优先使用调用方传入的请求级缓存，回退到共享字段（兼容旧调用路径）
        val pc = cache ?: this.playerCache
        return runCatching {
            when (action.lowercase()) {
                "move" -> {
                    // 层级解析目标地图（支持"幽暗森林-渔村"、单名"渔村"、双向模糊）
                    val (targetMap, allMaps) = resolveMapByName(roomId, sceneId, target)
                        ?: return "未找到地图「$target」，请检查地图名称"
                    val hierarchicalName = buildHierarchicalMapName(targetMap.mapId, allMaps)
                    // 更新 PlayerStateCache（存储层级格式名称）
                    pc?.moveTo(targetMap.mapId, hierarchicalName)
                    AppLogger.d(TAG, "move: 用户移动到「$hierarchicalName」(mapId=${targetMap.mapId})")
                    // 返回目标地图的丰富上下文，供 LLM 继续叙事
                    val ctx = buildMapContext(targetMap.mapId, roomId)
                    buildString {
                        append("用户已移动到「$hierarchicalName」\n")
                        append("地图描述: ${targetMap.mapDesc ?: "暂无描述"}\n")
                        append("地图等级: ${targetMap.mapLevel}\n")
                        append(ctx)
                    }
                }
                "add_item" -> {
                    val parsed = parseItemActionValue(value)
                    // 通过 room_members 查找当前用户名，用于判断 owner 是否指向自己
                    val currentUserName = try {
                        roomMemberRepo.getMembersByRoom(roomId)
                            .find { it.userId == userId }?.roleName
                    } catch (_: Exception) { null }

                    // 构建资产描述：使用 AI 提供的 acquireType/desc，不再回退到已废弃的世界定义表
                    val effectiveAcquireType = parsed.acquireType
                    val assetDesc = buildString {
                        if (!effectiveAcquireType.isNullOrBlank()) {
                            append(effectiveAcquireType)
                        } else {
                            append("通过冒险获得")
                        }
                        parsed.desc?.takeIf { it.isNotBlank() }?.let {
                            append(" | $it")
                        }
                    }

                    if (parsed.isOtherOwner(currentUserName)) {
                        // 队友/NPC 获得物品（物品归属由 RoomMapRoleInfoEntity 管理）
                        val ownerName = parsed.owner!!.trim()
                        val members = try { roomMemberRepo.getMembersByRoom(roomId) } catch (_: Exception) { emptyList() }
                        val targetMember = members.find { m ->
                            m.roleName.equals(ownerName, ignoreCase = true) ||
                            m.roleName.contains(ownerName, ignoreCase = true) ||
                            ownerName.contains(m.roleName, ignoreCase = true)
                        }
                        if (targetMember != null) {
                            "「$ownerName」获得了「$target」x${parsed.qty}"
                        } else {
                            // 未找到匹配的房间成员，回退为玩家获得
                            AppLogger.w(TAG, "add_item: 未找到角色「$ownerName」，回退为玩家获得「$target」x${parsed.qty}")
                            val effectiveType = parsed.assetType ?: "item"
                            upsertUserAsset(target, effectiveType, parsed.qty, assetDesc, parsed.isCore)
                            "未找到角色「$ownerName」，已将「$target」x${parsed.qty}分配给玩家"
                        }
                    } else {
                        // 玩家获得物品 → PlayerStateCache（去重：同名则累加数量）
                        val effectiveType = parsed.assetType ?: "item"
                        val resultMsg = upsertUserAsset(target, effectiveType, parsed.qty, assetDesc, parsed.isCore)
                        resultMsg
                    }
                }
                "remove_item" -> {
                    val parsed = parseItemActionValue(value)
                    val currentUserName = try {
                        roomMemberRepo.getMembersByRoom(roomId)
                            .find { it.userId == userId }?.roleName
                    } catch (_: Exception) { null }

                    if (parsed.isOtherOwner(currentUserName)) {
                        // 队友/NPC 消耗物品（room_member_scene_data 表已废弃）
                        val ownerName = parsed.owner!!.trim()
                        val members = try { roomMemberRepo.getMembersByRoom(roomId) } catch (_: Exception) { emptyList() }
                        val targetMember = members.find { m ->
                            m.roleName.equals(ownerName, ignoreCase = true) ||
                            m.roleName.contains(ownerName, ignoreCase = true) ||
                            ownerName.contains(m.roleName, ignoreCase = true)
                        }
                        if (targetMember != null) {
                            "「$ownerName」消耗了「$target」x${parsed.qty}"
                        } else {
                            "未找到角色「$ownerName」，无法移除物品"
                        }
                    } else {
                        // 玩家消耗物品 → PlayerStateCache
                        val matched = pc?.assets?.find { it.name.contains(target, ignoreCase = true) }
                        if (matched != null) {
                            val removedName = matched.name
                            pc?.removeAsset(matched.name)
                            "用户失去了「$removedName」，已从背包移除"
                        } else {
                            "未找到物品「$target」，背包中没有该物品"
                        }
                    }
                }
                "equip" -> {
                    val ownerName = parseOwnerFromValue(value)
                    if (ownerName != null) {
                        // --- AI 成员装备变更 ---
                        val targetMember = findAiMemberByName(ownerName, roomId)
                            ?: return "未找到角色「$ownerName」，无法装备物品"
                        val equipName: String = try {
                            val json = JSONObject(value ?: "{}")
                            json.optString("equip", "").takeIf { it.isNotBlank() } ?: target
                        } catch (_: Exception) { target }
                        "「${targetMember.roleName}」装备了「$equipName」"
                    } else {
                        // --- 当前用户装备变更（使用 PlayerStateCache）---
                        val equipNote = if (value != null) "装备了${target}：${value}" else "装备了${target}"
                        // 装备记录到 cache（addAsset 会自动处理同名去重）
                        pc?.addAsset(target, "equip", 1, value)
                        "用户装备变更：$equipNote"
                    }
                }
                "complete_task" -> {
                    val tasks = roomRoleTaskRepo.getAll(roomId = roomId, sceneId = sceneId, roleId = userId)
                    val matched = tasks.find { it.taskName?.contains(target, ignoreCase = true) == true }
                    if (matched != null) {
                        val updated = matched.copy(taskStatus = "completed", updatedAt = System.currentTimeMillis())
                        roomRoleTaskRepo.update(updated)
                        // 列出该场景下其他未完成的任务，供 LLM 推进剧情
                        val remaining = tasks.filter { it.taskId != matched.taskId && it.taskStatus != "completed" }
                        // 链式激活：此任务完成后，其 DORMANT 子任务自动激活
                        val chainActivated = mutableListOf<String>()
                        try {
                            val childTasks = roomRoleTaskRepo.getByParentTaskId(matched.taskId)
                            for (child in childTasks.filter { it.taskStatus == "DORMANT" }) {
                                val childActivated = child.copy(taskStatus = "ACTIVE", updatedAt = System.currentTimeMillis())
                                roomRoleTaskRepo.update(childActivated)
                                chainActivated.add(child.taskName ?: "未知任务")
                                AppLogger.d(TAG, "链式激活任务: ${child.taskName} (parent=${matched.taskName} completed)")
                            }
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "链式激活检查失败: ${e.message}")
                        }
                        buildString {
                            append("任务「${matched.taskName}」已完成！\n")
                            append("奖励: ${matched.taskReward ?: "无"}\n")
                            if (chainActivated.isNotEmpty()) {
                                append("新任务已解锁: ${chainActivated.joinToString("、")}\n")
                            }
                            if (remaining.isNotEmpty()) {
                                append("当前可接任务:\n")
                                remaining.forEach { t ->
                                    append("- ${t.taskName}: ${t.taskDesc ?: "暂无描述"} (发布者: ${t.publisherNpc ?: "未知"})\n")
                                }
                            } else {
                                append("当前场景没有其他可接任务")
                            }
                        }
                    } else {
                        "未找到任务「$target」，请检查任务名称"
                    }
                }
                "update_health" -> {
                    val ownerName = parseOwnerFromValue(value)
                    if (ownerName != null) {
                        // --- AI 成员/NPC 生命状态变更 ---
                        val targetMember = findAiMemberByName(ownerName, roomId)
                        if (targetMember != null) {
                            // 房间成员路径
                            val statusStr: String = try {
                                val json = JSONObject(value ?: "{}")
                                json.optString("status", "").takeIf { it.isNotBlank() }
                                    ?: return "无效的生命状态值，请提供 status 字段（如 {\"status\":\"轻伤\",\"owner\":\"${targetMember.roleName}\"}）"
                            } catch (_: Exception) {
                                return "解析健康状态 JSON 失败，格式应为 {\"status\":\"轻伤\",\"owner\":\"角色名\"}"
                            }
                            // 更新 RoomMapRoleInfoEntity.roleStatus（按 roleId 精确匹配）
                            try {
                                val roleInfos = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                                val matchedRole = roleInfos.find { it.roleId == targetMember.roleId }
                                if (matchedRole != null) {
                                    updateRoleInfoAsync(
                                        matchedRole.copy(roleStatus = statusStr, updatedAt = System.currentTimeMillis()),
                                        updatedFields = setOf("roleStatus")
                                    )
                                }
                            } catch (e: CancellationException) { throw e }
                              catch (_: Exception) { }
                            "「${targetMember.roleName}」的生命状态变更为「${statusStr}」"
                        } else {
                            // 非房间成员路径：在 room_map_role_info 中查找
                            val statusStr: String = try {
                                val json = JSONObject(value ?: "{}")
                                json.optString("status", "").takeIf { it.isNotBlank() }
                                    ?: return "无效的生命状态值，请提供 status 字段（如 {\"status\":\"死亡\",\"owner\":\"$ownerName\"}）"
                            } catch (_: Exception) {
                                return "解析健康状态 JSON 失败，格式应为 {\"status\":\"死亡\",\"owner\":\"角色名\"}"
                            }
                            var updated = false
                            // 尝试1：room_map_role_info（含模板回退）
                            try {
                                val roleInfos = roomMapRoleInfoRepo.getByRoomAndSceneWithFallback(roomId, sceneId)
                                val matchedRole = roleInfos.find { r ->
                                    r.roleName.equals(ownerName, ignoreCase = true) ||
                                    r.roleName.contains(ownerName, ignoreCase = true) ||
                                    ownerName.contains(r.roleName, ignoreCase = true)
                                }
                                if (matchedRole != null) {
                                    // Copy-on-Write：模板 NPC 先 clone 到 scene 层再更新
                                    val target = if (matchedRole.sceneId.isBlank()) {
                                        val cloned = matchedRole.copy(sceneId = sceneId, updatedAt = System.currentTimeMillis())
                                        updateRoleInfoAsync(cloned)  // 模板 NPC 首次 clone 到 scene 层，全部字段写入
                                        cloned
                                    } else {
                                        matchedRole
                                    }
                                    updateRoleInfoAsync(
                                        target.copy(roleStatus = statusStr, updatedAt = System.currentTimeMillis()),
                                        updatedFields = setOf("roleStatus")
                                    )
                                    updated = true
                                    AppLogger.d(TAG, "NPC「${target.roleName}」生命状态已更新为「$statusStr」")
                                }
                            } catch (e: CancellationException) { throw e }
                              catch (e: Exception) { AppLogger.w(TAG, "更新NPC roleStatus 失败: ${e.message}") }
                            if (updated) {
                                "「$ownerName」的生命状态变更为「${statusStr}」"
                            } else {
                                "未找到角色「$ownerName」，无法更新生命状态。该名称不是房间成员或场景NPC。"
                            }
                        }
                    } else {
                        // --- 当前用户生命值变化（使用 PlayerStateCache，旧表已废弃） ---
                        pc?.updateHealth(value)
                        "用户生命值变更为「${value ?: "未知"}」"
                    }
                }
                "update_wealth_description" -> {
                    // 新版：完整财富描述文本（替代旧版 add_currency 的增量模式）
                    val (description, ownerName) = try {
                        val json = JSONObject(value ?: "{}")
                        val desc = json.optString("description", "").takeIf { it.isNotBlank() } ?: (value ?: "")
                        val owner = json.optString("owner", null)?.takeIf { it.isNotBlank() }
                        desc to owner
                    } catch (_: Exception) {
                        (value ?: "") to null
                    }

                    if (ownerName != null) {
                        val targetMember = findAiMemberByName(ownerName, roomId)
                        if (targetMember != null) {
                            "「${targetMember.roleName}」的财富变更为「$description」"
                        } else {
                            "未找到角色「$ownerName」，无法更新财富"
                        }
                    } else {
                        pc?.updateWealthDescription(description)
                        "用户财富更新为「$description」"
                    }
                }
                "update_power_description" -> {
                    // 新版：完整实力描述文本（替代旧版 update_power_level 的数字等级模式）
                    val (description, ownerName) = try {
                        val json = JSONObject(value ?: "{}")
                        val desc = json.optString("description", "").takeIf { it.isNotBlank() } ?: (value ?: "")
                        val owner = json.optString("owner", null)?.takeIf { it.isNotBlank() }
                        desc to owner
                    } catch (_: Exception) {
                        (value ?: "") to null
                    }

                    if (ownerName != null) {
                        val targetMember = findAiMemberByName(ownerName, roomId)
                            ?: return "未找到角色「$ownerName」，无法更新实力"
                        try {
                            val roleInfos = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                            val matchedRole = roleInfos.find { r ->
                                r.roleName.equals(targetMember.roleName, ignoreCase = true)
                            }
                            if (matchedRole != null) {
                                updateRoleInfoAsync(
                                    matchedRole.copy(powerDesc = description, updatedAt = System.currentTimeMillis()),
                                    updatedFields = setOf("powerDesc")
                                )
                            }
                        } catch (e: CancellationException) { throw e }
                          catch (_: Exception) { }
                        "「${targetMember.roleName}」的实力变更为「$description」"
                    } else {
                        pc?.updatePowerDescription(description)
                        "用户实力更新为「$description」"
                    }
                }
                "use_skill" -> {
                    val skillInfo = parseSkillValue(value)
                    val skillName = skillInfo.first
                    val skillTarget = skillInfo.second
                    // 技能力量体系表已废弃，统一走自由叙事路径
                    buildString {
                        append("[SKILL_NOT_FOUND] 技能「$skillName」在世界中不存在，再次根据玩家本体能力判断行为是否合理（可能不是技能是本体能力）。\n")
                        append("如果确定释放不合理，请在叙事中描写：该角色摆出了一个奇怪的姿势/念了一段听不懂的咒语，但什么都没有发生。")
                        if (!skillTarget.isNullOrBlank()) append("目标「$skillTarget」毫无反应。")
                        append("\n周围的 NPC 露出困惑的表情——在他们眼中这只是一个奇怪的举动，没有任何超自然效果。")
                    }
                }
                "create_npc" -> {
                    val info = parseCreateValue(value)
                    val mapId = resolveMapIdForCreate(info, userId, roomId, sceneId)
                    val entity = RoomMapRoleInfoEntity(
                        roleId = "",
                        roomId = roomId,
                        sceneId = sceneId,
                        roleName = target,
                        roleDesc = info.optString("desc", null)
                            ?: info.optString("role_desc", null),
                        powerDesc = info.optString("power_desc", null)?.takeIf { it.isNotBlank() },
                        itemList = info.optString("items", null)?.takeIf { it.isNotBlank() },
                        equipList = info.optString("equips", null)?.takeIf { it.isNotBlank() },
                        roleStatus = info.optString("status", null)?.takeIf { it.isNotBlank() } ?: "健康",
                        nowMapId = mapId.ifBlank { null },
                        codeName = info.optString("code_name", null)?.takeIf { it.isNotBlank() },
                        attitude = info.optString("attitude", null)?.takeIf { it.isNotBlank() },
                        impression = info.optString("impression", null)?.takeIf { it.isNotBlank() },
                        relationDesc = info.optString("relation", null)?.takeIf { it.isNotBlank() },
                        relationMemory = info.optString("memory", null)?.takeIf { it.isNotBlank() },
                        secretPlan = info.optString("secret_plan", null)?.takeIf { it.isNotBlank() },
                        martialArt = info.optString("martial_art", null)?.takeIf { it.isNotBlank() },
                        roleDisposition = info.optString("role_disposition", null)?.takeIf { it.isNotBlank() },
                        roleTags = info.optString("role_tags", null)?.takeIf { it.isNotBlank() }
                    )
                    val created = roomMapRoleInfoRepo.create(entity)
                    buildString {
                        append("NPC「${created.roleName}」已登场，加入了世界。")
                        created.roleDesc?.let { append("\n设定: $it") }
                        created.powerDesc?.let { append("\n实力: $it") }
                        created.codeName?.let { append("\n代号: $it") }
                        created.attitude?.let { append("\n关系定位: $it") }
                        created.impression?.let { append("\n对用户印象: $it") }
                        created.relationDesc?.let { append("\n与用户关系: $it") }
                        created.relationMemory?.let { append("\n关键记忆: $it") }
                        created.secretPlan?.let { append("\n秘密计划: $it") }
                        created.martialArt?.let { append("\n功法: $it") }
                        created.roleDisposition?.let { append("\n性情: $it") }
                        created.roleTags?.let { append("\n标签: $it") }
                        created.nowMapId?.let {
                            try {
                                val map = roomMapRepo.getById(it)
                                if (map != null) append("\n所在地图: ${map.mapName}")
                            } catch (_: Exception) { }
                        }
                    }
                }
                "update_relation" -> {
                    // 在 room_map_role_info 中按名称模糊匹配查找 NPC
                    val roleInfos = try {
                        roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                    } catch (e: CancellationException) { throw e }
                      catch (_: Exception) { emptyList() }
                    val matched = roleInfos.find { r ->
                        r.roleName.equals(target, ignoreCase = true) ||
                        r.roleName.contains(target, ignoreCase = true) ||
                        target.contains(r.roleName, ignoreCase = true)
                    }
                    if (matched == null) {
                        "未找到 NPC「$target」，无法更新关系。请检查 NPC 名称是否正确。"
                    } else {
                        val info = parseCreateValue(value)
                        val newAttitude = info.optString("attitude", null)
                            ?.takeIf { it.isNotBlank() }
                        val newImpression = info.optString("impression", null)
                            ?.takeIf { it.isNotBlank() }
                        val newRelation = info.optString("relation", null)
                            ?.takeIf { it.isNotBlank() }
                        val newMemory = info.optString("memory", null)
                            ?.takeIf { it.isNotBlank() }
                        if (newAttitude == null && newImpression == null && newRelation == null && newMemory == null) {
                            "update_relation 需要至少提供一个字段：attitude、impression、relation、memory"
                        } else {
                            val updated = matched.copy(
                                attitude = newAttitude ?: matched.attitude,
                                impression = newImpression ?: matched.impression,
                                relationDesc = newRelation ?: matched.relationDesc,
                                relationMemory = newMemory ?: matched.relationMemory,
                                updatedAt = System.currentTimeMillis()
                            )
                            updateRoleInfoAsync(
                                updated,
                                updatedFields = setOf("attitude", "impression", "relationDesc", "relationMemory")
                            )
                            buildString {
                                append("NPC「${matched.roleName}」与用户的关系已更新：")
                                newAttitude?.let { append("\n关系定位 → $it") }
                                newImpression?.let { append("\n印象 → $it") }
                                newRelation?.let { append("\n关系 → $it") }
                                newMemory?.let { append("\n新记忆: $it") }
                            }
                        }
                    }
                }
                "update_identity" -> {
                    val ownerName = parseOwnerFromValue(value)
                    if (ownerName != null) {
                        // --- NPC 身份变更 → room_map_role_info ---
                        val roleInfos = try {
                            roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                        } catch (e: CancellationException) { throw e }
                          catch (_: Exception) { emptyList() }
                        val matched = roleInfos.find { r ->
                            r.roleName.equals(ownerName, ignoreCase = true) ||
                            r.roleName.contains(ownerName, ignoreCase = true) ||
                            ownerName.contains(r.roleName, ignoreCase = true)
                        }
                        if (matched != null) {
                            val newIdentity = try {
                                val json = JSONObject(value ?: "{}")
                                json.optString("identity", "").takeIf { it.isNotBlank() } ?: target
                            } catch (_: Exception) { target }
                            updateRoleInfoAsync(
                                matched.copy(identity = newIdentity, updatedAt = System.currentTimeMillis()),
                                updatedFields = setOf("identity")
                            )
                            "NPC「${matched.roleName}」的身份已更新为「$newIdentity」"
                        } else {
                            "未找到 NPC「$ownerName」，无法更新身份"
                        }
                    } else {
                        // --- 用户身份变更 → PlayerStateCache ---
                        val newIdentity = try {
                            val json = JSONObject(value ?: "{}")
                            json.optString("identity", "").takeIf { it.isNotBlank() } ?: target
                        } catch (_: Exception) { target }
                        pc?.identity = newIdentity
                        "用户身份已更新为「$newIdentity」"
                    }
                }
                "update_code_name" -> {
                    val ownerName = parseOwnerFromValue(value)
                    if (ownerName != null) {
                        // --- NPC 称号变更 → room_map_role_info ---
                        val roleInfos = try {
                            roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                        } catch (e: CancellationException) { throw e }
                          catch (_: Exception) { emptyList() }
                        val matched = roleInfos.find { r ->
                            r.roleName.equals(ownerName, ignoreCase = true) ||
                            r.roleName.contains(ownerName, ignoreCase = true) ||
                            ownerName.contains(r.roleName, ignoreCase = true)
                        }
                        if (matched != null) {
                            val newCodeName = try {
                                val json = JSONObject(value ?: "{}")
                                json.optString("code_name", "").takeIf { it.isNotBlank() } ?: target
                            } catch (_: Exception) { target }
                            updateRoleInfoAsync(
                                matched.copy(codeName = newCodeName, updatedAt = System.currentTimeMillis()),
                                updatedFields = setOf("codeName")
                            )
                            "NPC「${matched.roleName}」的称号已更新为「$newCodeName」"
                        } else {
                            "未找到 NPC「$ownerName」，无法更新称号"
                        }
                    } else {
                        // --- 用户称号变更 → PlayerStateCache ---
                        val newCodeName = try {
                            val json = JSONObject(value ?: "{}")
                            json.optString("code_name", "").takeIf { it.isNotBlank() } ?: target
                        } catch (_: Exception) { target }
                        pc?.codeName = newCodeName
                        "用户称号已更新为「$newCodeName」"
                    }
                }
                else -> "未知操作类型：$action，支持的操作: move, add_item, remove_item, equip, complete_task, update_health, update_wealth_description, update_power_description, use_skill, create_npc, update_identity, update_code_name, update_relation"
            }
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "应用世界状态变更失败: action=$action target=$target", e)
            "操作失败: ${e.message}"
        }
    }

    /** 构建地图上下文（子地图），用于 move 后返回丰富信息 */
    private suspend fun buildMapContext(mapId: String, roomId: String): String = buildString {
        // 子地图列表：告诉 AI 当前地点下有哪些可进入的子区域
        try {
            val subMaps = roomMapRepo.getByParentMapId(mapId)
            if (subMaps.isNotEmpty()) {
                append("可前往的子地点:")
                subMaps.forEach { m -> append(" ${m.mapName}(Lv.${m.mapLevel})") }
                append("\n")
            }
        } catch (_: Exception) { }
    }

    /** 构建用户状态简要摘要（从 PlayerStateCache） */
    private fun buildUserStateBrief(): String = buildString {
        val cache = playerCache ?: return "用户状态未知"
        append("位置: ${cache.nowMapName ?: cache.nowMapId ?: "未知"}")
        append(" | 实力: ${cache.powerDescription ?: "未知"}")
        append(" | 生命: ${cache.healthStatus ?: "未知"}")
        append(" | 财富: ${cache.wealthDescription ?: "0"}")
        if (cache.assets.isNotEmpty()) {
            append(" | 背包:")
            cache.assets.forEach { a -> append(" ${a.name}") }
        }
    }

    /**
     * add_item / remove_item 的 value 解析结果
     *
     * value 支持两种格式：
     * - 纯数字字符串（如 "1"、"3"）→ qty=数字, owner=null（归属当前用户）
     * - JSON 字符串（如 {"qty":1,"owner":"角色名"}）→ 按字段解析
     */
    private data class ItemActionValue(
        val qty: Int,
        val owner: String?,
        val acquireType: String?,
        val desc: String?,
        val assetType: String? = null,  // "item" 或 "equip"，null 时默认 "item"
        val isCore: Boolean = false     // 金手指标记
    ) {
        /** owner 非空且非当前用户时，物品归属于其他角色 */
        fun isOtherOwner(currentUserName: String?): Boolean {
            val o = owner?.trim()
            return !o.isNullOrBlank() && currentUserName != null &&
                   !o.equals(currentUserName, ignoreCase = true)
        }
    }

    /**
     * 解析 add_item / remove_item 的 value 参数
     * 兼容纯数字（旧格式）和 JSON（新格式，含 owner 归属、type 区分装备/道具）
     */
    private fun parseItemActionValue(value: String?): ItemActionValue {
        if (value.isNullOrBlank()) return ItemActionValue(1, null, null, null)
        value.trim().toIntOrNull()?.let { return ItemActionValue(it, null, null, null) }
        return try {
            val json = JSONObject(value)
            ItemActionValue(
                qty = json.optInt("qty", 1).takeIf { it > 0 } ?: 1,
                owner = json.optString("owner", null)?.takeIf { it.isNotBlank() },
                acquireType = json.optString("acquire_type", null)?.takeIf { it.isNotBlank() },
                desc = json.optString("desc", null)?.takeIf { it.isNotBlank() },
                assetType = json.optString("type", null)?.takeIf { it.isNotBlank() },
                isCore = json.optBoolean("is_core", false)
            )
        } catch (_: Exception) {
            AppLogger.w(TAG, "解析 item action value 失败，回退默认: $value")
            ItemActionValue(1, null, null, null)
        }
    }

    /**
     * equip 操作的 value 解析结果
     * 格式：{"desc":"一句话描述"} 或 {"desc":"描述","acquire_type":"获取方式","is_core":true}
     */
    private data class EquipActionValue(
        val desc: String?,
        val acquireType: String?,
        val isCore: Boolean = false
    )

    /**
     * 解析 equip 的 value 参数（JSON 格式）
     */
    private fun parseEquipActionValue(value: String?): EquipActionValue {
        if (value.isNullOrBlank()) return EquipActionValue(null, null)
        return try {
            val json = JSONObject(value)
            EquipActionValue(
                desc = json.optString("desc", null)?.takeIf { it.isNotBlank() },
                acquireType = json.optString("acquire_type", null)?.takeIf { it.isNotBlank() },
                isCore = json.optBoolean("is_core", false)
            )
        } catch (_: Exception) {
            EquipActionValue(null, null)
        }
    }

    /**
     * 解析 use_skill 的 value 参数
     *
     * value 为 JSON 字符串（如 {"skill_name":"火焰术","target":"哥布林"}），
     * 返回 Pair(skillName, target?)。
     * 解析失败时回退为将 value 本身作为技能名。
     */
    private fun parseSkillValue(value: String?): Pair<String, String?> {
        if (value.isNullOrBlank()) return "" to null
        return try {
            val json = JSONObject(value)
            val skillName = json.optString("skill_name", "").takeIf { it.isNotBlank() } ?: value
            val skillTarget = json.optString("target", null)?.takeIf { it.isNotBlank() }
            skillName to skillTarget
        } catch (_: Exception) {
            // 解析失败时，将 value 本身作为技能名
            value to null
        }
    }

    // ==================== 物品数量限制（15 上限） ====================

    /** 用户资产优先级：数值越高越优先保留 */
    private fun assetPriority(assetType: String, assetDesc: String?): Int {
        if (assetType.equals("equip", ignoreCase = true)) return 4
        val desc = assetDesc ?: ""
        return when {
            desc.contains("祖传") || desc.contains("天生拥有") || desc.contains("天生") -> 3
            desc.contains("开场携带") || desc.contains("随身携带") -> 2
            desc.contains("NPC赠与") || desc.contains("赠与") -> 1
            else -> 0
        }
    }

    /** 用户物品超限时自动丢弃最低优先级物品（从 PlayerStateCache） */
    private fun enforceUserItemLimit() {
        val cache = playerCache ?: return
        val assets = cache.assets
        if (assets.size <= 15) return
        // 按资产类型优先级排序（低优先级先丢弃）
        val sorted = assets.sortedBy { a -> assetPriority(a.type, a.desc) }
        val toRemove = sorted.first()
        cache.removeAsset(toRemove.name)
        AppLogger.d(TAG, "物品上限(${assets.size}>15): 自动丢弃「${toRemove.name}」(${toRemove.type})")
    }

    /**
     * 从 value 中提取 owner 字段（如果 value 为 JSON 格式且含 owner 键）
     * 用于判断操作是否作用于 AI 成员而非当前用户。
     *
     * @return owner 名称，null 表示未指定 owner（默认归属当前用户，向后兼容）
     */
    private fun parseOwnerFromValue(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return try {
            JSONObject(value).optString("owner", null)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null  // 非 JSON 格式 → 按当前用户路径处理（向后兼容）
        }
    }

    /**
     * 按角色名模糊匹配房间成员
     * 使用与 add_item 相同的三层匹配逻辑：精确匹配 > 包含匹配 > 被包含匹配
     */
    private suspend fun findAiMemberByName(name: String, roomId: String): RoomMemberEntity? {
        val members = try {
            roomMemberRepo.getMembersByRoom(roomId)
        } catch (_: Exception) { emptyList() }
        return members.find { m ->
            m.roleName.equals(name, ignoreCase = true) ||
            m.roleName.contains(name, ignoreCase = true) ||
            name.contains(m.roleName, ignoreCase = true)
        }
    }

    /**
     * 安全解析 create_* 操作的 value JSON 字符串
     * 如果 value 为空或解析失败，返回空 JSONObject
     */
    private fun parseCreateValue(value: String?): JSONObject {
        if (value.isNullOrBlank()) return JSONObject()
        return try {
            JSONObject(value)
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析 create value JSON 失败: ${e.message}，value=$value")
            JSONObject()
        }
    }

    /**
     * 为 create_* 操作解析目标地图 ID
     *
     * 优先级：
     * 1. info 中指定了 map_name → 按名称查找地图
     * 2. 用户当前的 nowMapId
     * 3. 房间下第一张地图
     * 4. 空字符串（兜底）
     */
    private suspend fun resolveMapIdForCreate(
        info: JSONObject,
        userId: String,
        roomId: String,
        sceneId: String
    ): String {
        // 1. 检查 value 中是否指定了 map_name
        val mapName = info.optString("map_name", null)
        if (!mapName.isNullOrBlank()) {
            try {
                val matched = roomMapRepo.getAll(roomId = roomId, mapName = mapName).firstOrNull()
                if (matched != null) {
                    AppLogger.d(TAG, "create_* mapId 解析: 通过 map_name「$mapName」找到 ${matched.mapId}")
                    return matched.mapId
                }
                AppLogger.w(TAG, "create_* mapId 解析: map_name「$mapName」未匹配到任何地图，回退到当前地图")
            } catch (_: Exception) { }
        }

        // 2. 使用用户当前所在地图（从 PlayerStateCache）
        val cachedMapId = playerCache?.nowMapId
        if (!cachedMapId.isNullOrBlank()) {
            return cachedMapId
        }

        // 3. 使用房间下第一张地图
        try {
            val firstMap = roomMapRepo.getByRoomId(roomId).firstOrNull()
            if (firstMap != null) return firstMap.mapId
        } catch (_: Exception) { }

        // 4. 兜底
        return ""
    }

    // ==================== 工具方法 ====================

    private fun summarizeMap(entity: RoomMapEntity): String = buildString {
        append("「${entity.mapName}」")
        append(" Lv${entity.mapLevel}")
        entity.mapDesc?.let { append(" | $it") }
        entity.mapScope?.let { append(" | 范围:$it") }
    }

    private suspend fun summarizeRoleInfo(entity: RoomMapRoleInfoEntity): String = buildString {
        append("「${entity.roleName}」")
        entity.codeName?.takeIf { it.isNotBlank() }?.let { append(" [$it]") }
        entity.identity?.takeIf { it.isNotBlank() }?.let { append(" ($it)") }
        entity.powerDesc?.let { append(" $it") }
        entity.homeMapName?.takeIf { it.isNotBlank() }?.let { append(" @$it") }
        // 当 NPC 当前位置与常驻地不同时，展示实时位置（分镜模式需要知道NPC在哪）
        entity.nowMapId?.takeIf { it.isNotBlank() }?.let { nowId ->
            try {
                val currentMap = roomMapRepo.getById(nowId)
                val currentName = currentMap?.mapName?.takeIf { it.isNotBlank() }
                if (currentName != null && currentName != entity.homeMapName) {
                    append(" | 目前在:$currentName")
                }
            } catch (_: Exception) { /* 查地图失败不影响摘要输出 */ }
        }
        // roleDesc 为空时，降级使用 role_card.customContent（截取前200字）
        val desc = if (!entity.roleDesc.isNullOrBlank()) {
            entity.roleDesc
        } else {
            try {
                roleCardRepo.getByRoleId(entity.roleId)?.customContent?.takeIf { it.isNotBlank() }?.take(200)
            } catch (_: Exception) { null }
        }
        desc?.let { append(" | $it") }
        entity.roleTags?.let { if (it.isNotBlank()) append(" | 标签:$it") }
        entity.roleDisposition?.let { if (it.isNotBlank()) append(" | $it") }
        entity.itemList?.let { if (it.isNotBlank()) append(" | 物品:$it") }
        entity.equipList?.let { if (it.isNotBlank()) append(" | 装备:$it") }
        entity.roleStatus?.let { if (it.isNotBlank()) append(" | 状态:$it") }
        entity.attitude?.let { if (it.isNotBlank()) append(" | 关系定位:$it") }
        entity.impression?.let { if (it.isNotBlank()) append(" | 对用户印象:$it") }
        entity.relationDesc?.let { if (it.isNotBlank()) append(" | 和用户关系:$it") }
        entity.relationMemory?.let { if (it.isNotBlank()) append(" | 关键记忆[摘要]:$it") }
        entity.secretPlan?.let { if (it.isNotBlank()) append(" | 秘密计划:$it") }
        entity.martialArt?.let { if (it.isNotBlank()) append(" | 功法:$it") }
    }

    private fun summarizeTask(entity: RoomRoleTaskEntity): String = buildString {
        append("「${entity.taskName ?: "未命名"}」")
        entity.taskType?.let { append(" [$it]") }
        entity.publisherNpc?.let { if (it.isNotBlank()) append(" 发布:$it") }
        entity.taskStatus?.let { append(" | $it") }
        entity.taskReward?.let { if (it.isNotBlank()) append(" | 奖励:$it") }
        entity.taskDesc?.let { if (it.isNotBlank()) append(" | $it") }
    }

    /**
     * 用户资产 upsert（委托 PlayerStateCache.addAsset，自动处理同名累加）
     */
    private fun upsertUserAsset(
        assetName: String, assetType: String, qty: Int, desc: String?, isCore: Boolean = false
    ): String {
        val cache = playerCache
        if (cache != null) {
            val hadAsset = cache.hasAsset(assetName)
            cache.addAsset(assetName, assetType, qty, desc, isCore = isCore)
            enforceUserItemLimit()
            return if (hadAsset) {
                "用户已拥有「$assetName」，无需重复注册"
            } else {
                "用户获得了「$assetName」"
            }
        }
        return "用户获得了「$assetName」x$qty"
    }

    /** 从 homeMapName（格式"城市-地点"）提取城市前缀，无分隔符时返回原值，无值返回"未知区域" */
    private fun extractCity(homeMapName: String?): String {
        if (homeMapName.isNullOrBlank()) return "未知区域"
        val dashIdx = homeMapName.indexOf('-')
        return if (dashIdx > 0) homeMapName.substring(0, dashIdx).trim()
        else homeMapName.trim()
    }

    // ==================== 地图名层级解析 ====================

    /**
     * 构建地图的层级全名（"根地图-子地图"格式）。
     *
     * 从 [mapId] 出发，沿 [parentMapId] 链向根遍历，拼接各层 [mapName]。
     * 根地图（parentMapId==null）直接返回原名。
     *
     * 示例：
     * - 根地图 "幽暗森林" → "幽暗森林"
     * - 子地图 "渔村" (parent=幽暗森林) → "幽暗森林-渔村"
     * - 深层 "酒馆" (parent=渔村, grandparent=幽暗森林) → "幽暗森林-渔村-酒馆"
     *
     * 缓存：同一 roomId 下的所有 map 在一次调用中只查询一次（通过调用方传入的 [allMaps] 避免 N+1）。
     */
    private fun buildHierarchicalMapName(
        mapId: String,
        allMaps: Map<String, RoomMapEntity>
    ): String {
        val visited = mutableListOf<String>()
        var currentId: String? = mapId
        // 防无限循环（环形引用保护）
        val seen = mutableSetOf<String>()
        while (currentId != null && seen.add(currentId)) {
            val map = allMaps[currentId] ?: break
            visited.add(map.mapName)
            currentId = map.parentMapId
        }
        // 检测到环形引用时记录警告
        if (currentId != null && !seen.add(currentId)) {
            AppLogger.w(TAG, "buildHierarchicalMapName: 检测到环形 parentMapId 引用! mapId=$mapId, cycleAt=$currentId, chain=${visited.joinToString("→")}")
        }
        return if (visited.isNotEmpty()) visited.reversed().joinToString("-")
        else {
            // 回退：mapId 不在 allMaps 中，返回空字符串（调用方应处理）
            AppLogger.w(TAG, "buildHierarchicalMapName: mapId=$mapId 未在 allMaps 中找到")
            ""
        }
    }

    /**
     * 按名称解析目标地图，支持层级格式 + 双向模糊匹配。
     *
     * 解析优先级（从高到低）：
     * 1. 精确全名匹配：对所有场景地图构建层级名，与 target 精确 equal（大小写不敏感）
     * 2. 层级格式拆分：target 含 "-" → 拆分为 (city, place)，先找根地图再在子级匹配
     * 3. 双向模糊匹配：层级名 vs target、mapName vs target 的双向 contains
     * 4. 单名 LIKE 回退：现有逻辑 `LIKE '%target%'`，保持向后兼容
     *
     * @return 匹配的 [RoomMapEntity]，未找到返回 null
     */
    private suspend fun resolveMapByName(
        roomId: String,
        sceneId: String,
        target: String,
        preloadedMaps: Map<String, RoomMapEntity>? = null  // 调用方可预加载，避免重复查询
    ): Pair<RoomMapEntity, Map<String, RoomMapEntity>>? {
        if (target.isBlank()) return null

        // 加载当前场景 + 模板层全部地图（一次查询，避免 N+1）
        val allMaps = preloadedMaps ?: try {
            (roomMapRepo.getByRoomAndScene(roomId, sceneId) +
             roomMapRepo.getByRoomAndScene(roomId, ""))
                .distinctBy { it.mapId }
                .associateBy { it.mapId }
        } catch (_: Exception) { emptyMap() }
        if (allMaps.isEmpty()) return null

        // ── 优先级1: 精确全名匹配 ──
        for ((_, map) in allMaps) {
            val hierName = buildHierarchicalMapName(map.mapId, allMaps)
            if (hierName.equals(target, ignoreCase = true)) {
                AppLogger.d(TAG, "resolveMapByName[1-精确]: 「$target」→ mapId=${map.mapId}, hierName=$hierName")
                return map to allMaps
            }
        }

        // ── 优先级2: 层级格式拆分（"幽暗森林-渔村" → 根=幽暗森林, 子=渔村） ──
        val dashIdx = target.indexOf('-')
        if (dashIdx > 0) {
            val city = target.substring(0, dashIdx).trim()
            val place = target.substring(dashIdx + 1).trim()
            // 找根地图：按 city 模糊匹配，优先 parentMapId==null
            val cityMap = allMaps.values.find {
                it.parentMapId == null &&
                (it.mapName.equals(city, ignoreCase = true) ||
                 it.mapName.contains(city, ignoreCase = true) ||
                 city.contains(it.mapName, ignoreCase = true))
            } ?: allMaps.values.find {
                it.mapName.contains(city, ignoreCase = true) ||
                city.contains(it.mapName, ignoreCase = true)
            }
            if (cityMap != null) {
                // 在根地图下找子地图
                val childMap = allMaps.values.find {
                    it.parentMapId == cityMap.mapId &&
                    (it.mapName.equals(place, ignoreCase = true) ||
                     it.mapName.contains(place, ignoreCase = true) ||
                     place.contains(it.mapName, ignoreCase = true))
                }
                if (childMap != null) {
                    AppLogger.d(TAG, "resolveMapByName[2-层级]: 「$target」→ mapId=${childMap.mapId}, parent=${cityMap.mapName}")
                    return childMap to allMaps
                }
                // place 没匹配到子地图，target 可能就是根地图本身（如 "幽暗森林-渔村" 但 maps 中 "幽暗森林" 是根、"渔村" 是子也匹配不上）
                // 降级：把 place 当作独立搜索词在其他根地图下找
                val otherChild = allMaps.values.find {
                    it.parentMapId != null &&
                    (it.mapName.equals(place, ignoreCase = true) ||
                     it.mapName.contains(place, ignoreCase = true) ||
                     place.contains(it.mapName, ignoreCase = true))
                }
                if (otherChild != null) {
                    AppLogger.d(TAG, "resolveMapByName[2-层级/跨根]: 「$target」→ mapId=${otherChild.mapId}")
                    return otherChild to allMaps
                }
            }
        }

        // ── 优先级3: 双向模糊匹配 ──
        for ((_, map) in allMaps) {
            val hierName = buildHierarchicalMapName(map.mapId, allMaps)
            if (hierName.contains(target, ignoreCase = true) ||
                target.contains(hierName, ignoreCase = true) ||
                target.contains(map.mapName, ignoreCase = true) ||
                map.mapName.contains(target, ignoreCase = true)) {
                AppLogger.d(TAG, "resolveMapByName[3-模糊]: 「$target」→ mapId=${map.mapId}, hierName=$hierName")
                return map to allMaps
            }
        }

        // ── 优先级4: 单名 LIKE 回退 ──
        val likeResult = try {
            roomMapRepo.getAll(roomId = roomId, mapName = target, limit = 1).firstOrNull()
        } catch (_: Exception) { null }
        if (likeResult != null) {
            AppLogger.d(TAG, "resolveMapByName[4-LIKE]: 「$target」→ mapId=${likeResult.mapId}")
        }
        return likeResult?.let { it to allMaps }
    }

    // ==================== 回合快照 ====================

    /**
     * 拍摄回合快照：序列化当前用户完整状态并持久化（从 PlayerStateCache + tasks）
     *
     * 在每次 ReAct 循环执行前调用，保存 player_snapshot + tasks 的完整副本。
     *
     * @return 快照 ID，失败时返回 null
     */
    suspend fun takeSnapshot(userId: String, roomId: String, sceneId: String): String? {
        return try {
            // playerCache 未初始化时跳过拍摄（首轮或 resetRoom 后）
            val cache = playerCache
            if (cache == null) {
                AppLogger.w(TAG, "takeSnapshot: playerCache 未初始化，跳过拍摄")
                return null
            }
            // 1. 读取当前状态（从 PlayerStateCache + tasks）
            val playerStateJson = cache.toSnapshot()
            val tasks = roomRoleTaskRepo.getAll(roomId = roomId, sceneId = sceneId, roleId = userId)
            val tasksJson = tasksToJsonArray(tasks).toString()

            // 1.5 世界独立运转推进态（actor_schemes）快照：room 级可变状态，
            // 非 per-record（revokeAiMessage 级联删不到），必须随回合快照一起拍才能回滚。
            val actorSchemesJson = try {
                val schemes = actorSchemeRepo?.getSchemes(roomId).orEmpty()
                if (schemes.isEmpty()) null else actorSchemesToJson(schemes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "takeSnapshot: 读取 actor_schemes 失败（跳过快照该字段）: ${e.message}")
                null
            }

            // 1.6 完整副本推进态快照：仅拍未完结（PENDING/ACTIVE），已完结属历史不参与回滚。
            // 与 actor_schemes 不同：空未完结存 "[]" 而非 null——「快照时刻无副本」是有意义的结构状态
            // （副本已完成待生成下一副本），恢复时须清掉快照之后重生成的副本，null 仅保留给旧快照。
            val dungeonJson = try {
                val unfinished = dungeonRepo?.getUnfinishedByRoom(roomId).orEmpty()
                dungeonsToJson(unfinished)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "takeSnapshot: 读取副本失败（跳过快照该字段）: ${e.message}")
                null
            }

            // 1.7 金手指推进态快照：整行（含 revealed_layers 进度）拍摄。
            // 无金手指存 null（跳过语义）：金手指行 room 级常驻，发现前的旧快照保持旧行为；
            // 快照之后才发现的金手指不因重回清场——首轮种子会经 6.5c 幂等闸重新对齐，中途解锁进度
            // 允许超前（与撤回不回滚本表口径一致）。
            val goldenFingerJson = try {
                goldenFingerRepo?.getByRoom(roomId)?.let { goldenFingerToJson(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "takeSnapshot: 读取金手指失败（跳过快照该字段）: ${e.message}")
                null
            }

            // 1.8 全书大纲推进态快照：整行（含 currentRegionIndex 地区指针）拍摄。
            // 无大纲存 null（跳过语义，口径同金手指）：大纲内容是静态结构层，仅地区指针可变，
            // 快照之后才生成的大纲不因重回清场——Phase 6.9 幂等闸与 Phase 7 region_action 判定自愈，进度允许超前。
            val outlineJson = try {
                worldOutlineRepo?.getByRoom(roomId)?.let { outlineToJson(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "takeSnapshot: 读取全书大纲失败（跳过快照该字段）: ${e.message}")
                null
            }

            // 2. 确定回合序号
            val latestSnapshot = roomAdventureSnapshotRepo.getLatest(userId, roomId, sceneId)
            val turnSequence = (latestSnapshot?.turnSequence ?: 0) + 1

            // 3. 创建快照实体
            val snapshot = RoomAdventureSnapshotEntity(
                snapshotId = "",
                userId = userId,
                roomId = roomId,
                sceneId = sceneId,
                turnSequence = turnSequence,
                adventureSnapshot = playerStateJson,
                assetsSnapshot = "",
                tasksSnapshot = tasksJson,
                actorSchemesSnapshot = actorSchemesJson,
                dungeonSnapshot = dungeonJson,
                goldenFingerSnapshot = goldenFingerJson,
                outlineSnapshot = outlineJson
            )

            // 4. 持久化并清理旧快照
            val created = roomAdventureSnapshotRepo.create(snapshot)
            cleanupSnapshots(userId, roomId, sceneId, keepCount = 20)
            AppLogger.d(TAG, "回合快照已拍摄: snapshotId=${created.snapshotId}, turnSequence=$turnSequence, tasks=${tasks.size}, actorSchemes=${actorSchemesJson != null}, dungeons=${dungeonJson != null}, outline=${outlineJson != null}")
            created.snapshotId
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e(TAG, "拍摄回合快照失败", e)
            null
        }
    }

    /**
     * 恢复回合快照：从快照还原用户完整状态
     *
     * 流程（已适配 PlayerStateCache）：
     * 1. 读取快照
     * 2. 从 adventureSnapshot 文本重建 PlayerStateCache
     * 3. 恢复任务（从快照 tasksSnapshot）
     * 4. 恢复世界独立运转推进态（从快照 actorSchemesSnapshot，整表重写该房间 actor_schemes）
     * 5. 删除该快照之后的所有快照
     *
     * @return 是否恢复成功
     */
    suspend fun restoreSnapshot(snapshotId: String): Boolean {
        return try {
            val snapshot = roomAdventureSnapshotRepo.getById(snapshotId)
                ?: run {
                    AppLogger.w(TAG, "恢复快照失败: 快照 $snapshotId 不存在")
                    return false
                }

            val userId = snapshot.userId
            val roomId = snapshot.roomId
            val sceneId = snapshot.sceneId

            // 1. 从快照文本重建 PlayerStateCache
            if (snapshot.adventureSnapshot.isNotBlank()) {
                val cache = playerCache ?: PlayerStateCache()
                cache.loadFromSnapshot(snapshot.adventureSnapshot)
                if (playerCache == null) {
                    // 如果 RoomAdventureService 还没有 playerCache，直接设置
                    playerCache = cache
                }
            }

            // 2. 恢复任务
            if (snapshot.tasksSnapshot.isNotBlank()) {
                val currentTasks = roomRoleTaskRepo.getAll(roomId = roomId, sceneId = sceneId, roleId = userId)
                currentTasks.forEach { task ->
                    roomRoleTaskRepo.deleteById(task.taskId)
                }
                val tasks = jsonToTaskEntities(snapshot.tasksSnapshot)
                tasks.forEach { task ->
                    roomRoleTaskRepo.save(task)
                }
            }

            // 3. 恢复世界独立运转推进态（actor_schemes）：整表重写回快照时的状态。
            // 关键：慢速重回（上一轮 6.5 提取已完成）时此表仍是 N 轮推进态，不随 revoke 级联回滚，
            // 若不恢复，导演 D 下一轮读到「提前一轮」的谋划基线 → 二次推进。
            // 旧快照（迁移前）该字段为 null → 跳过，保持旧行为。
            if (!snapshot.actorSchemesSnapshot.isNullOrBlank()) {
                try {
                    val schemes = jsonToActorSchemes(snapshot.actorSchemesSnapshot)
                    if (schemes.isEmpty()) {
                        // 防御：快照文本存在但解析出空列表（takeSnapshot 空表存 null 而非 "[]"，此处只可能来自异常路径）——
                        // 跳过恢复，避免误把整表清空（与「无快照字段」同语义，宁可不回滚也不制造世界失忆）
                        AppLogger.w(TAG, "恢复 actor_schemes 跳过：快照解析为空列表")
                    } else {
                        actorSchemeRepo?.let { repo ->
                            repo.restoreSchemes(roomId, schemes)
                            AppLogger.d(TAG, "回合快照已恢复 actor_schemes: 整表重写 ${schemes.size} 条")
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 恢复失败不回滚主流程：快照恢复成功但 actor_schemes 未回滚，仅日志告警
                    AppLogger.w(TAG, "恢复 actor_schemes 失败（主流程继续）: ${e.message}")
                }
            }

            // 3.5 恢复完整副本推进态：未完结副本整表重写回快照时的状态。
            // 与 actor_schemes 的「null 跳过」口径差异：拍摄时空未完结存 "[]"（非 null）——
            // 「快照时刻无副本」须清掉快照之后重生成的副本（结构回滚），null 仅来自旧快照，跳过保持旧行为。
            if (!snapshot.dungeonSnapshot.isNullOrBlank()) {
                try {
                    val dungeons = jsonToDungeons(snapshot.dungeonSnapshot)
                    if (dungeons != null) {
                        dungeonRepo?.restoreDungeon(roomId, dungeons)
                        AppLogger.d(TAG, "回合快照已恢复副本: 未完结 ${dungeons.size} 条")
                    } else {
                        AppLogger.w(TAG, "恢复副本跳过：快照文本解析失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 恢复失败不回滚主流程：仅日志告警
                    AppLogger.w(TAG, "恢复副本失败（主流程继续）: ${e.message}")
                }
            }

            // 3.6 恢复金手指推进态：整行重写回快照时的状态（revealed_layers 进度回滚）。
            // 口径：快照字段 null（旧快照或快照时刻尚未发现金手指）→ 跳过不清场，
            // 发现前快照的重回依赖 6.5c 幂等闸与 6.5d 获得链自愈，进度允许超前（与撤回口径一致）。
            if (!snapshot.goldenFingerSnapshot.isNullOrBlank()) {
                try {
                    val goldenFinger = jsonToGoldenFinger(snapshot.goldenFingerSnapshot)
                    if (goldenFinger != null) {
                        goldenFingerRepo?.restoreGoldenFinger(roomId, goldenFinger)
                        AppLogger.d(TAG, "回合快照已恢复金手指: status=${goldenFinger.status}, revealed=${goldenFinger.revealedLayers}")
                    } else {
                        AppLogger.w(TAG, "恢复金手指跳过：快照文本解析失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 恢复失败不回滚主流程：仅日志告警
                    AppLogger.w(TAG, "恢复金手指失败（主流程继续）: ${e.message}")
                }
            }

            // 3.7 恢复全书大纲推进态：整行重写回快照时的状态（currentRegionIndex 地区指针回滚）。
            // 口径：快照字段 null（旧快照或快照时刻尚无大纲）→ 跳过不清场，
            // 进度允许超前（与金手指口径一致）；Phase 7 region_action 判定按实际剧情自愈指针。
            if (!snapshot.outlineSnapshot.isNullOrBlank()) {
                try {
                    val outline = jsonToOutline(snapshot.outlineSnapshot)
                    if (outline != null) {
                        worldOutlineRepo?.restoreOutline(roomId, outline)
                        AppLogger.d(TAG, "回合快照已恢复全书大纲: status=${outline.status}, regionIndex=${outline.currentRegionIndex}")
                    } else {
                        AppLogger.w(TAG, "恢复全书大纲跳过：快照文本解析失败")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 恢复失败不回滚主流程：仅日志告警
                    AppLogger.w(TAG, "恢复全书大纲失败（主流程继续）: ${e.message}")
                }
            }

            // 4. 删除该快照之后的所有快照
            roomAdventureSnapshotRepo.deleteNewerThan(userId, roomId, sceneId, snapshot.turnSequence)

            AppLogger.d(TAG, "回合快照已恢复: snapshotId=$snapshotId, turnSequence=${snapshot.turnSequence}")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e(TAG, "恢复回合快照失败", e)
            false
        }
    }

    /**
     * 清理旧快照，保留最近 [keepCount] 个
     */
    suspend fun cleanupSnapshots(userId: String, roomId: String, sceneId: String, keepCount: Int = 20) {
        try {
            val deleted = roomAdventureSnapshotRepo.deleteExcessSnapshots(userId, roomId, sceneId, keepCount)
            if (deleted > 0) {
                AppLogger.d(TAG, "清理旧快照: 删除 $deleted 条, userId=$userId, roomId=$roomId")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e(TAG, "清理旧快照失败", e)
        }
    }

    // ==================== 快照 JSON 序列化（tasks 仍需要） ====================

    private fun tasksToJsonArray(tasks: List<RoomRoleTaskEntity>): JSONArray {
        val arr = JSONArray()
        tasks.forEach { task ->
            arr.put(JSONObject().apply {
                put("taskId", task.taskId)
                put("roomId", task.roomId)
                put("sceneId", task.sceneId)
                put("roleId", task.roleId)
                put("publisherNpc", task.publisherNpc ?: "")
                put("taskName", task.taskName)
                put("taskType", task.taskType ?: "")
                put("taskDesc", task.taskDesc ?: "")
                put("taskReward", task.taskReward ?: "")
                put("taskStatus", task.taskStatus ?: "")
                put("taskPenalty", task.taskPenalty ?: "")
                put("completeCondition", task.completeCondition ?: "")
                put("createdAt", task.createdAt)
                put("updatedAt", task.updatedAt)
            })
        }
        return arr
    }

    private fun jsonToTaskEntities(json: String): List<RoomRoleTaskEntity> {
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                RoomRoleTaskEntity(
                    taskId = obj.optString("taskId", ""),
                    roomId = obj.optString("roomId", ""),
                    sceneId = obj.optString("sceneId", ""),
                    roleId = obj.optString("roleId", ""),
                    publisherNpc = obj.optString("publisherNpc", "").ifBlank { null },
                    taskName = obj.optString("taskName", ""),
                    taskType = obj.optString("taskType", "").ifBlank { null },
                    taskDesc = obj.optString("taskDesc", "").ifBlank { null },
                    taskReward = obj.optString("taskReward", "").ifBlank { null },
                    taskStatus = obj.optString("taskStatus", "").ifBlank { null },
                    taskPenalty = obj.optString("taskPenalty", "").ifBlank { null },
                    completeCondition = obj.optString("completeCondition", "").ifBlank { null },
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                )
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "反序列化任务 JSON 失败", e)
            emptyList()
        }
    }

    // ==================== actor_schemes 快照序列化 ====================

    /** 序列化 actor_schemes 为 JSON 数组文本（全字段，供回合快照拍摄/恢复逐字段还原）。 */
    private fun actorSchemesToJson(schemes: List<ActorSchemeEntity>): String {
        val arr = JSONArray()
        schemes.forEach { s ->
            arr.put(JSONObject().apply {
                put("schemeId", s.schemeId)
                put("actorName", s.actorName)
                put("roomId", s.roomId)
                put("goal", s.goal)
                put("motive", s.motive ?: "")
                put("currentStep", s.currentStep)
                put("nextMove", s.nextMove)
                put("conflictWithPlayer", s.conflictWithPlayer)
                put("timeline", s.timeline)
                put("status", s.status)
                put("updatedRoundId", s.updatedRoundId)
                put("createdAt", s.createdAt)
                put("updatedAt", s.updatedAt)
            })
        }
        return arr.toString()
    }

    /** 反序列化 actor_schemes 快照文本；解析失败返回空列表（调用方据此跳过恢复）。 */
    private fun jsonToActorSchemes(json: String): List<ActorSchemeEntity> {
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ActorSchemeEntity(
                    schemeId = o.optString("schemeId", ""),
                    actorName = o.optString("actorName", ""),
                    roomId = o.optString("roomId", ""),
                    goal = o.optString("goal", ""),
                    motive = o.optString("motive", "").ifBlank { null },
                    currentStep = o.optString("currentStep", ""),
                    nextMove = o.optString("nextMove", ""),
                    conflictWithPlayer = o.optString("conflictWithPlayer", ""),
                    timeline = o.optString("timeline", ""),
                    status = o.optString("status", "ACTIVE"),
                    updatedRoundId = o.optLong("updatedRoundId", 0L),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "反序列化 actor_schemes 快照失败: ${e.message}")
            emptyList()
        }
    }

    // ==================== 副本快照序列化 ====================

    /**
     * 序列化未完结副本为 JSON 数组文本（全字段，供回合快照拍摄/恢复逐字段还原）。
     * 空列表返回 "[]" 而非 null：「快照时刻无副本」是有意义的结构状态，恢复时据此清场。
     */
    private fun dungeonsToJson(dungeons: List<AdventureDungeonEntity>): String {
        val arr = JSONArray()
        dungeons.forEach { d ->
            arr.put(JSONObject().apply {
                put("dungeonId", d.dungeonId)
                put("roomId", d.roomId)
                put("sceneId", d.sceneId)
                put("userId", d.userId)
                put("title", d.title)
                put("finalGoal", d.finalGoal)
                put("completionCriteria", d.completionCriteria)
                put("powerGuarantee", d.powerGuarantee ?: "")
                put("entryHook", d.entryHook ?: "")
                put("stagesJson", d.stagesJson)
                put("currentStageIndex", d.currentStageIndex)
                put("dungeonBrief", d.dungeonBrief)
                put("roundBudget", d.roundBudget)
                put("activatedRound", d.activatedRound ?: 0L)
                put("roundsUsed", d.roundsUsed)
                put("boundForeshadowId", d.boundForeshadowId ?: "")
                put("status", d.status)
                put("genreLabel", d.genreLabel)
                put("createdAt", d.createdAt)
                put("updatedAt", d.updatedAt)
            })
        }
        return arr.toString()
    }

    /**
     * 反序列化副本快照文本。
     * 返回 null 表示解析失败（调用方跳过恢复，宁可不回滚）；正常返回可为空列表（空列表=快照时刻无副本，恢复时清场）。
     */
    private fun jsonToDungeons(json: String): List<AdventureDungeonEntity>? {
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                AdventureDungeonEntity(
                    dungeonId = o.optString("dungeonId", ""),
                    roomId = o.optString("roomId", ""),
                    sceneId = o.optString("sceneId", ""),
                    userId = o.optString("userId", ""),
                    title = o.optString("title", ""),
                    finalGoal = o.optString("finalGoal", ""),
                    completionCriteria = o.optString("completionCriteria", ""),
                    powerGuarantee = o.optString("powerGuarantee", "").ifBlank { null },
                    entryHook = o.optString("entryHook", "").ifBlank { null },
                    stagesJson = o.optString("stagesJson", "[]"),
                    currentStageIndex = o.optInt("currentStageIndex", 0),
                    dungeonBrief = o.optString("dungeonBrief", ""),
                    roundBudget = o.optInt("roundBudget", 20),
                    activatedRound = o.optLong("activatedRound", 0L).takeIf { it > 0L },
                    roundsUsed = o.optInt("roundsUsed", 0),
                    boundForeshadowId = o.optString("boundForeshadowId", "").ifBlank { null },
                    status = o.optString("status", "ACTIVE"),
                    genreLabel = o.optString("genreLabel", ""),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "反序列化副本快照失败: ${e.message}")
            null
        }
    }

    /** 序列化金手指整行为快照文本（口径同 dungeonsToJson）。 */
    private fun goldenFingerToJson(g: com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity): String {
        return JSONObject().apply {
            put("goldenFingerId", g.goldenFingerId)
            put("roomId", g.roomId)
            put("sceneId", g.sceneId)
            put("name", g.name)
            put("form", g.form)
            put("functionBrief", g.functionBrief)
            put("sourceQuote", g.sourceQuote)
            put("mechanism", g.mechanism ?: "")
            put("uniqueness", g.uniqueness ?: "")
            put("limits", g.limits ?: "")
            put("growthPath", g.growthPath ?: "")
            put("hook", g.hook ?: "")
            put("layersJson", g.layersJson)
            put("revealedLayers", g.revealedLayers)
            put("status", g.status)
            put("sourceRound", g.sourceRound ?: 0L)
            put("createdAt", g.createdAt)
            put("updatedAt", g.updatedAt)
        }.toString()
    }

    /** 反序列化金手指快照文本；解析失败返回 null（恢复方跳过）。 */
    private fun jsonToGoldenFinger(json: String): com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity? {
        return try {
            val o = JSONObject(json)
            com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity(
                goldenFingerId = o.optString("goldenFingerId", ""),
                roomId = o.optString("roomId", ""),
                sceneId = o.optString("sceneId", ""),
                name = o.optString("name", ""),
                form = o.optString("form", ""),
                functionBrief = o.optString("functionBrief", ""),
                sourceQuote = o.optString("sourceQuote", ""),
                mechanism = o.optString("mechanism", "").ifBlank { null },
                uniqueness = o.optString("uniqueness", "").ifBlank { null },
                limits = o.optString("limits", "").ifBlank { null },
                growthPath = o.optString("growthPath", "").ifBlank { null },
                hook = o.optString("hook", "").ifBlank { null },
                layersJson = o.optString("layersJson", "[]"),
                revealedLayers = o.optInt("revealedLayers", 0),
                status = o.optString("status", "SEED"),
                sourceRound = o.optLong("sourceRound", 0L).takeIf { it > 0L },
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
            )
        } catch (e: Exception) {
            AppLogger.w(TAG, "反序列化金手指快照失败: ${e.message}")
            null
        }
    }

    /** 序列化全书大纲整行为快照文本（口径同 goldenFingerToJson）。 */
    private fun outlineToJson(o: com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity): String {
        return JSONObject().apply {
            put("outlineId", o.outlineId)
            put("roomId", o.roomId)
            put("sceneId", o.sceneId)
            put("userId", o.userId)
            put("title", o.title)
            put("globalEndpoint", o.globalEndpoint)
            put("protagonistAnchor", o.protagonistAnchor ?: "")
            put("regionsJson", o.regionsJson)
            put("mainLinesJson", o.mainLinesJson)
            put("currentRegionIndex", o.currentRegionIndex)
            put("status", o.status)
            put("genreLabel", o.genreLabel)
            put("createdAt", o.createdAt)
            put("updatedAt", o.updatedAt)
        }.toString()
    }

    /** 反序列化全书大纲快照文本；解析失败返回 null（恢复方跳过）。 */
    private fun jsonToOutline(json: String): com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity? {
        return try {
            val o = JSONObject(json)
            com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity(
                outlineId = o.optString("outlineId", ""),
                roomId = o.optString("roomId", ""),
                sceneId = o.optString("sceneId", ""),
                userId = o.optString("userId", ""),
                title = o.optString("title", ""),
                globalEndpoint = o.optString("globalEndpoint", ""),
                protagonistAnchor = o.optString("protagonistAnchor", "").ifBlank { null },
                regionsJson = o.optString("regionsJson", "[]"),
                mainLinesJson = o.optString("mainLinesJson", "[]"),
                currentRegionIndex = o.optInt("currentRegionIndex", 0),
                status = o.optString("status", "ACTIVE"),
                genreLabel = o.optString("genreLabel", ""),
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
            )
        } catch (e: Exception) {
            AppLogger.w(TAG, "反序列化全书大纲快照失败: ${e.message}")
            null
        }
    }

    // ==================== RAG 多粒度索引 ====================

    /**
     * 加载房间+场景下所有 RAG 索引片段（全量扫描用）。
     */
    suspend fun getAllRagCandidates(roomId: String, sceneId: String): List<RoomRagIndexEntity> =
        roomRagIndexRepo.getAllByRoomAndScene(roomId, sceneId)

    /** 按 dialogue_time 降序取最近的 RAG 候选（无关键词过滤时的截断查询） */
    suspend fun getRagCandidatesRecent(roomId: String, sceneId: String, limit: Int = 100): List<RoomRagIndexEntity> =
        roomRagIndexRepo.getRecentByRoomAndScene(roomId, sceneId, limit)

    /**
     * 关键词预筛：根据实体标签缩小候选集。
     */
    suspend fun getRagCandidatesByKeyword(
        roomId: String, sceneId: String,
        npcFilter: String, itemFilter: String,
        locationFilter: String, keywordFilter: String,
        limit: Int = 80
    ): List<RoomRagIndexEntity> =
        roomRagIndexRepo.getByKeywordPreFilter(roomId, sceneId, npcFilter, itemFilter, locationFilter, keywordFilter, limit)

    /** 批量保存 RAG 索引片段（NPC 记忆等外部来源） */
    suspend fun saveRagChunks(chunks: List<RoomRagIndexEntity>) =
        roomRagIndexRepo.saveAll(chunks)

    /**
     * 保存本轮关键语义片段到 [room_rag_index] 表。
     * 先删除本轮旧数据（幂等覆盖写入），再批量插入新片段。
     *
     * @param roomHistoryId 对话记录 ID
     * @param roomId 房间 ID
     * @param sceneId 场景 ID
     * @param chatNo 轮次序号
     * @param moments 3-6 个关键语义片段
     * @param embeddingService 向量化服务
     * @param dialogueTime 对话时间戳
     */
    suspend fun saveKeyMoments(
        roomHistoryId: Int,
        roomId: String,
        sceneId: String,
        chatNo: String,
        moments: List<com.ai.stargglechat.network.service.RoomAdventureCallService.KeyMoment>,
        embeddingService: com.ai.stargglechat.embedding.EmbeddingService?,
        dialogueTime: Long = System.currentTimeMillis(),
        dialogueRound: Long = 0L
    ) {
        if (moments.isEmpty()) return
        try {
            // ===== 现有逻辑（不变）：写入 RAG 多粒度语义索引 =====
            if (embeddingService != null) {
                roomRagIndexRepo.deleteByHistoryId(roomHistoryId)
                val entities = moments.mapNotNull { moment ->
                    if (moment.text.isBlank()) return@mapNotNull null
                    val vector = try {
                        embeddingService.embedDocument(moment.text.take(256))
                    } catch (_: Exception) { return@mapNotNull null }
                    val vectorStr = VectorCodec.encode(vector)
                    RoomRagIndexEntity(
                        chunkId = "",
                        roomHistoryId = roomHistoryId,
                        roomId = roomId,
                        sceneId = sceneId,
                        chatNo = chatNo,
                        chunkText = moment.text,
                        chunkType = moment.type,
                        npcNames = moment.npcs.takeIf { it.isNotBlank() },
                        locationTags = moment.location.takeIf { it.isNotBlank() },
                        itemTags = moment.items.takeIf { it.isNotBlank() },
                        keywords = moment.keywords.takeIf { it.isNotBlank() },
                        embeddingVector = vectorStr,
                        dialogueTime = dialogueTime
                    )
                }
                if (entities.isNotEmpty()) {
                    roomRagIndexRepo.saveAll(entities)
                    AppLogger.d(TAG, "RAG多粒度索引已保存: historyId=$roomHistoryId, chunks=${entities.size}")
                }
            }

            // ===== 新增逻辑：写入 entity_event_memory =====
            // 从所有 KeyMoment 中收集 entityEvents，去重后写入
            val allEntityEvents = moments.flatMap { moment ->
                moment.entityEvents.map { ee ->
                    EntityEventMemoryEntity(
                        eventId = "",
                        roomHistoryId = roomHistoryId,
                        roomId = roomId,
                        sceneId = sceneId,
                        chatNo = chatNo,
                        entityName = ee.entity,
                        entityType = ee.entityType,
                        eventSummary = ee.summary,
                        eventType = ee.type,
                        dialogueRound = dialogueRound
                    )
                }
            }.distinctBy { "${it.entityName}|${it.eventSummary}|${it.eventType}" }

            if (allEntityEvents.isNotEmpty()) {
                entityEventMemoryRepo.deleteByHistoryId(roomHistoryId)
                entityEventMemoryRepo.saveEvents(allEntityEvents)
                AppLogger.d(TAG, "实体事件记忆已保存: historyId=$roomHistoryId, events=${allEntityEvents.size}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "保存RAG多粒度索引失败: ${e.message}")
        }
    }

    /**
     * 解析用户当前输入中的场景实体，用于关键词预筛。
     * 基于当前场景存活的 NPC 名、用户资产中的物品名、场景描述中的地点名做字符串匹配。
     *
     * @return ParsedQuery 包含提取的实体和扩展关键词
     */
    suspend fun parseQueryEntities(
        userMessage: String,
        roomId: String,
        sceneId: String,
        userId: String
    ): ParsedQuery {
        if (userMessage.length < 2) return ParsedQuery("", "", "", "")

        // 1. 加载场景存活 NPC 名称
        val npcNames = try {
            getRoleInfosByRoomAndScene(roomId, sceneId)
                .mapNotNull { it.roleName.takeIf { n -> n.isNotBlank() } }
                .distinct()
        } catch (_: Exception) { emptyList() }

        // 2. 加载用户资产中的物品名（从 PlayerStateCache）
        val itemNames = playerCache?.assets?.mapNotNull { it.name.takeIf { n -> n.isNotBlank() } }?.distinct()
            ?: emptyList()

        // 3. 从场景描述中提取地点（简单分词 + 常见地名后缀）
        val locationNames = mutableListOf<String>()
        try {
            val sceneDesc = roomMapRepo.getByRoomId(roomId)
                .firstOrNull()?.mapDesc
            sceneDesc?.let { desc ->
                val suffixes = listOf("城","镇","村","店","铺","堡","塔","庙","寺","林","山","洞","河","湖","海","谷","原","野","路","街","巷","门","厅","室","院","府","宫","殿","墓","窟")
                for (suffix in suffixes) {
                    val re = Regex("[\\u4e00-\\u9fa5]{1,4}$suffix")
                    re.findAll(desc).forEach { match ->
                        locationNames.add(match.value)
                    }
                }
            }
        } catch (_: Exception) { /* ignore */ }

        // 4. 在当前用户输入中匹配
        val matchedNpcs = npcNames.filter { n -> userMessage.contains(n) }
        val matchedItems = itemNames.filter { i -> userMessage.contains(i) }
        val matchedLocations = locationNames.filter { l -> userMessage.contains(l) }

        // 5. 生成扩展关键词（结合实体的同义/关联词）
        val keywords = buildString {
            append(userMessage.take(30))
            matchedNpcs.forEach { append(",$it") }
            matchedItems.forEach { append(",$it") }
        }

        return ParsedQuery(
            npcFilter = matchedNpcs.joinToString(","),
            itemFilter = matchedItems.joinToString(","),
            locationFilter = matchedLocations.joinToString(","),
            keywordFilter = keywords
        )
    }

    // ==================== 场景数据清理 ====================

    /**
     * 删除场景关联的所有冒险运行时数据（对话历史除外，由调用方自行处理）。
     *
     * 覆盖 9 张表：任务、资产、快照、用户冒险状态、成员场景数据、
     * NPC 信息、NPC 交互记忆、RAG 多粒度语义索引、实体事件记忆。
     */
    suspend fun cleanupSceneAdventureData(userId: String, roomId: String, sceneId: String) {
        try { roomRoleTaskRepo.deleteByRoomAndScene(roomId, sceneId) } catch (_: Exception) {}
        try { roomAdventureSnapshotRepo.deleteByUserRoomScene(userId, roomId, sceneId) } catch (_: Exception) {}
        try { deleteRoleInfosByRoomAndSceneAsync(roomId, sceneId) } catch (_: Exception) {}
        try { roomMapRoleMemoryRepo.deleteByRoomAndScene(roomId, sceneId) } catch (_: Exception) {}
        try { roomRagIndexRepo.deleteByRoomAndScene(roomId, sceneId) } catch (_: Exception) {}
        try { entityEventMemoryRepo.deleteByRoomAndScene(roomId, sceneId) } catch (_: Exception) {}
        try { foreshadowingRepo.deleteByRoomAndScene(roomId, sceneId) } catch (_: Exception) {}
        try { roomMapRepo.deleteByRoomAndScene(roomId, sceneId) } catch (_: Exception) {}
        // 清空内存缓存，防止下轮复用旧状态
        playerCache = null
    }

    /**
     * 查询解析结果：从用户输入中提取的场景实体，用于 SQL 关键词预筛
     */
    data class ParsedQuery(
        val npcFilter: String,
        val itemFilter: String,
        val locationFilter: String,
        val keywordFilter: String
    )
}
