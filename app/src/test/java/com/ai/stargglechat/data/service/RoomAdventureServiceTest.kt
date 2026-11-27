package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.adventure.*
import com.ai.stargglechat.data.repository.RoomMemberRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.adventure.*
import com.ai.stargglechat.network.service.RoomAdventureCallService
import io.mockk.*
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class RoomAdventureServiceTest {

    // ==================== 依赖 ====================

    private lateinit var roomMapRepo: RoomMapRepository
    private lateinit var roomMapRoleInfoRepo: RoomMapRoleInfoRepository
    private lateinit var roomMapRoleMemoryRepo: RoomMapRoleMemoryRepository
    private lateinit var roomRagIndexRepo: RoomRagIndexRepository
    private lateinit var entityEventMemoryRepo: EntityEventMemoryRepository
    private lateinit var foreshadowingRepo: ForeshadowingRepository
    private lateinit var roomRoleTaskRepo: RoomRoleTaskRepository
    private lateinit var roomMemberRepo: RoomMemberRepository
    private lateinit var roomAdventureSnapshotRepo: RoomAdventureSnapshotRepository
    private lateinit var roleCardRepo: RoleCardRepository
    private lateinit var actorSchemeRepo: com.ai.stargglechat.data.repository.adventure.ActorSchemeRepository
    private lateinit var worldOutlineRepo: WorldOutlineRepository

    private lateinit var service: RoomAdventureService

    // 测试常量
    private val userId = "user_001"
    private val roomId = "room_001"
    private val sceneId = "scene_001"

    @Before
    fun setUp() {
        mockkObject(AppLogger)
        every { AppLogger.d(any(), any()) } just runs
        every { AppLogger.e(any(), any(), any()) } just runs
        every { AppLogger.e(any(), any()) } just runs
        every { AppLogger.w(any(), any()) } just runs
        every { AppLogger.w(any(), any(), any()) } just runs

        roomMapRepo = mockk(relaxed = true)
        roomMapRoleInfoRepo = mockk(relaxed = true)
        roomMapRoleMemoryRepo = mockk(relaxed = true)
        roomRagIndexRepo = mockk(relaxed = true)
        entityEventMemoryRepo = mockk(relaxed = true)
        foreshadowingRepo = mockk(relaxed = true)
        roomRoleTaskRepo = mockk(relaxed = true)
        roomMemberRepo = mockk(relaxed = true)
        roomAdventureSnapshotRepo = mockk(relaxed = true)
        roleCardRepo = mockk(relaxed = true)
        actorSchemeRepo = mockk(relaxed = true)
        worldOutlineRepo = mockk(relaxed = true)

        service = RoomAdventureService(
            roomMapRepo = roomMapRepo,
            roomMapRoleInfoRepo = roomMapRoleInfoRepo,
            roomMapRoleMemoryRepo = roomMapRoleMemoryRepo,
            roomRagIndexRepo = roomRagIndexRepo,
            entityEventMemoryRepo = entityEventMemoryRepo,
            foreshadowingRepo = foreshadowingRepo,
            roomRoleTaskRepo = roomRoleTaskRepo,
            roomMemberRepo = roomMemberRepo,
            roomAdventureSnapshotRepo = roomAdventureSnapshotRepo,
            roleCardRepo = roleCardRepo,
            actorSchemeRepo = actorSchemeRepo,
            worldOutlineRepo = worldOutlineRepo
        )

        // 注入 PlayerStateCache 以替代旧表
        service.playerCache = PlayerStateCache().apply {
            nowMapId = "map_village"
            nowMapName = "新手村"
            healthStatus = "健康"
            powerDescription = "5"
            wealthDescription = "100"
        }
    }

    @After
    fun tearDown() {
        clearAllMocks()
        unmockkObject(AppLogger)
    }

    // ==================== 测试数据工厂 ====================

    private fun testMap(mapId: String, mapName: String, mapLevel: Int = 1, mapDesc: String? = null) =
        RoomMapEntity(
            mapId = mapId, roomId = roomId, mapName = mapName,
            mapLevel = mapLevel, mapDesc = mapDesc
        )

    private fun testTask(taskId: String, taskName: String, taskStatus: String? = "进行中", taskReward: String? = null) =
        RoomRoleTaskEntity(
            taskId = taskId, roomId = roomId, sceneId = sceneId, roleId = userId,
            taskName = taskName, taskStatus = taskStatus, taskReward = taskReward,
            publisherNpc = "村长"
        )

    // ==================== applyWorldUpdate: move ====================

    @Test
    fun `move updates cache and returns map context`() = runTest {
        val targetMap = testMap("map_forest", "迷雾森林", mapLevel = 3, mapDesc = "阴暗的森林")

        coEvery { roomMapRepo.getByRoomAndScene(roomId = roomId, sceneId = sceneId) } returns listOf(targetMap)

        val result = service.applyWorldUpdate("move", "迷雾森林", null, userId, roomId, sceneId)

        assertTrue("Result must contain map name", result.contains("迷雾森林"))
        assertTrue("Result must contain movement confirmation", result.contains("已移动到"))
        assertEquals("map_forest", service.playerCache?.nowMapId)
    }

    @Test
    fun `move to nonexistent map returns error`() = runTest {
        coEvery { roomMapRepo.getByRoomAndScene(roomId = roomId, sceneId = sceneId) } returns listOf(testMap("map_village", "新手村"))

        val result = service.applyWorldUpdate("move", "不存在的地图", null, userId, roomId, sceneId)

        assertTrue("Result must indicate map not found", result.contains("未找到地图"))
    }

    // ==================== applyWorldUpdate: add_item ====================

    @Test
    fun `addItem creates asset in cache`() = runTest {
        val result = service.applyWorldUpdate("add_item", "铁剑", null, userId, roomId, sceneId)

        assertTrue("Result must mention item acquisition", result.contains("获得了"))
        assertTrue("Result must contain item name", result.contains("铁剑"))
        assertTrue("Item must be in cache", service.playerCache?.hasAsset("铁剑") == true)
    }

    @Test
    fun `addItem with explicit quantity`() = runTest {
        val result = service.applyWorldUpdate("add_item", "金币", "100", userId, roomId, sceneId)

        assertTrue("Result must mention item acquisition", result.contains("获得了"))
        assertTrue("Result must contain item name", result.contains("金币"))
    }

    // ==================== applyWorldUpdate: remove_item ====================

    @Test
    fun `removeItem deletes matching asset from cache`() = runTest {
        service.playerCache?.addAsset("铁剑", "item", 1)

        val result = service.applyWorldUpdate("remove_item", "铁剑", null, userId, roomId, sceneId)

        assertTrue("Result must mention item removal", result.contains("失去了"))
        assertFalse("Item must be removed from cache", service.playerCache?.hasAsset("铁剑") == true)
    }

    @Test
    fun `removeItem not found returns error`() = runTest {
        val result = service.applyWorldUpdate("remove_item", "龙鳞", null, userId, roomId, sceneId)

        assertTrue("Result must indicate item not found", result.contains("未找到物品"))
    }

    // ==================== applyWorldUpdate: equip ====================

    @Test
    fun `equip adds equipment to cache`() = runTest {
        val result = service.applyWorldUpdate("equip", "铁剑", "攻击+10", userId, roomId, sceneId)

        assertTrue("Result must mention equipment change", result.contains("装备变更"))
    }

    // ==================== applyWorldUpdate: complete_task ====================

    @Test
    fun `completeTask marks task as completed and lists remaining`() = runTest {
        val task1 = testTask("task_1", "击败野狼", taskReward = "100金币")
        val task2 = testTask("task_2", "收集药草")
        coEvery { roomRoleTaskRepo.getAll(roomId = roomId, sceneId = sceneId, roleId = userId) } returns listOf(task1, task2)
        coEvery { roomRoleTaskRepo.update(any()) } just runs

        val result = service.applyWorldUpdate("complete_task", "击败野狼", null, userId, roomId, sceneId)

        assertTrue("Result must mention completion", result.contains("已完成"))
        assertTrue("Result must mention reward", result.contains("100金币"))
        assertTrue("Result must list remaining task", result.contains("收集药草"))
    }

    @Test
    fun `completeTask not found returns error`() = runTest {
        coEvery { roomRoleTaskRepo.getAll(roomId = roomId, sceneId = sceneId, roleId = userId) } returns emptyList()

        val result = service.applyWorldUpdate("complete_task", "不存在的任务", null, userId, roomId, sceneId)

        assertTrue("Result must indicate task not found", result.contains("未找到任务"))
    }

    @Test
    fun `completeTask with no remaining tasks shows appropriate message`() = runTest {
        val task1 = testTask("task_1", "唯一任务", taskReward = "称号")
        coEvery { roomRoleTaskRepo.getAll(roomId = roomId, sceneId = sceneId, roleId = userId) } returns listOf(task1)
        coEvery { roomRoleTaskRepo.update(any()) } just runs

        val result = service.applyWorldUpdate("complete_task", "唯一任务", null, userId, roomId, sceneId)

        assertTrue("Result must mention no more tasks", result.contains("没有其他可接任务"))
    }

    // ==================== applyWorldUpdate: update_health ====================

    @Test
    fun `updateHealth changes health status in cache`() = runTest {
        val result = service.applyWorldUpdate("update_health", "", "轻伤", userId, roomId, sceneId)

        assertTrue("Result must contain new health status", result.contains("轻伤"))
        assertEquals("轻伤", service.playerCache?.healthStatus)
    }

    // ==================== applyWorldUpdate: update_wealth_description ====================

    @Test
    fun `updateWealthDescription changes wealth in cache`() = runTest {
        val result = service.applyWorldUpdate("update_wealth_description", "", "{\"description\":\"500金币\"}", userId, roomId, sceneId)

        assertTrue("Result must contain wealth update", result.contains("500金币"))
    }

    // ==================== applyWorldUpdate: update_power_description ====================

    @Test
    fun `updatePowerDescription changes power in cache`() = runTest {
        val result = service.applyWorldUpdate("update_power_description", "", "{\"description\":\"筑基期三层\"}", userId, roomId, sceneId)

        assertTrue("Result must contain power update", result.contains("筑基期三层"))
    }

    // ==================== applyWorldUpdate: unknown action ====================

    @Test
    fun `unknown action returns error message`() = runTest {
        val result = service.applyWorldUpdate("fly", "天空", null, userId, roomId, sceneId)

        assertTrue("Result must mention unknown action", result.contains("未知操作类型"))
        assertTrue("Result must list supported actions", result.contains("move"))
    }


    // ==================== initPlayerStateFromSnapshot ====================

    @Test
    fun `initPlayerStateFromSnapshot creates default state when snapshot is null`() = runTest {
        val firstMap = testMap("map_village", "初始之村")
        coEvery { roomMapRepo.getByRoomId(roomId) } returns listOf(firstMap)

        val cache = service.initPlayerStateFromSnapshot(roomId, null)

        assertEquals("初始之村", cache.nowMapName)
        assertEquals("map_village", cache.nowMapId)
        assertEquals("健康", cache.healthStatus)
        assertEquals(null, cache.powerDescription)
        assertEquals("0", cache.wealthDescription)
    }

    @Test
    fun `initPlayerStateFromSnapshot loads state from snapshot text`() = runTest {
        val snapshot = "位置: 迷雾森林 | 生命: 轻伤\n实力描述: 5 [炼气]\n财富描述: 500金币\n道具: 铁剑×1, 药水×3\n装备: 布甲"

        val cache = service.initPlayerStateFromSnapshot(roomId, snapshot)

        assertEquals("迷雾森林", cache.nowMapName)
        assertEquals("5 [炼气]", cache.powerDescription)  // 旧格式兼容：保留原文本
        assertEquals("轻伤", cache.healthStatus)
        assertEquals("500金币", cache.wealthDescription)
        assertTrue("Must have iron sword", cache.hasAsset("铁剑"))
        assertTrue("Must have potion", cache.hasAsset("药水"))
        assertTrue("Must have cloth armor", cache.hasAsset("布甲"))
    }

    // ==================== 回合快照：actor_schemes 随拍/随恢复 ====================

    private fun testScheme(actorName: String, step: String, status: String = "ACTIVE") =
        ActorSchemeEntity(
            schemeId = "scheme_$actorName",
            actorName = actorName,
            roomId = roomId,
            goal = "统一新手村",
            motive = "村庄利益",
            currentStep = step,
            nextMove = "招募更多成员",
            conflictWithPlayer = "",
            timeline = "2轮后",
            status = status,
            updatedRoundId = 100L,
            createdAt = 1000L,
            updatedAt = 2000L
        )

    @Test
    fun `takeSnapshot captures actor_schemes into snapshot`() = runTest {
        coEvery { actorSchemeRepo.getSchemes(roomId) } returns listOf(
            testScheme("村长", "已召集村民"),
            testScheme("匪帮", "已踩点", status = "DROPPED")
        )
        coEvery { roomAdventureSnapshotRepo.getLatest(userId, roomId, sceneId) } returns null
        coEvery { roomAdventureSnapshotRepo.create(any()) } answers {
            (it.invocation.args[0] as RoomAdventureSnapshotEntity).copy(snapshotId = "snap_1")
        }

        val id = service.takeSnapshot(userId, roomId, sceneId)

        assertEquals("snap_1", id)
        val captured = slot<RoomAdventureSnapshotEntity>()
        coVerify { roomAdventureSnapshotRepo.create(capture(captured)) }
        val json = captured.captured.actorSchemesSnapshot
        assertNotNull("actor_schemes 快照不应为空", json)
        assertTrue("快照应包含 ACTIVE 谋划", json!!.contains("村长"))
        assertTrue("快照应包含已收束谋划（整表捕获，非仅 ACTIVE）", json.contains("DROPPED"))
    }

    @Test
    fun `takeSnapshot writes null actor_schemes when repo empty`() = runTest {
        coEvery { actorSchemeRepo.getSchemes(roomId) } returns emptyList()
        coEvery { roomAdventureSnapshotRepo.getLatest(userId, roomId, sceneId) } returns null
        coEvery { roomAdventureSnapshotRepo.create(any()) } answers {
            (it.invocation.args[0] as RoomAdventureSnapshotEntity).copy(snapshotId = "snap_1")
        }

        service.takeSnapshot(userId, roomId, sceneId)

        val captured = slot<RoomAdventureSnapshotEntity>()
        coVerify { roomAdventureSnapshotRepo.create(capture(captured)) }
        assertNull("无 actor_schemes 时应存 null（恢复时跳过，兼容旧快照）", captured.captured.actorSchemesSnapshot)
    }

    @Test
    fun `restoreSnapshot restores actor_schemes to snapshot state`() = runTest {
        val snapshotEntity = RoomAdventureSnapshotEntity(
            snapshotId = "snap_1",
            userId = userId,
            roomId = roomId,
            sceneId = sceneId,
            turnSequence = 5,
            adventureSnapshot = "",
            assetsSnapshot = "",
            tasksSnapshot = "",
            actorSchemesSnapshot = "[{\"schemeId\":\"scheme_a\",\"actorName\":\"村长\",\"roomId\":\"$roomId\"," +
                    "\"goal\":\"统一新手村\",\"motive\":\"村庄利益\",\"currentStep\":\"已召集村民\",\"nextMove\":\"招募更多成员\"," +
                    "\"conflictWithPlayer\":\"\",\"timeline\":\"2轮后\",\"status\":\"ACTIVE\",\"updatedRoundId\":100," +
                    "\"createdAt\":1000,\"updatedAt\":2000}]"
        )
        coEvery { roomAdventureSnapshotRepo.getById("snap_1") } returns snapshotEntity

        val ok = service.restoreSnapshot("snap_1")

        assertTrue("快照恢复应成功", ok)
        val capturedSchemes = slot<List<ActorSchemeEntity>>()
        coVerify { actorSchemeRepo.restoreSchemes(roomId, capture(capturedSchemes)) }
        assertEquals(1, capturedSchemes.captured.size)
        val restored = capturedSchemes.captured.first()
        assertEquals("村长", restored.actorName)
        assertEquals("已召集村民", restored.currentStep)
        assertEquals(100L, restored.updatedRoundId)
        assertEquals(1000L, restored.createdAt)  // 逐字段还原（保留快照时的时间戳）
        coVerify { roomAdventureSnapshotRepo.deleteNewerThan(userId, roomId, sceneId, 5) }
    }

    @Test
    fun `restoreSnapshot skips actor_schemes for legacy snapshot without column`() = runTest {
        val snapshotEntity = RoomAdventureSnapshotEntity(
            snapshotId = "snap_legacy",
            userId = userId,
            roomId = roomId,
            sceneId = sceneId,
            turnSequence = 3,
            adventureSnapshot = "",
            assetsSnapshot = "",
            tasksSnapshot = "",
            actorSchemesSnapshot = null  // 迁移前旧快照
        )
        coEvery { roomAdventureSnapshotRepo.getById("snap_legacy") } returns snapshotEntity

        val ok = service.restoreSnapshot("snap_legacy")

        assertTrue(ok)
        coVerify(exactly = 0) { actorSchemeRepo.restoreSchemes(any(), any()) }
    }

    // ==================== 回合快照：全书大纲随拍/随恢复 ====================

    private fun testOutline(regionIndex: Int = 1) = AdventureWorldOutlineEntity(
        outlineId = "outline_1",
        roomId = roomId,
        sceneId = sceneId,
        userId = userId,
        title = "魔渊之路",
        globalEndpoint = "突破元婴",
        protagonistAnchor = "撞破采生被卷入",
        regionsJson = """[{"name":"青云城","tier":"练气档","factions":[],"core_event":"揭开采生案","end_condition":"采生案当众揭穿","exit":"前往黑石城"},{"name":"黑石城","tier":"筑基档","factions":[],"core_event":"端掉分坛","end_condition":"分坛覆灭","exit":"终局"}]""",
        mainLinesJson = """["血案线:青云城→黑石城"]""",
        currentRegionIndex = regionIndex,
        status = "ACTIVE"
    )

    @Test
    fun `takeSnapshot captures outline into snapshot`() = runTest {
        coEvery { worldOutlineRepo.getByRoom(roomId) } returns testOutline(regionIndex = 1)
        coEvery { roomAdventureSnapshotRepo.getLatest(userId, roomId, sceneId) } returns null
        coEvery { roomAdventureSnapshotRepo.create(any()) } answers {
            (it.invocation.args[0] as RoomAdventureSnapshotEntity).copy(snapshotId = "snap_1")
        }

        val id = service.takeSnapshot(userId, roomId, sceneId)

        assertEquals("snap_1", id)
        val captured = slot<RoomAdventureSnapshotEntity>()
        coVerify { roomAdventureSnapshotRepo.create(capture(captured)) }
        val json = captured.captured.outlineSnapshot
        assertNotNull("全书大纲快照不应为空", json)
        assertTrue("快照应包含大纲标题", json!!.contains("魔渊之路"))
        assertTrue("快照应包含地区指针（回滚的关键状态）", json.contains("\"currentRegionIndex\":1"))
    }

    @Test
    fun `takeSnapshot writes null outline when no outline row`() = runTest {
        coEvery { worldOutlineRepo.getByRoom(roomId) } returns null
        coEvery { roomAdventureSnapshotRepo.getLatest(userId, roomId, sceneId) } returns null
        coEvery { roomAdventureSnapshotRepo.create(any()) } answers {
            (it.invocation.args[0] as RoomAdventureSnapshotEntity).copy(snapshotId = "snap_1")
        }

        service.takeSnapshot(userId, roomId, sceneId)

        val captured = slot<RoomAdventureSnapshotEntity>()
        coVerify { roomAdventureSnapshotRepo.create(capture(captured)) }
        assertNull("无大纲时应存 null（旧快照/无大纲跳过恢复，口径同金手指）", captured.captured.outlineSnapshot)
    }

    @Test
    fun `restoreSnapshot restores outline to snapshot state`() = runTest {
        val snapshotEntity = RoomAdventureSnapshotEntity(
            snapshotId = "snap_1",
            userId = userId,
            roomId = roomId,
            sceneId = sceneId,
            turnSequence = 5,
            adventureSnapshot = "",
            assetsSnapshot = "",
            tasksSnapshot = "",
            outlineSnapshot = """{"outlineId":"outline_1","roomId":"$roomId","sceneId":"$sceneId","userId":"$userId",""" +
                    """"title":"魔渊之路","globalEndpoint":"突破元婴","protagonistAnchor":"",""" +
                    """"regionsJson":"[]","mainLinesJson":"[]","currentRegionIndex":0,"status":"ACTIVE","genreLabel":"",""" +
                    """"createdAt":1000,"updatedAt":2000}"""
        )
        coEvery { roomAdventureSnapshotRepo.getById("snap_1") } returns snapshotEntity

        val ok = service.restoreSnapshot("snap_1")

        assertTrue("快照恢复应成功", ok)
        val captured = slot<AdventureWorldOutlineEntity>()
        coVerify { worldOutlineRepo.restoreOutline(roomId, capture(captured)) }
        val restored = captured.captured
        assertEquals("魔渊之路", restored.title)
        assertEquals("地区指针回滚到快照时状态（regionIndex=0）", 0, restored.currentRegionIndex)
        assertEquals(1000L, restored.createdAt)
        coVerify { roomAdventureSnapshotRepo.deleteNewerThan(userId, roomId, sceneId, 5) }
    }

    @Test
    fun `restoreSnapshot skips outline for legacy snapshot without column`() = runTest {
        val snapshotEntity = RoomAdventureSnapshotEntity(
            snapshotId = "snap_legacy",
            userId = userId,
            roomId = roomId,
            sceneId = sceneId,
            turnSequence = 3,
            adventureSnapshot = "",
            assetsSnapshot = "",
            tasksSnapshot = "",
            outlineSnapshot = null  // 本特性上线前的旧快照
        )
        coEvery { roomAdventureSnapshotRepo.getById("snap_legacy") } returns snapshotEntity

        val ok = service.restoreSnapshot("snap_legacy")

        assertTrue(ok)
        coVerify(exactly = 0) { worldOutlineRepo.restoreOutline(any(), any()) }
    }

    // ==================== 地图查询 ====================

    @Test
    fun `getMapById returns matching map`() = runTest {
        val map = testMap("m1", "初始之村")
        coEvery { roomMapRepo.getById("m1") } returns map

        val result = service.getMapById("m1")

        assertNotNull(result)
        assertEquals("初始之村", result!!.mapName)
    }

    @Test
    fun `getSubMaps returns child maps`() = runTest {
        val subMaps = listOf(testMap("m2", "村北"), testMap("m3", "村南"))
        coEvery { roomMapRepo.getByParentMapId("m1") } returns subMaps

        val result = service.getSubMaps("m1")

        assertEquals(2, result.size)
    }

    // ==================== saveKeyMoments: entity_event_memory ====================

    @Test
    fun `saveKeyMoments writes entityEvents to entity_event_memory`() = runTest {
        val moments = listOf(
            RoomAdventureCallService.KeyMoment(
                type = "event",
                text = "瘦子拔刀砍向随从，随从左臂受伤",
                npcs = "瘦子,随从",
                entityEvents = listOf(
                    RoomAdventureCallService.EntityEvent("瘦子", "npc", "拔刀攻击随从致其左臂受伤", "攻击"),
                    RoomAdventureCallService.EntityEvent("随从", "npc", "左臂被瘦子短刀划伤", "受伤")
                )
            )
        )

        val eventsSlot = slot<List<EntityEventMemoryEntity>>()
        coEvery { entityEventMemoryRepo.deleteByHistoryId(any()) } returns 0
        coEvery { entityEventMemoryRepo.saveEvents(capture(eventsSlot)) } just runs
        coEvery { roomRagIndexRepo.deleteByHistoryId(any()) } returns 0
        coEvery { roomRagIndexRepo.saveAll(any()) } just runs

        service.saveKeyMoments(
            roomHistoryId = 1, roomId = roomId, sceneId = sceneId,
            chatNo = "chat_001", moments = moments,
            embeddingService = null, dialogueRound = 11L
        )

        val savedEvents = eventsSlot.captured
        assertEquals("Should save 2 entity events", 2, savedEvents.size)
        assertEquals("瘦子", savedEvents[0].entityName)
        assertEquals("攻击", savedEvents[0].eventType)
        assertEquals("随从", savedEvents[1].entityName)
        assertEquals("受伤", savedEvents[1].eventType)
        assertEquals(11L, savedEvents[0].dialogueRound)
    }

    @Test
    fun `saveKeyMoments deduplicates identical entity events`() = runTest {
        val moments = listOf(
            RoomAdventureCallService.KeyMoment(
                type = "event",
                text = "事件A",
                entityEvents = listOf(
                    RoomAdventureCallService.EntityEvent("瘦子", "npc", "攻击随从", "攻击")
                )
            ),
            RoomAdventureCallService.KeyMoment(
                type = "event",
                text = "事件B",
                entityEvents = listOf(
                    RoomAdventureCallService.EntityEvent("瘦子", "npc", "攻击随从", "攻击")  // 重复
                )
            )
        )

        val eventsSlot = slot<List<EntityEventMemoryEntity>>()
        coEvery { entityEventMemoryRepo.deleteByHistoryId(any()) } returns 0
        coEvery { entityEventMemoryRepo.saveEvents(capture(eventsSlot)) } just runs
        coEvery { roomRagIndexRepo.deleteByHistoryId(any()) } returns 0
        coEvery { roomRagIndexRepo.saveAll(any()) } just runs

        service.saveKeyMoments(
            roomHistoryId = 2, roomId = roomId, sceneId = sceneId,
            chatNo = "chat_002", moments = moments,
            embeddingService = null, dialogueRound = 5L
        )

        assertEquals("Duplicate events should be deduplicated to 1", 1, eventsSlot.captured.size)
    }

    @Test
    fun `saveKeyMoments skips empty entityEvents`() = runTest {
        val moments = listOf(
            RoomAdventureCallService.KeyMoment(
                type = "scene",
                text = "夕阳西下，村庄笼罩在金色的光芒中",
                entityEvents = emptyList()
            )
        )

        coEvery { roomRagIndexRepo.deleteByHistoryId(any()) } returns 0
        coEvery { roomRagIndexRepo.saveAll(any()) } just runs

        service.saveKeyMoments(
            roomHistoryId = 3, roomId = roomId, sceneId = sceneId,
            chatNo = "chat_003", moments = moments,
            embeddingService = null, dialogueRound = 1L
        )

        // entityEventMemoryRepo.saveEvents should NOT be called
        coVerify(exactly = 0) { entityEventMemoryRepo.saveEvents(any()) }
        coVerify(exactly = 0) { entityEventMemoryRepo.deleteByHistoryId(any()) }
    }

    @Test
    fun `saveKeyMoments handles empty moments list gracefully`() = runTest {
        service.saveKeyMoments(
            roomHistoryId = 4, roomId = roomId, sceneId = sceneId,
            chatNo = "chat_004", moments = emptyList(),
            embeddingService = null, dialogueRound = 1L
        )

        coVerify(exactly = 0) { entityEventMemoryRepo.saveEvents(any()) }
    }

    // ==================== cleanupSceneAdventureData: entity_event_memory ====================

    @Test
    fun `cleanupSceneAdventureData includes entity_event_memory cleanup`() = runTest {
        // relaxed mocks auto-return defaults, no explicit stubs needed

        service.cleanupSceneAdventureData(userId, roomId, sceneId)

        coVerify(exactly = 1) { entityEventMemoryRepo.deleteByRoomAndScene(roomId, sceneId) }
    }
}
