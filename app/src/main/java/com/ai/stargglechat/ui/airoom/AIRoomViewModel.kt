package com.ai.stargglechat.ui.airoom

import com.ai.stargglechat.data.util.CONTINUE_NEXT_CHAPTER_PREFIX
import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.R
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.entity.RoomCardEntity
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleInfoEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity
import com.ai.stargglechat.data.model.MessageType
import com.ai.stargglechat.data.model.RoomMember
import com.ai.stargglechat.data.model.RoomMessage
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.service.*
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.CallModelStreamService
import com.ai.stargglechat.network.service.DeepSeekService
import com.ai.stargglechat.network.service.RoomAIService
import com.ai.stargglechat.services.RoomPossibleDialogueService
import com.ai.stargglechat.ui.util.ImagePathResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class AIRoomViewModel(application: Application) : AndroidViewModel(application) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    // ===== 数据库 =====
    private val db: AppDatabase = StarggleChatApp.getDatabase()

    // ----- Repository 层 -----
    private val userInfoRepo = UserInfoRepository(db.userInfoDao())
    private val roleCardRepo = RoleCardRepository(db.roleCardDao())
    private val roomCardRepo = RoomCardRepository(db.roomCardDao())
    private val roomMemberRepo = RoomMemberRepository(db.roomMemberDao())
    // 以下两个仓库必须在 roomDialogueHistoryRepo 之前初始化（撤回时需要级联清理 RAG/NPC 记忆）
    // roomDialogueHistorySummaryRepo 也必须在 roomDialogueHistoryRepo 之前初始化（撤回时需要清理摘要）
    private val roomMapRoleMemoryRepo = com.ai.stargglechat.data.repository.adventure.RoomMapRoleMemoryRepository(db.roomMapRoleMemoryDao())
    private val roomRagIndexRepo = com.ai.stargglechat.data.repository.adventure.RoomRagIndexRepository(db.roomRagIndexDao())
    private val entityEventMemoryRepo = com.ai.stargglechat.data.repository.adventure.EntityEventMemoryRepository(db.entityEventMemoryDao())
    private val foreshadowingRepo = com.ai.stargglechat.data.repository.adventure.ForeshadowingRepository(db.foreshadowingDao())
    private val actorSchemeRepo = com.ai.stargglechat.data.repository.adventure.ActorSchemeRepository(db.actorSchemeDao(), db)
    private val dungeonRepo = com.ai.stargglechat.data.repository.adventure.DungeonRepository(db.dungeonDao(), db)
    private val goldenFingerRepo = com.ai.stargglechat.data.repository.adventure.GoldenFingerRepository(db.goldenFingerDao(), db)
    private val worldOutlineRepo = com.ai.stargglechat.data.repository.adventure.WorldOutlineRepository(db.worldOutlineDao(), db)
    private val roomDialogueHistorySummaryRepo = RoomDialogueHistorySummaryRepository(db.roomDialogueHistorySummaryDao())
    private val roomDialogueHistoryRepo = RoomDialogueHistoryRepository(
        db.roomDialogueHistoryDao(),
        summaryRepo = roomDialogueHistorySummaryRepo,
        ragIndexRepo = roomRagIndexRepo,
        roleMemoryRepo = roomMapRoleMemoryRepo,
        foreshadowingRepo = foreshadowingRepo
    )
    private val roomDialogueEventRepo = RoomDialogueEventRepository(db.roomDialogueEventDao())
    private val roomCardSceneRepo = RoomCardSceneRepository(db.roomCardSceneDao())

    // ----- 冒险模式 Repositories -----
    private val roomMapRepo = com.ai.stargglechat.data.repository.adventure.RoomMapRepository(db.roomMapDao())
    private val roomMapPowerRepo = com.ai.stargglechat.data.repository.adventure.RoomMapPowerRepository(db.roomMapPowerDao())
    private val roomMapMonsterRepo = com.ai.stargglechat.data.repository.adventure.RoomMapMonsterRepository(db.roomMapMonsterDao())
    private val roomMapItemRepo = com.ai.stargglechat.data.repository.adventure.RoomMapItemRepository(db.roomMapItemDao())
    private val roomMapEquipRepo = com.ai.stargglechat.data.repository.adventure.RoomMapEquipRepository(db.roomMapEquipDao())
    private val roomMapRoleInfoRepo = com.ai.stargglechat.data.repository.adventure.RoomMapRoleInfoRepository(db.roomMapRoleInfoDao())
    // roomMapRoleMemoryRepo 和 roomRagIndexRepo 已提前到 roomDialogueHistoryRepo 之前初始化（撤回级联清理需要）
    private val roomRoleTaskRepo = com.ai.stargglechat.data.repository.adventure.RoomRoleTaskRepository(db.roomRoleTaskDao())
    private val roomAdventureSnapshotRepo = com.ai.stargglechat.data.repository.adventure.RoomAdventureSnapshotRepository(db.roomAdventureSnapshotDao())
    private val roomMonsterSceneStateRepo = com.ai.stargglechat.data.repository.adventure.RoomMonsterSceneStateRepository(db.roomMonsterSceneStateDao())

    // ----- 网络/AI服务 -----
    private val llmConfigResolver = LlmConfigResolver(db)
    private val callModelStreamService = CallModelStreamService()
    private val deepSeekService = DeepSeekService()
    // 人设提取服务（将 role_card 长文本提炼为适合冒险模式的 ~300 字角色画像）
    private val personaExtractionService by lazy {
        PersonaExtractionService(deepSeekService, llmConfigResolver)
    }
    private val roomAIService = RoomAIService(
        callModelStreamService, userInfoRepo,
        roleCardRepo, roomCardRepo, roomMemberRepo,
        roomDialogueHistoryRepo, roomDialogueHistorySummaryRepo,
        roomDialogueEventRepo,
        roomCardSceneRepo,
        roomRoleTaskRepo,
        llmConfigResolver,
        deepSeekService = deepSeekService,
        lorebookService = com.ai.stargglechat.data.service.LorebookService(
            com.ai.stargglechat.data.repository.LorebookRepository(db.lorebookDao()),
            com.ai.stargglechat.data.repository.LorebookEntryRepository(db.lorebookEntryDao())
        )
    )

    // ----- 业务 Service -----
    private val userInfoService = UserInfoService(userInfoRepo)
    private val roomCardService = RoomCardService(
        roomCardRepo, roomMemberRepo, roomDialogueHistoryRepo,
        roomDialogueHistorySummaryRepo, roomDialogueEventRepo,
        userInfoRepo, roleCardRepo,
        roomAIService
    )

    // ----- 冒险模式服务（必须在 roomCardSceneService 之前初始化）-----
    private val roomAdventureService = RoomAdventureService(
        roomMapRepo, roomMapRoleInfoRepo,
        roomMapRoleMemoryRepo,
        roomRagIndexRepo,
        entityEventMemoryRepo,
        foreshadowingRepo,
        roomRoleTaskRepo,
        roomMemberRepo,
        roomAdventureSnapshotRepo,
        roleCardRepo,
        actorSchemeRepo,  // 注入 actor_schemes：回合快照随拍/重回随恢复（世界独立运转推进态回滚）
        dungeonRepo,      // 注入完整副本：回合快照随拍/重回随恢复（副本推进态回滚）
        goldenFingerRepo, // 注入金手指：回合快照随拍/重回随恢复（来历揭露进度回滚）
        worldOutlineRepo  // 注入全书大纲：回合快照随拍/重回随恢复（地区指针回滚）
    )

    private val roomCardSceneService = RoomCardSceneService(
        roomCardSceneRepo, roomCardRepo, roomDialogueHistoryRepo,
        roomDialogueHistorySummaryRepo, roomDialogueEventRepo,
        userInfoRepo, roomAdventureService
    )
    private val roomAdventureCallService = com.ai.stargglechat.network.service.RoomAdventureCallService(
        userInfoRepo, llmConfigResolver
    )
    // RAG语义检索引擎（TFLite本地模型，零API费用；模型文件缺失时自动降级）
    private val embeddingService by lazy {
        try {
            com.ai.stargglechat.embedding.EmbeddingService(getApplication())
        } catch (e: Exception) {
            android.util.Log.w("AIRoomVM", "EmbeddingService init failed, RAG semantic search disabled: ${e.message}")
            null
        }
    }
    private val adventureAgentService = AdventureAgentService(
        roomAdventureCallService, roomAdventureService,
        userInfoRepo, roomCardRepo, roomMemberRepo,
        roomDialogueHistoryRepo, roomCardSceneRepo,
        roomDialogueHistorySummaryRepo,
        roomDialogueEventRepo,
        embeddingService,
        entityEventMemoryRepo,
        foreshadowingRepo,
        actorSchemeRepo,
        dungeonRepo,
        goldenFingerRepo,
        worldOutlineRepo  // 注入全书大纲：Phase 6.9 幂等生成 + 导演A当前地区段注入 + 副本 region_action 地区推进
    )

    // ----- room_map_role_info 异步写入通道 -----
    private val roleInfoUpdateChannel by lazy {
        RoomMapRoleInfoUpdateChannel(
            repo = roomMapRoleInfoRepo,
            scope = viewModelScope
        ).also { channel ->
            roomAdventureService.roleInfoUpdateChannel = channel
        }
    }

    // ----- 建议服务 -----
    private val roomPossibleDialogueService = RoomPossibleDialogueService(
        roomDialogueHistoryRepo, roomCardRepo, userInfoRepo,
        deepSeekService, roomCardSceneRepo, llmConfigResolver
    )

    // ===== UI 状态 =====
    private val _roomName = MutableStateFlow("")
    val roomName: StateFlow<String> = _roomName

    private val _roomAvatar = MutableStateFlow("")
    val roomAvatar: StateFlow<String> = _roomAvatar

    private val _userAvatar = MutableStateFlow("")
    val userAvatar: StateFlow<String> = _userAvatar

    private val _userName = MutableStateFlow("")
    val userName: StateFlow<String> = _userName

    private val _sceneBotReplyLength = MutableStateFlow(2000)
    val sceneBotReplyLength: StateFlow<Int> = _sceneBotReplyLength

    private val _roleReplyLength = MutableStateFlow(200)
    val roleReplyLength: StateFlow<Int> = _roleReplyLength

    // 场景标签（用于控制背包等冒险功能按钮的可见性）
    private val _sceneTags = MutableStateFlow<String?>(null)
    val sceneTags: StateFlow<String?> = _sceneTags

    private val _isAutoScrollEnabled = MutableStateFlow(false)
    val isAutoScrollEnabled: StateFlow<Boolean> = _isAutoScrollEnabled

    // 护眼模式（原「允许被场景控制」开关改用途）：打开后 AI 气泡黄底黑字。独立持久化于 app_prefs，按 userId 隔离
    private val prefs = getApplication<Application>().getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    private val _isEyeCareEnabled = MutableStateFlow(false)
    val isEyeCareEnabled: StateFlow<Boolean> = _isEyeCareEnabled

    private val _fontSize = MutableStateFlow(20)
    val fontSize: StateFlow<Int> = _fontSize

    private val _bubbleAlpha = MutableStateFlow(88)
    val bubbleAlpha: StateFlow<Int> = _bubbleAlpha

    private val _isThinkEnabled = MutableStateFlow(true)
    val isThinkEnabled: StateFlow<Boolean> = _isThinkEnabled

    private val _backgroundImageUrl = MutableStateFlow<String?>(null)
    val backgroundImageUrl: StateFlow<String?> = _backgroundImageUrl

    private val _messages = MutableStateFlow<List<RoomMessage>>(emptyList())
    val messages: StateFlow<List<RoomMessage>> = _messages

    private val _members = MutableStateFlow<List<RoomMember>>(emptyList())
    val members: StateFlow<List<RoomMember>> = _members

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming

    // 输入框草稿（跨页面跳转保留：ViewModel 作用域为 Activity，不受 setContent 切换影响）
    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText

    // 建议
    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions
    private val _showSuggestions = MutableStateFlow(false)
    val showSuggestions: StateFlow<Boolean> = _showSuggestions
    private val _isLoadingSuggestions = MutableStateFlow(false)
    val isLoadingSuggestions: StateFlow<Boolean> = _isLoadingSuggestions

    private var oldestHistoryId: Int? = null
    private var hasMoreHistory = true

    var userId: String = ""
    var roomId: String = ""
    var sceneId: String = ""

    // 缓存房间类型，用于冒险模式的分支逻辑（停止回复等）
    private var isAdventureRoom: Boolean = false

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage

    // 编辑/菜单相关
    private val _selectedMessageId = MutableStateFlow<String?>(null)
    val selectedMessageId: StateFlow<String?> = _selectedMessageId

    private val _isMenuExpanded = MutableStateFlow(false)
    val isMenuExpanded: StateFlow<Boolean> = _isMenuExpanded

    private val _editingMessageId = MutableStateFlow<String?>(null)
    val editingMessageId: StateFlow<String?> = _editingMessageId

    // 重发相关（仅 resendLastMessage 使用；「重回」的触发消息从 DB/消息列表真源定位，勿依赖本变量）
    private var lastUserMessageContent: String = ""

    // 成员头像点击加载状态
    private val _loadingRoleId = MutableStateFlow<String?>(null)
    val loadingRoleId: StateFlow<String?> = _loadingRoleId

    // 流式任务控制
    private var streamJob: Job? = null

    // 流式输出逐 chunk 发布节流：限制 _messages 更新/UI 重组频率，
    // 避免正文增长时每 chunk 整段重组（displayContent 全量正则变换）导致卡顿。
    // 纯追加的 chunk 限频发布（~30次/秒）；内容替换（transition/remove_suffix）强制即时发布。
    private val CHUNK_PUBLISH_INTERVAL_MS = 33L
    private var lastChunkPublishMs = 0L

    /**
     * 节流发布流式内容到 _messages。
     * @param messageId 当前流式消息 id
     * @param fullContent 已累积的完整文本
     * @param force true 时忽略节流立即发布（transition/remove_suffix/流结束兜底）
     */
    private fun publishStreamingChunk(messageId: String, fullContent: StringBuilder, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastChunkPublishMs < CHUNK_PUBLISH_INTERVAL_MS) return
        lastChunkPublishMs = now
        _messages.update { list ->
            list.map { if (it.id == messageId) it.copy(content = fullContent.toString()) else it }
        }
    }

    // 人设提取任务（seedSceneMembersIfNeeded Phase 2）。
    // resetRoom/初始化新场景时取消，防止进行中的 LLM 提取把旧数据写回重置后的场景层。
    private var personaSeedJob: Job? = null

    // 首条消息人设提取标记：initialize 时复位，首个用户消息后置 true。
    // 保证 seedSceneMembersIfNeeded 只在首个用户消息后触发一次（后续消息跳过，
    // 避免其顶部的 personaSeedJob?.cancel() 误杀仍在进行的首轮 LLM 提取）。
    private var firstMessagePersonaSeedTriggered = false

    // 场景马甲编辑
    private val _showRoleDescEditor = MutableStateFlow(false)
    val showRoleDescEditor: StateFlow<Boolean> = _showRoleDescEditor

    private val _roleDescEditText = MutableStateFlow("")
    val roleDescEditText: StateFlow<String> = _roleDescEditText

    private val _isSavingRoleDesc = MutableStateFlow(false)
    val isSavingRoleDesc: StateFlow<Boolean> = _isSavingRoleDesc

    fun updateInputText(text: String) {
        // 用户单条消息字符长度上限：超出部分截断（截断而非报错，避免打断输入）
        _inputText.value = if (text.length > MAX_USER_MESSAGE_LENGTH) {
            text.take(MAX_USER_MESSAGE_LENGTH)
        } else text
    }

    fun clearInputText() {
        _inputText.value = ""
    }

    fun initialize(userId: String, roomId: String, newChat: Boolean = false, initialSceneId: String = "") {
        // 非新建且同一用户/房间/场景，且正在流式输出时跳过，避免打断进行中的回复
        if (!newChat && this.userId == userId && this.roomId == roomId
            && this.sceneId.isNotBlank() && this.sceneId == initialSceneId
            && _isStreaming.value) {
            return
        }
        // 非新建且同一场景时，刷新可能被外部修改的数据（如远端同步更新了开场白等）
        val isSameScene = !newChat && this.userId == userId && this.roomId == roomId
                && this.sceneId.isNotBlank() && this.sceneId == initialSceneId
        // 场景切换时，旧场景可能仍有流式回复在跑（ViewModel 为 Activity 级，切换房间不销毁）。
        // 旧流的完成/报错路径会写回 _isStreaming、cancel streamJob——会解锁甚至杀掉新场景的流；
        // 旧流持有 mainFlowLocks 时，新流还会在 Mutex 上排队形成永久 loading。
        // 记录旧房间标识，供下方取消旧场景的后台叙事提取任务使用。
        val oldUserId = this.userId
        val oldRoomId = this.roomId
        this.userId = userId
        this.roomId = roomId
        if (!isSameScene) {
            _backgroundImageUrl.value = null
            // 场景变更时清空输入草稿，避免上一房间的草稿串到新场景
            _inputText.value = ""
            // 场景变更时触发 channel 重建，确保绑定到当前 viewModelScope
            roleInfoUpdateChannel
        }
        viewModelScope.launch {
            // 场景切换时先停止旧场景的在途流式回复（协作式停止，模式同 resetRoom：
            // 不能直接 cancel 冒险流协程，会触发 ART "No pending exception expected" 崩溃）。
            // isAdventureRoom 此时仍反映旧房间的类型，与被停止的流一致。
            if (!isSameScene) {
                val inFlightStream = streamJob
                var joinTimedOut = false
                if (inFlightStream?.isActive == true) {
                    if (isAdventureRoom) {
                        adventureAgentService.requestStop()
                        roomAdventureCallService.cancelActiveCall()
                        joinTimedOut = withTimeoutOrNull(5_000) { inFlightStream.join() } == null
                    } else {
                        inFlightStream.cancel()
                    }
                }
                // 旧场景后台导演链一律取消（原仅在流在途时取消，漏掉「回复已正常结束、
                // 链仍在跑」的窗口）：旧链产物全部写向旧场景，且其 backgroundJobFutures
                // 残留会让新场景首轮 Phase 0.5 误等、甚至被「B超时未响应」分流误终止
                adventureAgentService.cancelBackgroundTasksNoWait(oldUserId, oldRoomId)
                if (joinTimedOut) {
                    // 流未在超时内退出（可能仍持有 mainFlowLocks）：保持 _isStreaming 锁定并保留
                    // streamJob 引用，待流退出后由其 finally 复位（口径与 revokeMessage 一致）。
                    // 提前解锁会让新场景首发消息在 mainMutex 上排队，形成永久 loading。
                    _toastMessage.value = AppLocale.string(R.string.roomvm_stopping_previous_reply)
                } else {
                    if (streamJob === inFlightStream) {
                        streamJob = null
                    }
                    _isStreaming.value = false
                    _loadingRoleId.value = null
                }
            }
            _isLoading.value = true
            try {
                // 0. 初始化场景：无有效 sceneId 时创建新场景，有有效 sceneId 时加载已有场景
                val shouldCreateNew = initialSceneId.isBlank() || initialSceneId == "null"
                val sceneResult = roomCardSceneService.initRoomSceneInfo(
                    if (shouldCreateNew) null else initialSceneId,
                    userId,
                    roomId
                )
                if (sceneResult.isSuccess) {
                    sceneId = sceneResult.getOrThrow().sceneId
                    val scene = roomCardSceneRepo.getSceneById(sceneId)
                    scene?.sceneBotReplyLength?.let { _sceneBotReplyLength.value = it }
                    scene?.roleReplyLength?.let { _roleReplyLength.value = it }
                    _sceneTags.value = scene?.tagList
                    // 房间成员人设提取已迁移到「用户发送首条消息后」触发（sendMessage 内），
                    // 此处仅复位首条消息标记，保证新场景/重进时首条消息能重新触发提取。
                    firstMessagePersonaSeedTriggered = false
                }

                // 1. 用户信息
                val userInfoMap = userInfoService.getUserInfo(userId)
                _userAvatar.value = ImagePathResolver.resolve(getApplication(),userInfoMap["userHeadImg"] as? String)
                _userName.value = userInfoMap["userName"] as? String ?: userId
                _isAutoScrollEnabled.value = (userInfoMap["autoScroll"] as? Int ?: 0) == 1
                _fontSize.value = (userInfoMap["fontSize"] as? Int)?.coerceIn(12, 32) ?: 20
                _bubbleAlpha.value = (userInfoMap["bubbleAlpha"] as? Int)?.coerceIn(20, 100) ?: 88
                _isEyeCareEnabled.value = prefs.getBoolean("eye_care_$userId", false)

                // 加载思考模式偏好
                loadThinkPreference()

                // 2. 房间信息
                val roomList = roomCardService.getRoomInfo(roomId, null, null)
                if (roomList.isNotEmpty()) {
                    val room = roomList.first()
                    _roomName.value = room["roomName"] as? String ?: ""
                    _roomAvatar.value = ImagePathResolver.resolve(getApplication(),room["roomHeadImg"] as? String)

                    // 缓存房间类型（用于冒险模式消息格式）
                    isAdventureRoom = room["roomType"] as? String == "adventure"

                    // 兜底：scene 的 tag_list 为空时从 room 获取
                    // 兼容 ①DB迁移前创建的旧场景 ②房间创建时未设置 tag_list 的场景
                    if (_sceneTags.value.isNullOrBlank()) {
                        _sceneTags.value = room["tagList"] as? String
                    }

                    // 冒险房间：用户状态延迟到首次发言时通过 PlayerStateCache 初始化
                }

                // 3. 成员列表
                val membersList = roomCardService.getRoomMembers(roomId, userId)
                _members.value = membersList.map { mem ->
                    RoomMember(
                        roleId = mem["roleId"] as? String ?: "",
                        roleName = mem["roleName"] as? String,
                        roleHeadImg = ImagePathResolver.resolve(getApplication(),mem["roleHeadImg"] as? String)
                    )
                }

                // 4. 加载初始历史（带 chatNo 分组去重，含开场白兜底）
                loadInitialHistory()

                // 5. 加载场景背景图
                loadBackgroundImage(sceneId)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_init_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    private suspend fun loadInitialHistory() {
        try {
            val effectiveSceneId = sceneId.takeIf { it.isNotBlank() }
            val records = roomCardService.getRoomStart(roomId, userId, effectiveSceneId) ?: emptyList()
            val msgs = records.map { toRoomMessage(it) }
            oldestHistoryId = (records.firstOrNull()?.get("roomHistoryId") as? String)?.toIntOrNull()
            hasMoreHistory = records.size >= 20

            if (records.isEmpty()) {
                _messages.value = emptyList()
                fetchOpeningLine()
            } else {
                // 从 RoomCard 获取最新开场白，替换对话历史中可能已过时的开场白消息
                // （远端同步可能更新了 RoomCard 的 openingLine，但场景对话历史仍保留旧值）
                val freshMsgs = refreshOpeningLineIfStale(msgs)
                _messages.value = freshMsgs
            }
        } catch (e: Exception) {
            _toastMessage.value = AppLocale.string(R.string.roomvm_load_history_failed)
            Log.e("AIRoomVM", "Failed to load chat history", e)
        }
    }

    /**
     * 对比场景最新开场白与对话历史第一条开场白消息，若不一致则替换为最新值。
     *
     * 优先级：room_card_scene.openingLine（场景可被独立编辑）>
     *         room_card.roomOpeningLine（房间模板，兜底）
     *
     * 处理远端同步更新开场白的场景：当 room_card_scene 的开场白被远端更新后，
     * 对话历史中已持久化的旧开场白消息需要刷新。
     */
    private suspend fun refreshOpeningLineIfStale(msgs: List<RoomMessage>): List<RoomMessage> {
        try {
            // 优先使用场景级开场白，因为场景可以被独立编辑；回退到房间模板级
            val freshOpeningLine = resolveOpeningLine()?.takeIf { it.isNotBlank() } ?: return msgs
            // 对话历史第一条（userDialogue 为空、有 systemDialogue 的记录）即为开场白消息
            val firstMsg = msgs.firstOrNull()
            if (firstMsg != null && firstMsg.content != freshOpeningLine
                && (firstMsg.roleId == null || firstMsg.roleId == "opening")) {
                return listOf(firstMsg.copy(content = freshOpeningLine)) + msgs.drop(1)
            }
        } catch (_: Exception) {
            // 读取失败时保留原消息
        }
        return msgs
    }

    /**
     * 获取开场白并作为首条消息展示。
     *
     * 优先级：room_card_scene.openingLine（场景可被独立编辑）>
     *         room_card.roomOpeningLine（房间模板，兜底）
     */
    private suspend fun fetchOpeningLine() {
        try {
            val openingLine = resolveOpeningLine()
            if (!openingLine.isNullOrBlank()) {
                val openingMsg = RoomMessage(
                    id = snowflakeIdGenerator.nextIdString(),
                    content = openingLine,
                    type = MessageType.AI,
                    roleId = "opening",
                    roleName = AppLocale.string(R.string.roomvm_opening_role_name),
                    roleHeadImg = _roomAvatar.value
                )
                _messages.update { listOf(openingMsg) + it }
            }
        } catch (e: Exception) {
            Log.e("AIRoomVM", "Failed to fetch opening line", e)
        }
    }

    /**
     * 解析开场白：优先读取场景级（room_card_scene.openingLine），回退到房间模板级（room_card.roomOpeningLine）。
     * 对两处读取结果统一执行 {{user}} 占位符替换。
     */
    private suspend fun resolveOpeningLine(): String? {
        val userName = _userName.value.takeIf { it.isNotBlank() } ?: userId

        // 优先：场景级开场白（可被用户通过 saveScene 独立编辑，或由远端同步更新）
        val sceneOpeningLine = sceneId.takeIf { it.isNotBlank() }
            ?.let { roomCardSceneRepo.getSceneById(it)?.openingLine }
        if (!sceneOpeningLine.isNullOrBlank()) {
            return sceneOpeningLine.replace("{{user}}", userName)
        }

        // 回退：房间模板级开场白
        val roomOpeningLine = try {
            roomCardService.getRoomOpeningLine(roomId, userId)
        } catch (_: Exception) { null }
        return roomOpeningLine?.takeIf { it.isNotBlank() }?.replace("{{user}}", userName)
    }

    fun loadMoreHistory() {
        if (!hasMoreHistory || _isLoading.value || oldestHistoryId == null) return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val effectiveSceneId = sceneId.takeIf { it.isNotBlank() }
                val records = roomCardService.getRoomHistory(
                    roomId = roomId,
                    userId = userId,
                    limit = 10,
                    beforeId = oldestHistoryId,
                    sceneId = effectiveSceneId
                )
                val newMsgs = records.map { toRoomMessage(it) }
                _messages.update { newMsgs + it }
                oldestHistoryId = (records.firstOrNull()?.get("roomHistoryId") as? String)?.toIntOrNull()
                hasMoreHistory = records.size >= 10
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_load_more_failed)
            } finally {
                _isLoading.value = false
            }
        }
    }

    private fun toRoomMessage(record: Map<String, Any?>): RoomMessage {
        val userDialogue = record["userDialogue"] as? String
        val systemDialogue = record["systemDialogue"] as? String
        val isUser = !userDialogue.isNullOrBlank()
        val rawContent = if (isUser) userDialogue!! else systemDialogue ?: ""
        val content = rawContent
        return RoomMessage(
            id = snowflakeIdGenerator.nextIdString(),
            content = content,
            type = if (isUser) MessageType.USER else MessageType.AI,
            roomHistoryId = record["roomHistoryId"] as? String,
            roleId = record["roleId"] as? String,
            roleName = record["roleName"] as? String,
            roleHeadImg = ImagePathResolver.resolve(getApplication(),record["roleHeadImg"] as? String),
            timestamp = record["dialogueTime"] as? String ?: "",
            isError = false
        )
    }

    // ===== 发送消息（流式） =====
    /**
     * @param revisitAnchor 重回复用锚点：仅「重回」传入（被删 AI 记录里的导演指导）。
     *        普通发送/重发一律用默认 null——那些场景记录里的指导已被本轮正文消费，复用即复读旧指导。
     */
    fun sendMessage(content: String, revisitAnchor: RevisitDirectorAnchor? = null) {
        if (content.isBlank()) return
        // ViewModel 级防重入守卫：UI 的 isStreaming 门控基于重组快照，同帧双击/连点仍可能
        // 两次进入（触发重复入库 + 双流并发）。与 triggerRoleReply/fastForwardMessage 对齐，
        // 在所有入口（按钮/IME/建议项/重发）统一封口。
        if (_isStreaming.value) return
        _isStreaming.value = true
        lastUserMessageContent = content

        val userMsgId = snowflakeIdGenerator.nextIdString()
        val userMsg = RoomMessage(
            id = userMsgId,
            content = content,
            type = MessageType.USER,
            timestamp = formatCurrentTime()
        )
        _messages.update { it + userMsg }

        streamJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                // 获取房间实体和成员实体列表（供 aiRoomReplyStream 使用）
                val roomCardEntity: RoomCardEntity = roomCardRepo.getByRoomId(roomId)
                    ?: throw IllegalStateException(AppLocale.string(R.string.roomvm_room_not_found))
                val roomMembers: List<RoomMemberEntity> = roomMemberRepo.getMembersByRoom(roomId)

                // 房间成员人设提取迁移到「用户首个消息后」触发（原 initialize 触发）。
                // 与角色快照提取并行：Phase 2 为异步 LLM，不阻塞主回复流；
                // 提取完成前 buildRoomMembersSummary/summarizeRoleInfo 会降级使用原始角色设定。
                if (!firstMessagePersonaSeedTriggered && sceneId.isNotBlank()) {
                    firstMessagePersonaSeedTriggered = true
                    seedSceneMembersIfNeeded(sceneId)
                }

                _messages.update { list -> list.filter { !it.isStreaming } }
                var streamingMessageId = ""
                var streamingMsg: RoomMessage? = null

                var currentSpeakers = listOf<Map<String, Any?>>()
                var speakerIndex = 0
                var fullContent = StringBuilder()
                var isTransitionMode = false

                // 判断是否走冒险 ReAct 分支
                val isAdventure = roomCardEntity.roomType == "adventure"

                if (isAdventure) {
                    // ===== 冒险 ReAct 分支 =====
                    // 立即创建旁白Mark"思考中"占位消息，在 agent 处理/工具调用期间显示等待动画
                    streamingMessageId = snowflakeIdGenerator.nextIdString()
                    streamingMsg = RoomMessage(
                        id = streamingMessageId,
                        content = "",
                        type = MessageType.AI,
                        roleId = "999",
                        roleName = "Mark",
                        roleHeadImg = "",
                        isStreaming = true,
                        timestamp = formatCurrentTime()
                    )
                    _messages.update { it + streamingMsg!! }

                    adventureAgentService.adventureReplyStream(
                        userMessage = content,
                        userId = userId,
                        roomId = roomId,
                        sceneId = sceneId.takeIf { it.isNotBlank() },
                        isTriggerMessage = false,
                        revisitAnchor = revisitAnchor
                    ).collect { event ->
                        when (event["type"]) {
                            "user_message" -> {
                                val rhId = event["roomHistoryId"] as? String
                                if (rhId != null) {
                                    _messages.update { list -> list.map { if (it.id == userMsgId) it.copy(roomHistoryId = rhId) else it } }
                                }
                            }
                            "tool_calls" -> {
                                Log.d("AIRoomVM", "Tool calls: ${event["count"]}: ${event["tools"]}")
                            }
                            "snapshot" -> {
                                val sid = event["snapshotId"] as? String
                                if (sid != null && sid.isNotBlank()) {
                                    _messages.update { list ->
                                        list.map { if (it.id == streamingMessageId) it.copy(snapshotId = sid) else it }
                                    }
                                    Log.d("AIRoomVM", "Snapshot linked: snapshotId=$sid -> messageId=$streamingMessageId")
                                }
                            }
                            "transition" -> {
                                isTransitionMode = true
                                val text = event["text"] as? String ?: return@collect
                                fullContent = StringBuilder(text)
                                publishStreamingChunk(streamingMessageId, fullContent, force = true)
                            }
                            "chunk" -> {
                                val text = event["text"] as? String ?: return@collect
                                if (isTransitionMode) {
                                    fullContent = StringBuilder(text)
                                    isTransitionMode = false
                                    publishStreamingChunk(streamingMessageId, fullContent, force = true)
                                } else {
                                    fullContent.append(text)
                                    publishStreamingChunk(streamingMessageId, fullContent, force = false)
                                }
                            }
                            // 续写开始时移除上次中断追加的 "..."，让续写内容覆盖三个点
                            "remove_suffix" -> {
                                val chars = (event["chars"] as? Int) ?: 3
                                if (chars > 0) {
                                    val current = fullContent.toString()
                                    fullContent = StringBuilder(current.dropLast(chars))
                                    publishStreamingChunk(streamingMessageId, fullContent, force = true)
                                }
                            }
                            "ai_message" -> {
                                val rhId = event["roomHistoryId"] as? String
                                if (rhId != null) {
                                    _messages.update { list -> list.map { if (it.id == streamingMessageId) it.copy(roomHistoryId = rhId) else it } }
                                }
                            }
                            "retry_status" -> {
                                // Phase 4r 同步重跑导演A+B 中（最长 240s）：流式气泡显示重跑提示。
                                // 不动 fullContent——重跑成功后主LLM首 chunk 直接覆盖气泡；失败则 error 分支收尾
                                val text = event["message"] as? String ?: return@collect
                                _messages.update { list ->
                                    list.map { if (it.id == streamingMessageId) it.copy(content = text) else it }
                                }
                            }
                            "error" -> {
                                // 服务端已给出门户级文案（如「构造剧情内容失败」），原样展示到灰色错误提示
                                val errorText = event["message"] as? String ?: AppLocale.string(R.string.roomvm_unknown_error)
                                insertErrorMessage(errorText)
                                return@collect
                            }
                        }
                    }
                    // 完成流式：节流可能漏发最后一段，此处强制发布最终完整文本再翻转流式标记
                    _messages.update { list ->
                        list.map { if (it.id == streamingMessageId) it.copy(content = fullContent.toString(), isStreaming = false) else it }
                    }
                    // 身份守卫：仅当本轮 job 仍是 streamJob 时才解锁，避免切换场景后
                    // 旧流的迟到完成解锁新场景的流（与 finally 的守卫同一设计）
                    if (streamJob === kotlin.coroutines.coroutineContext[Job]) {
                        _isStreaming.value = false
                    }
                    // 冒险模式下不 fetchSuggestions（避免干扰）
                    // 老旧记忆总结已自包含于 AdventureAgentService.adventureReplyStream 内部触发

                    return@launch
                }

                // ===== 普通群聊分支 =====
                roomAIService.aiRoomReplyStream(
                    userMessage = content,
                    userId = userId,
                    roomId = roomId,
                    roomCard = roomCardEntity,
                    members = roomMembers,
                    sceneId = sceneId.takeIf { it.isNotBlank() }
                ).collect { event ->
                    when (event["type"]) {
                        "user_message" -> {
                            val rhId = event["roomHistoryId"] as? String
                            if (rhId != null) {
                                _messages.update { list -> list.map { if (it.id == userMsgId) it.copy(roomHistoryId = rhId) else it } }
                            }
                        }
                        "speakers" -> {
                            @Suppress("UNCHECKED_CAST")
                            currentSpeakers = event["speakers"] as? List<Map<String, Any?>> ?: emptyList()
                            speakerIndex = 0
                            if (currentSpeakers.isNotEmpty()) {
                                val first = currentSpeakers.first()
                                streamingMessageId = snowflakeIdGenerator.nextIdString()
                                streamingMsg = RoomMessage(
                                    id = streamingMessageId,
                                    content = "",
                                    type = MessageType.AI,
                                    isStreaming = true,
                                    roleId = first["roleId"] as? String,
                                    roleName = first["roleName"] as? String,
                                    roleHeadImg = ImagePathResolver.resolve(getApplication(),first["roleHeadImg"] as? String)
                                )
                                _messages.update { it + streamingMsg!! }
                            }
                        }
                        "error" -> {
                            insertErrorMessage(AppLocale.string(R.string.roomvm_error_detail, event["message"] ?: ""))
                            return@collect
                        }
                        else -> {
                            val text = event["systemDialogue"] as? String ?: ""
                            fullContent.append(text)
                            _messages.update { list ->
                                list.map {
                                    if (it.id == streamingMessageId) it.copy(
                                        content = fullContent.toString(),
                                        roleId = event["roleId"] as? String ?: (if (currentSpeakers.isNotEmpty() && speakerIndex < currentSpeakers.size) currentSpeakers[speakerIndex]["roleId"] as? String else null),
                                        roleName = event["roleName"] as? String,
                                        roleHeadImg = ImagePathResolver.resolve(getApplication(),event["roleHeadImg"] as? String),
                                        roomHistoryId = event["roomHistoryId"] as? String,
                                        isStreaming = false
                                    )
                                    else it
                                }
                            }
                            speakerIndex++
                            if (currentSpeakers.isNotEmpty() && speakerIndex < currentSpeakers.size) {
                                streamingMessageId = snowflakeIdGenerator.nextIdString()
                                streamingMsg = RoomMessage(
                                    id = streamingMessageId,
                                    content = "",
                                    type = MessageType.AI,
                                    isStreaming = true,
                                    roleId = currentSpeakers[speakerIndex]["roleId"] as? String,
                                    roleName = currentSpeakers[speakerIndex]["roleName"] as? String,
                                    roleHeadImg = ImagePathResolver.resolve(getApplication(),currentSpeakers[speakerIndex]["roleHeadImg"] as? String)
                                )
                                val nextMsg = streamingMsg!!
                                _messages.update { it + nextMsg }
                                fullContent = StringBuilder()
                            } else {
                                // 身份守卫：仅当本轮 job 仍是 streamJob 时才收尾，
                                // 避免旧流结束时 cancel 掉切换场景后新发起的流
                                if (streamJob === kotlin.coroutines.coroutineContext[Job]) {
                                    _isStreaming.value = false
                                    streamJob?.cancel()
                                }
                            }
                        }
                    }
                }

                // 流式对话完成后触发后台总结任务
                triggerSummarization(roomId, userId, sceneId)
            } catch (e: CancellationException) {
                throw e  // 用户主动终止，不视为错误
            } catch (e: Exception) {
                insertErrorMessage(AppLocale.string(R.string.roomvm_request_error_detail, e.message ?: ""))
            } finally {
                // 仅当 streamJob 仍为本轮 job 时才清理，避免误伤 stop 后新发起的请求
                if (streamJob === kotlin.coroutines.coroutineContext[Job]) {
                    _isStreaming.value = false
                    streamJob = null
                    // 兜底：将仍处于流式中的消息标记为完成（保留已接收内容），停止动画
                    _messages.update { list ->
                        list.map { if (it.isStreaming) it.copy(isStreaming = false) else it }
                    }
                }
            }
        }
    }

    /**
     * 流式对话完成后触发后台总结任务
     * @param minDialogueCount 触发总结所需的最小对话轮数
     * @param summaryType "scene"=场景描述(普通), "adventure"=故事进展记忆(冒险)
     */
    private fun triggerSummarization(
        roomId: String,
        userId: String,
        sceneId: String,
        minDialogueCount: Int = 10,
        summaryType: String = "scene"
    ) {
        viewModelScope.launch {
            try {
                val userInfo = userInfoRepo.getByUserId(userId)
                val roomCard = roomCardRepo.getByRoomId(roomId)
                if (userInfo != null && roomCard != null) {
                    roomAIService.summarizeConversation(
                        roomId = roomId,
                        userId = userId,
                        userInfo = userInfo,
                        roomCard = roomCard,
                        sceneId = sceneId.takeIf { it.isNotBlank() },
                        minDialogueCount = minDialogueCount,
                        summaryType = summaryType
                    )
                }
            } catch (e: Exception) {
                Log.e("AIRoomViewModel", "Conversation summarization failed (type=$summaryType)", e)
            }
        }
    }

    //发送失败
    private suspend fun insertErrorMessage(errorMsg: String) {
        // 身份守卫：仅当报错来自当前 streamJob 对应的流时才落地。旧流的迟到报错既会
        // 解锁/cancel 新场景的流，也会污染新场景的消息列表（删流式气泡+插入旧房间错误卡），
        // 故失效流的报错只记日志、直接返回（与 finally 的身份守卫同一设计）。
        val isCurrentStream = streamJob === kotlin.coroutines.coroutineContext[Job]
        if (!isCurrentStream) {
            android.util.Log.w("AIRoomVM", "Ignored error from a stale stream: $errorMsg")
            return
        }
        _isStreaming.value = false
        // 同步复位角色/旁白按钮 loading：本函数 cancel+置null streamJob 后外层 finally 的
        // 身份守卫必然失效（streamJob === coroutineContext[Job] 为 false），其复位被跳过，
        // 故必须在源头一并复位，否则旁白按钮 loadingRoleId 残留永久禁用（实测教训）。
        _loadingRoleId.value = null
        _messages.update { list -> list.filter { !it.isStreaming && !it.isError } }
        val errorId = snowflakeIdGenerator.nextIdString()
        val errorMsgObj = RoomMessage(
            id = errorId,
            content = errorMsg,
            type = MessageType.AI,
            isError = true,
            timestamp = formatCurrentTime()
        )
        _messages.update { it + errorMsgObj }
        streamJob?.cancel()
        streamJob = null
    }

    fun resendLastMessage() {
        if (lastUserMessageContent.isNotBlank()) {
            sendMessage(lastUserMessageContent)
        } else {
            _toastMessage.value = AppLocale.string(R.string.roomvm_no_resend_message)
        }
    }

    // ===== 快进消息：撤回最新消息并触发该角色重新发言 =====
    fun fastForwardMessage(message: RoomMessage) {
        if (_isStreaming.value) {
            _toastMessage.value = AppLocale.string(R.string.roomvm_wait_reply_finish)
            return
        }

        // 冒险模式：先恢复快照，再重新执行 ReAct 循环
        val snapshotId = message.snapshotId
        if (!snapshotId.isNullOrBlank()) {
            fastForwardAdventure(message, snapshotId)
            return
        }

        val roleId = message.roleId ?: run {
            _toastMessage.value = AppLocale.string(R.string.roomvm_fastforward_missing_role)
            return
        }
        val roleName = message.roleName
        val roleHeadImg = message.roleHeadImg
        val roomHistoryId = message.roomHistoryId

        viewModelScope.launch {
            try {
                // 1. 撤回该消息（先更新UI，再尝试DB删除）
                val rhId = roomHistoryId?.toIntOrNull()
                if (rhId != null && rhId > 0) {
                    // 先从UI列表中移除该消息
                    _messages.update { list -> list.filter { it.roomHistoryId != roomHistoryId } }
                    // 尝试从数据库删除，失败时仅记录日志（UI已移除）
                    val deleted = roomCardService.revokeAiMessage(rhId, userId, roomId)
                    if (!deleted) {
                        android.util.Log.w("AIRoomVM", "Fast-forward: failed to revoke message roomHistoryId=$rhId, DB record may not exist")
                    }
                } else {
                    // roomHistoryId 无效（null、"0"、空字符串或不可解析），按本地ID移除
                    _messages.update { list -> list.filter { it.id != message.id } }
                }

                // 2. 触发该角色重新发言
                triggerRoleReply(roleId, roleName, roleHeadImg)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_fastforward_failed_detail, e.message ?: "")
            }
        }
    }

    // 「重回」重入守卫（见 fastForwardAdventure 入口注释）
    private var isFastForwarding = false

    /**
     * 冒险模式「重回」：恢复回合快照后重新执行 ReAct 循环
     *
     * 流程：
     * 1. 从对话真源（DB/消息列表）定位触发本条 AI 回复的用户类消息
     * 2. 从快照恢复玩家状态（装备/道具/任务/血量等）
     * 3. 移除旧的 AI 回复（从 UI 和 DB）
     * 4. 移除旧触发消息（从 UI 和 DB，整批删除含级联清理，与撤回同口径）
     * 5. 用触发消息的原始输入重新执行 ReAct 循环
     *
     * 触发消息必须从真源定位，不能依赖 lastUserMessageContent 等会话级变量：
     * 它们始终指向最新一轮、撤回后也不清理，会让重回时复活/误删错误轮次的用户消息。
     */
    private fun fastForwardAdventure(message: RoomMessage, snapshotId: String) {
        // 独立重入守卫：_isStreaming 要到 sendMessage/triggerRoleReply 内部才置位，而步骤 3
        // 移除当前 AI 气泡后上一条 AI 消息会立即重新挂出重回按钮——此窗口内连点会并发
        // 两个重回协程（快照交错回滚、删除与重发交错）。不能直接前置 _isStreaming=true
        // （会让内部 sendMessage 的防重入静默失败），故用独立标记，重发启动后由 finally 复位。
        if (_isStreaming.value || isFastForwarding) {
            _toastMessage.value = AppLocale.string(R.string.roomvm_wait_reply_revisit)
            return
        }
        isFastForwarding = true
        viewModelScope.launch {
            try {
                // 0. 取消上一轮后台叙事提取任务——必须前置到快照恢复之前：
                //    - 上一轮 6.5 后台 job 的 actor_schemes upsertSchemes 若在 restoreSchemes 之后落盘，
                //      会覆盖刚恢复的快照态（二次推进竞态，见 RoomAdventureService.restoreSnapshot）；
                //    - 不取消则新请求的 adventureReplyStream Phase 0.5 会 prevJob.join()
                //      等导演轮 LLM 跑完（可长达数分钟），表现为「一直显示请求动画、服务端收不到请求」；
                //    - 无等待取消：cancel() 置 isActive=false 后新 flow 跳过 join 立刻放行，
                //      同时后台协程在下一个挂起点终止，阻止陈旧伏笔/快照/细纲/谋划写回。
                adventureAgentService.cancelBackgroundTasksNoWait(userId, roomId)

                // 1. 定位触发消息（先验证后变更：定位失败/内容为空均不动任何数据）
                val aiRhId = message.roomHistoryId?.toIntOrNull()?.takeIf { it > 0 }
                val trigger = locateTriggerMessage(aiRhId, message.id)
                val triggerContent = trigger?.userDialogue
                if (trigger == null || triggerContent.isNullOrBlank()) {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_no_regen_user_message)
                    return@launch
                }

                // 2. 恢复快照（回滚装备/道具/任务状态 + actor_schemes 世界推进态）
                val restored = roomAdventureService.restoreSnapshot(snapshotId)
                if (!restored) {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_restore_snapshot_failed)
                    return@launch
                }

                // 2.5 删前取重回复用锚点：被删轮次**实际执行过**的剧情指导，随请求传给服务端直接复用
                //     （跳过 Phase 4r 的 A+B 重跑，一次重回省 2 跳异步 LLM）。
                //     坐标约定（2026-09-11 前置B产物迁移）：record k 的 preview = 第 k+1 轮的指导，
                //     关模式下指导落在被删记录的**前一条** AI 记录上（6.5-merge 落 N-1），故被删记录
                //     无预告时向前回溯最近一条带预告的记录取锚；开模式被删记录自带预告（后台链落库），
                //     优先取被删记录维持现状。读不到/为空则传 null，服务端回退现有重跑通路（软兜底，不报错）。
                val revisitAnchor = aiRhId?.let { id ->
                    try {
                        roomDialogueHistoryRepo.getById(id)?.let { record ->
                            val preview = record.plotPreviewState?.takeIf { it.isNotBlank() }
                                ?: roomDialogueHistoryRepo.getDialoguesByRoomAndUser(
                                    roomId = roomId, userId = userId,
                                    orderByAsc = false, onlySuccess = true,
                                    sceneId = record.sceneId, limit = 5
                                ).firstOrNull {
                                    it.roomHistoryId < id && !it.systemDialogue.isNullOrBlank() &&
                                            !it.plotPreviewState.isNullOrBlank()
                                }?.plotPreviewState
                            preview?.let { anchorPreview ->
                                RevisitDirectorAnchor(
                                    previewState = anchorPreview,
                                    chapterPreview = record.chapterPreview,
                                    chapterPreviewIntents = record.chapterPreviewIntents
                                )
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("AIRoomVM", "Revisit: failed to read reuse anchor aiRhId=$id, falling back to director re-run: ${e.message}")
                        null
                    }
                }

                // 3. 移除旧的 AI 回复（从 UI 和 DB）
                if (aiRhId != null) {
                    roomCardService.revokeAiMessage(aiRhId, userId, roomId)
                }
                _messages.update { list -> list.filter { it.id != message.id } }

                // 4. 移除旧触发消息：revokeUserMessage 按 chat_no 整批删除并级联清理
                //    RAG/NPC 记忆/伏笔（与撤回同一口径，同轮 AI 回复已在步骤 3 先行删除）
                val triggerRhId = trigger.roomHistoryId
                val triggerInUi = triggerRhId > 0 && _messages.value.any {
                    it.roomHistoryId?.toIntOrNull() == triggerRhId
                }
                val removed = roomCardService.revokeUserMessage(triggerRhId, userId, roomId)
                if (!removed) {
                    // 删除失败时 UI 移除照常执行（与 fastForwardMessage 同一口径：UI 已移除，仅记日志）
                    Log.w("AIRoomVM", "Revisit: failed to remove old trigger message roomHistoryId=$triggerRhId")
                }
                _messages.update { list ->
                    list.filter { it.roomHistoryId?.toIntOrNull() != triggerRhId }
                }

                // 5. 用原始输入重新执行：真实用户消息（在 UI 列表中）→ 重发原文；
                //    点名触发消息（userContentVisible=0，不进 UI 列表）→ 重新触发该角色
                if (triggerInUi) {
                    sendMessage(triggerContent, revisitAnchor = revisitAnchor)
                } else {
                    val roleId = message.roleId ?: "999"
                    triggerRoleReply(roleId, message.roleName, message.roleHeadImg, revisitAnchor = revisitAnchor)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_revisit_failed_detail, e.message ?: "")
            } finally {
                isFastForwarding = false
            }
        }
    }

    /**
     * 定位触发指定 AI 回复的用户类消息（「重回」用）：
     * 真源优先——DB 中该 AI 记录之前最近一条 user_dialogue 非空的记录
     * （真实用户消息 userContentVisible=1 / 点名触发消息 userContentVisible=0，两类均命中）；
     * AI 消息无有效 roomHistoryId 时，回退到 UI 消息列表向前扫描后再按 roomHistoryId 回查 DB。
     */
    private suspend fun locateTriggerMessage(
        aiRhId: Int?,
        aiMessageId: String
    ): RoomDialogueHistoryEntity? {
        if (aiRhId != null) {
            val row = roomDialogueHistoryRepo.getNearestUserInputBefore(
                roomId = roomId,
                userId = userId,
                beforeId = aiRhId,
                sceneId = sceneId.takeIf { it.isNotBlank() }
            )
            if (row != null) return row
        }
        val uiTrigger = findNearestUserMessageBefore(_messages.value, aiMessageId)
            ?: return null
        val rhId = uiTrigger.roomHistoryId?.toIntOrNull()?.takeIf { it > 0 }
            ?: return null
        // 回退路径不做归属复核（rhId 来自本会话 UI 列表，可信）；行归属由后续
        // revokeUserMessage 内部的 userId/roomId 校验兜底，不匹配时删除安全空转。
        return roomDialogueHistoryRepo.getById(rhId)
    }

    // ===== 触发角色回复（路由：冒险 ReAct / 普通群聊） =====
    /** @param revisitAnchor 重回复用锚点：仅「重回」传入，普通点名用默认 null（见 [sendMessage]） */
    fun triggerRoleReply(
        roleId: String,
        roleName: String?,
        roleHeadImg: String?,
        revisitAnchor: RevisitDirectorAnchor? = null
    ) {
        if (_isStreaming.value) {
            _toastMessage.value = AppLocale.string(R.string.roomvm_wait_reply_finish)
            return
        }
        _isStreaming.value = true
        _loadingRoleId.value = roleId

        val loadingId = snowflakeIdGenerator.nextIdString()
        val loadingMsg = RoomMessage(
            id = loadingId,
            content = "",
            type = MessageType.AI,
            roleId = roleId,
            roleName = roleName,
            roleHeadImg = ImagePathResolver.resolve(getApplication(),roleHeadImg),
            isStreaming = true
        )
        _messages.update { it + loadingMsg }

        // 路由判断：冒险模式 → ReAct 管道
        // 存到 streamJob，使 stopReceiving() 能取消该请求（含终止 LLM 网络调用）
        streamJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val roomCard = roomCardRepo.getByRoomId(roomId)
                val isAdventure = roomCard?.roomType == "adventure"

                if (isAdventure) {
                    triggerRoleReplyAdventure(roleId, roleName, roleHeadImg, loadingId, loadingMsg, revisitAnchor)
                } else {
                    triggerRoleReplyNormal(roleId, roleName, roleHeadImg, loadingId, loadingMsg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.update { list -> list.filter { it.id != loadingId } }
                val detail = "${e.javaClass.simpleName}: ${e.message}\n${e.stackTrace.take(5).joinToString("\n") { "  at $it" }}"
                android.util.Log.e("AIRoomVM", "Failed to trigger reply", e)
                insertErrorMessage(AppLocale.string(R.string.roomvm_trigger_reply_failed_detail, detail))
            } finally {
                // 仅当 streamJob 仍为本轮 job 时才清理，避免误伤 stop 后新发起的请求
                if (streamJob === kotlin.coroutines.coroutineContext[Job]) {
                    _isStreaming.value = false
                    _loadingRoleId.value = null
                    streamJob = null
                }
            }
        }
    }

    /**
     * 冒险 ReAct 模式：角色/旁白Mark触发发言
     *
     * - 旁白 (roleId=999): 等同于用户推进剧情
     * - 角色 (roleId≠999): 只读工具查询 + 第一人称角色发言，不修改世界状态
     */
    private suspend fun triggerRoleReplyAdventure(
        roleId: String,
        roleName: String?,
        roleHeadImg: String?,
        loadingId: String,
        loadingMsg: RoomMessage,
        revisitAnchor: RevisitDirectorAnchor? = null
    ) {
        val isNarrator = roleId == "999"
        val effectiveSceneId = sceneId.takeIf { it.isNotBlank() }

        // 构造触发消息
        var userMessage = if (isNarrator) {
            // 章节名由服务端补全：关模式下本轮导演B报告在回复前（Phase 4r）才产出，此处拿不到；
            // 服务端拿到本轮指导后补成「续写下一章《章节名》」并回写本触发记录
            // （见 AdventureAgentService Phase 4/5、buildContinueNextChapterCommand）
            CONTINUE_NEXT_CHAPTER_PREFIX
        } else {
            "请以${roleName ?: "角色"}的身份进行发言。"
        }
//        val userInfoMap = userInfoService.getUserInfo(userId)
//        if(userInfoMap["ctrlByScene"]==0){
//            userMessage += "禁止操控"+userInfoMap["userName"]+"主动说话和主动做出动作，可以描述环境和 NPC 的言行\n\n"
//        }else{
//            userMessage += "需要结合用户设定操控"+userInfoMap["userName"]+"进行对话/研究/修炼/探索/突破/战斗等等任何行为，结合剧情调整"+userInfoMap["userName"]+"在故事中的存在感\n\n"
//        }

        // 角色发言时预加载角色设定描述
        // 优先从 RoomMapRoleInfoEntity 读取（初始化时已种子写入或 NPC 对账已创建）
        // 其次回退到 roleCard.customContent（原始角色卡片文本）
        val roleDescription = if (!isNarrator) {
            try {
                val roleInfo = roomMapRoleInfoRepo.getAll(
                    roomId = roomId, sceneId = effectiveSceneId, roleName = roleName
                ).firstOrNull()
                roleInfo?.roleDesc?.takeIf { it.isNotBlank() }
                    ?: roleCardRepo.getByRoleId(roleId)?.customContent?.takeIf { it.isNotBlank() }
            } catch (_: Exception) { null }
        } else null

        // 记录触发消息用于 resendLastMessage（旁白模式需重建 userMessage 上下文）；
        // 「重回」的触发消息定位走 DB 真源，不依赖会话级变量
        lastUserMessageContent = userMessage

        val fullContent = StringBuilder()
        var isTransitionMode = false

        try {
            adventureAgentService.adventureReplyStream(
                userMessage = userMessage,
                userId = userId,
                roomId = roomId,
                sceneId = effectiveSceneId,
                triggeredRoleId = if (isNarrator) null else roleId,
                triggeredRoleName = if (isNarrator) null else roleName,
                triggeredRoleHeadImg = if (isNarrator) null else ImagePathResolver.resolve(getApplication(),roleHeadImg),
                triggeredRoleDescription = roleDescription,
                isTriggerMessage = true,
                revisitAnchor = revisitAnchor
            ).collect { event ->
                when (event["type"]) {
                    "user_message" -> {
                        val rhId = event["roomHistoryId"] as? String
                        if (rhId != null) {
                            Log.d("AIRoomVM", "Trigger message stored: roomHistoryId=$rhId")
                        }
                    }
                    "tool_calls" -> {
                        Log.d("AIRoomVM", "Role speech tool calls: ${event["count"]}: ${event["tools"]}")
                    }
                    "snapshot" -> {
                        val sid = event["snapshotId"] as? String
                        if (sid != null && sid.isNotBlank()) {
                            _messages.update { list ->
                                list.map { if (it.id == loadingId) it.copy(snapshotId = sid) else it }
                            }
                        }
                    }
                    "transition" -> {
                        isTransitionMode = true
                        val text = event["text"] as? String ?: return@collect
                        fullContent.clear()
                        fullContent.append(text)
                        publishStreamingChunk(loadingId, fullContent, force = true)
                    }
                    "chunk" -> {
                        val text = event["text"] as? String ?: return@collect
                        if (isTransitionMode) {
                            fullContent.clear()
                            fullContent.append(text)
                            isTransitionMode = false
                            publishStreamingChunk(loadingId, fullContent, force = true)
                        } else {
                            fullContent.append(text)
                            publishStreamingChunk(loadingId, fullContent, force = false)
                        }
                    }
                    // 续写开始时移除上次中断追加的 "..."，让续写内容覆盖三个点
                    "remove_suffix" -> {
                        val chars = (event["chars"] as? Int) ?: 3
                        if (chars > 0) {
                            val current = fullContent.toString()
                            fullContent.clear()
                            fullContent.append(current.dropLast(chars))
                            publishStreamingChunk(loadingId, fullContent, force = true)
                        }
                    }
                    "ai_message" -> {
                        val rhId = event["roomHistoryId"] as? String
                        if (rhId != null) {
                            _messages.update { list ->
                                list.map { if (it.id == loadingId) it.copy(roomHistoryId = rhId) else it }
                            }
                        }
                    }
                    "retry_status" -> {
                        // Phase 4r 同步重跑导演A+B 中（最长 240s）：loading 气泡显示重跑提示。
                        // 不动 fullContent——重跑成功后主LLM首 chunk 直接覆盖气泡；失败则 error 分支收尾
                        val text = event["message"] as? String ?: return@collect
                        _messages.update { list ->
                            list.map { if (it.id == loadingId) it.copy(content = text) else it }
                        }
                    }
                    "error" -> {
                        val errorText = event["message"] as? String ?: AppLocale.string(R.string.roomvm_unknown_error)
                        insertErrorMessage(AppLocale.string(R.string.roomvm_adventure_role_speak_error_detail, errorText))
                        return@collect
                    }
                }
            }
            // 完成流式：节流可能漏发最后一段，此处强制发布最终完整文本再翻转流式标记
            _messages.update { list ->
                list.map { if (it.id == loadingId) it.copy(content = fullContent.toString(), isStreaming = false) else it }
            }
            // 老旧记忆总结已自包含于 AdventureAgentService.adventureReplyStream 内部触发（含角色触发发言）
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _messages.update { list -> list.filter { it.id != loadingId } }
            val detail = "${e.javaClass.simpleName}: ${e.message}\n${e.stackTrace.take(5).joinToString("\n") { "  at $it" }}"
            android.util.Log.e("AIRoomVM", "Adventure reply failed", e)
            insertErrorMessage(AppLocale.string(R.string.roomvm_trigger_reply_failed_detail, detail))
        }
    }

    /**
     * 普通群聊模式：角色/旁白Mark触发发言（原有逻辑）
     */
    private suspend fun triggerRoleReplyNormal(
        roleId: String,
        roleName: String?,
        roleHeadImg: String?,
        loadingId: String,
        loadingMsg: RoomMessage
    ) {
        val fullContent = StringBuilder()
        var lastUpdateTime = 0L
        try {
            roomCardService.sendByRoleStream(
                roomId = roomId,
                roleId = roleId,
                userId = userId,
                systemDialogue = null,
                sceneId = sceneId.takeIf { it.isNotBlank() }
            ).collect { event ->
                when (event["type"]) {
                    "chunk" -> {
                        val text = event["text"] as? String ?: ""
                        fullContent.append(text)
                        val now = System.currentTimeMillis()
                        if (now - lastUpdateTime >= 16) {
                            lastUpdateTime = now
                            val display = RoomAIService.dealOutMsg(
                                fullContent.toString()
                                    .replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), ""),
                                roleName ?: "Mark"
                            )
                            _messages.update { list ->
                                list.map {
                                    if (it.id == loadingId) it.copy(content = display)
                                    else it
                                }
                            }
                        }
                    }
                    "error" -> {
                        _messages.update { list -> list.filter { it.id != loadingId } }
                        insertErrorMessage(AppLocale.string(R.string.roomvm_trigger_reply_failed_detail, event["message"] ?: AppLocale.string(R.string.roomvm_unknown_error)))
                        _isStreaming.value = false
                        _loadingRoleId.value = null
                        return@collect
                    }
                    "complete" -> {
                        val reply = event["system_dialogue"] as? String ?: fullContent.toString()
                        val rhId = event["room_history_id"]?.toString()
                        val rid = event["role_id"] as? String
                        val rn = event["role_name"] as? String
                        val rimg = event["role_head_img"] as? String
                        _messages.update { list ->
                            list.map {
                                if (it.id == loadingId) it.copy(
                                    content = reply,
                                    roomHistoryId = rhId,
                                    roleId = rid,
                                    roleName = rn,
                                    roleHeadImg = ImagePathResolver.resolve(getApplication(),rimg),
                                    isStreaming = false
                                )
                                else it
                            }
                        }
                        _isStreaming.value = false
                        _loadingRoleId.value = null
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e  // 用户主动终止，不视为错误
        } catch (e: Exception) {
            _messages.update { list -> list.filter { it.id != loadingId } }
            val detail = "${e.javaClass.simpleName}: ${e.message}\n${e.stackTrace.take(5).joinToString("\n") { "  at $it" }}"
            android.util.Log.e("AIRoomVM", "Normal reply failed", e)
            insertErrorMessage(AppLocale.string(R.string.roomvm_trigger_reply_failed_detail, detail))
        } finally {
            // 确保最后的内容被刷新
            if (fullContent.isNotEmpty()) {
                val finalDisplay = RoomAIService.dealOutMsg(
                    fullContent.toString()
                        .replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), ""),
                    roleName ?: "Mark"
                )
                _messages.update { list ->
                    list.map {
                        if (it.id == loadingId) it.copy(content = finalDisplay)
                        else it
                    }
                }
            }
            // 仅当 streamJob 仍为本轮 job 时才清理，避免误伤 stop 后新发起的请求
            if (streamJob === kotlin.coroutines.coroutineContext[Job]) {
                _isStreaming.value = false
                _loadingRoleId.value = null
            }
        }
    }

    // ===== 编辑消息 =====
    fun editMessage(messageId: String, newContent: String, roomHistoryId: String?) {
        viewModelScope.launch {
            try {
                val rhId = roomHistoryId?.toIntOrNull()?.takeIf { it > 0 }
                    ?: throw IllegalArgumentException(AppLocale.string(R.string.roomvm_missing_room_history_id))
                val success = roomCardService.updateRoomMessage(rhId, userId, roomId, newContent)
                if (success) {
                    _messages.update { list -> list.map { if (it.id == messageId) it.copy(content = newContent) else it } }
                } else {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_edit_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_edit_failed_detail, e.message ?: "")
            }
        }
    }

    // ===== 撤回消息 =====
    fun revokeMessage(roomHistoryId: String?, type: String) {
        viewModelScope.launch {
            try {
                val rhId = roomHistoryId?.toIntOrNull()?.takeIf { it > 0 }
                    ?: throw IllegalArgumentException(AppLocale.string(R.string.roomvm_missing_room_history_id))

                // 撤回前停止进行中的生成（撤回会改变对话上下文，旧轮生成/状态已过时）：
                // - 冒险模式：协作式优雅停止（requestStop + cancelActiveCall）。不能直接 cancel
                //   协程——取消会在恢复点抛 JobCancellationException，触发 ART "No pending
                //   exception expected" 崩溃（见 resetRoom 注释）。有界 join 等待流退出，
                //   避免其 Phase 6 在撤回后仍新落一条 AI 记录。
                // - 普通群聊：维持 streamJob?.cancel()（普通流无此 ART 崩溃风险，见 stopReceiving）。
                // - 先移除流式气泡：被中断的生成不会落库，界面不应残留半截内容；后续 chunk
                //   事件因消息已不存在而 no-op，不会复活（publishStreamingChunk 仅 map 现有列表）。
                val inFlightStream = streamJob
                var joinTimedOut = false
                if (inFlightStream?.isActive == true) {
                    _messages.update { list -> list.filter { !it.isStreaming } }
                    if (isAdventureRoom) {
                        adventureAgentService.requestStop()
                        roomAdventureCallService.cancelActiveCall()
                        joinTimedOut = withTimeoutOrNull(5_000) { inFlightStream.join() } == null
                    } else {
                        inFlightStream.cancel()
                    }
                }
                if (joinTimedOut) {
                    // 流未在超时内退出（可能仍持有 mainFlowLocks）：保持 _isStreaming 锁定并保留
                    // streamJob 引用，待流退出后由其 finally 复位（身份守卫匹配）。此时提前解锁
                    // 会让用户立即重发并在 mainMutex 上排队，形成永久 loading（与 Phase 0.5
                    // join 挂死同族）。撤回删除本身可继续执行：stopRequested 已保证流的 Phase 6
                    // 不会落库（见 resetRoom 注释）。
                    _toastMessage.value = AppLocale.string(R.string.roomvm_stopping_previous_reply_retry)
                } else {
                    if (streamJob === inFlightStream) {
                        streamJob = null
                    }
                    _isStreaming.value = false
                    _loadingRoleId.value = null
                }
                // 冒险模式：无等待取消后台 6.5 叙事提取（伏笔/快照/预告），
                // 阻止基于旧对话轮次计算的陈旧状态写回（与 重回 同一设计）。
                if (isAdventureRoom) {
                    adventureAgentService.cancelBackgroundTasksNoWait(userId, roomId)
                }

                val success = if (type == "user") {
                    roomCardService.revokeUserMessage(rhId, userId, roomId)
                } else {
                    roomCardService.revokeAiMessage(rhId, userId, roomId)
                }
                if (success) {
                    _messages.update { list -> list.filter { it.roomHistoryId != roomHistoryId } }
                } else {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_revoke_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_revoke_failed_detail, e.message ?: "")
            }
        }
    }

    // ===== 重置房间 =====
    fun resetRoom() {
        viewModelScope.launch {
            try {
                // 停止进行中的 LLM 流式回复（含中断续写重试）：
                // 不能直接 cancel 协程 —— 取消会在恢复点抛 JobCancellationException，
                // 触发 ART "No pending exception expected" 崩溃（native abort，try/catch 无法捕获，
                // 见 stopReceiving 与 AdventureAgentService 流式循环的注释）。
                // 改为协作式优雅停止：设置 stopRequested + cancel 底层 OkHttp call
                // （解除阻塞式 readUtf8Line），流式循环检测到标志后优雅退出，不抛取消异常。
                // 有界 join 等待任务完全退出：若不等待，clearMemory 清空 room_dialogue_history 后，
                // 流式任务的 Phase 6 仍会把 AI 回复 create 回数据库，形成「界面不可见但下一轮
                // 请求报文可见」的幽灵历史记录，导致 LLM 被残留回复带偏。
                // 有界超时兜底：stopRequested + cancelActiveCall 已保证流立即退出，
                // 极端情况下（挂起点在非流式段）超时后放行，其 Phase 6 因 stopRequested 判定不会落库。
                val inFlightStream = streamJob
                if (inFlightStream?.isActive == true) {
                    adventureAgentService.requestStop()
                    roomAdventureCallService.cancelActiveCall()
                    withTimeoutOrNull(5_000) { inFlightStream.join() }
                }
                // 仅当 streamJob 未被新请求覆盖时才清空，避免误伤 join 期间新发起的回复
                if (streamJob === inFlightStream) {
                    streamJob = null
                }
                _isStreaming.value = false
                _loadingRoleId.value = null

                // 取消进行中的后台叙事提取任务（Phase 6.5：摘要/RAG/伏笔/快照/预告）。
                // 该任务运行在 AdventureAgentService 独立的 serviceScope，不随 streamJob 取消；
                // 若不取消，清库之后它会把旧伏笔写回 adventure_foreshadowing 表（INSERT 幂等重插），
                // 导致「点击重置对话后历史伏笔信息仍未清空」。
                adventureAgentService.cancelBackgroundTasks(userId, roomId)

                if (sceneId.isNotBlank()) {
                    // --- Layer 3: 纯运行时数据 → 全量删除 ---
                    roomRoleTaskRepo.deleteByRoomAndScene(roomId, sceneId)
                    roomAdventureSnapshotRepo.deleteByUserRoomScene(userId, roomId, sceneId)
                    roomMapRoleMemoryRepo.deleteByRoomAndScene(roomId, sceneId)  // NPC交互记忆
                    roomRagIndexRepo.deleteByRoomAndScene(roomId, sceneId)       // RAG多粒度语义索引
                    foreshadowingRepo.deleteByRoomAndScene(roomId, sceneId)  // 结构化伏笔
                    entityEventMemoryRepo.deleteByRoomAndScene(roomId, sceneId)  // 实体事件记忆
                    roomMonsterSceneStateRepo.deleteByRoomAndScene(roomId, sceneId)  // 怪物场景状态
                    // 世界独立运转推进态（actor_schemes，room 级推进状态）：重置对话须一并清空，
                    // 否则重置后首轮导演 A/B 仍注入「上轮世界独立运转」残留谋划（mergeActorSchemes 连续性基准污染新剧情）
                    actorSchemeRepo.clearSchemes(roomId)
                    // 完整副本推进态：重置对话一并清空，否则重置后残留副本继续注入导演（副本目标与新剧情脱节）
                    dungeonRepo.clearDungeon(roomId)
                    // 金手指线：重置对话一并清空（room 级），重开故事重新种子提取
                    goldenFingerRepo.clearByRoom(roomId)
                    // 全书大纲：重置对话一并清空（room 级），重开故事重新生成（单行制 UNIQUE(room_id)，须防残留行挡住 Phase 6.9 幂等闸）
                    worldOutlineRepo.clearByRoom(roomId)

                    // --- Layer 2: 场景种子数据 → 重置到初始值 ---
                    // 用户冒险状态：通过 RoomAdventureService.playerCache 重置（旧表已废弃）
                    roomAdventureService.playerCache = null // 下一轮 ReAct 会从空快照重新初始化

                    // AI 成员场景数据：room_member_scene_data 表已废弃，数据由 RoomMapRoleInfoEntity 统一管理
                    // NPC 动态数据：清空 NPC 对账产生的运行时 NPC 和种子 NPC 的动态字段 → 重新种子写入
                    // 先取消进行中的人设提取，并丢弃通道中该场景的待处理写入，
                    // 防止删除后进行中的 Phase 2/残留异步写入把旧数据重建回场景层。
                    // （同步删除：seedSceneMembersIfNeeded 立即读取此表，需保证删除已落盘）
                    personaSeedJob?.cancel()
                    personaSeedJob = null
                    roomAdventureService.roleInfoUpdateChannel?.purge(roomId, sceneId)
                    roomMapRoleInfoRepo.deleteByRoomAndScene(roomId, sceneId)
                    // 场景级地图：清空 6.5d 新增的地图和模板副本 → 重新复制
                    roomMapRepo.deleteByRoomAndScene(roomId, sceneId)
                    seedSceneMembersIfNeeded(sceneId)

                    // 场景故事状态字段：清空基于已删除对话历史生成的剧情方向/伏笔；
                    // characterSnapshot 保留开场白基线快照，供重置后首轮复用（不重复 LLM 提取，
                    // 见 AdventureAgentService Phase 4x.1——开场白不变，初始快照确定性相同）
                    try {
                        val cleared = roomCardSceneRepo.saveScene(
                            sceneId = sceneId,
                            userId = userId,
                            roomId = roomId,
                            foreshadowing = ""
                        )
                        if (!cleared) {
                            Log.w("AIRoomVM", "Failed to clear scene story state: scene missing or permission denied")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("AIRoomVM", "Failed to clear scene story state: ${e.message}")
                    }

                    // --- 对话历史 + 重建开场白 ---
                    val clearResult = roomCardSceneService.clearMemory(sceneId, userId, roomId)
                    if (clearResult.isFailure) {
                        Log.w("AIRoomVM", "Failed to clear dialogue history: ${clearResult.exceptionOrNull()?.message}")
                    }
                } else {
                    roomCardService.resetRoom(userId, roomId)
                }
                _messages.value = emptyList()
                loadInitialHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_reset_failed_detail, e.message ?: "")
            }
        }
    }

    /**
     * 确保场景下存在 NPC 种子数据（幂等）。
     *
     * room_member_scene_data 表已废弃，角色数据由 RoomMapRoleInfoEntity 统一管理。
     *
     * 调用时机：
     * - 首次初始化场景（initialize）
     * - 重置对话后重建种子数据（resetRoom）
     *
     * Phase 1.5: 复制模板层 NPC（sceneId=""）到场景层，创建独立副本供场景内查询更新
     *           → 同步执行，模板层是房间级基础数据，场景层是独立副本
     * Phase 1.6: 复制模板层地图（sceneId=""）到场景层，创建独立副本供场景内地图变更
     *           → 同步执行，后续 6.5d 新地图发现写入场景级数据
     * Phase 2: 逐成员提取人设 → 种子写入 room_map_role_info（已存在则跳过）
     *           → 异步执行，不阻塞 UI 初始化；人设数据仅在 AI 角色发言时才需要
     */
    private suspend fun seedSceneMembersIfNeeded(sceneId: String) {
        // room_member_scene_data 表已废弃，数据由 RoomMapRoleInfoEntity 统一管理
        // 取消上一轮可能仍在进行的人设提取（重置/切换场景时防止旧提取结果写回新场景层）
        personaSeedJob?.cancel()
        personaSeedJob = null
        val existingNpcs = try {
            roomMapRoleInfoRepo.getAll(roomId = roomId, sceneId = sceneId, limit = 1)
        } catch (_: Exception) { emptyList() }
        if (existingNpcs.isEmpty()) {
            val members = roomMemberRepo.getMembersByRoom(roomId)
            // Phase 1.5: 复制模板层 NPC（sceneId=""）到场景层，创建独立副本供场景内查询更新
            copyTemplateNpcsToScene(sceneId)
            // Phase 1.6: 复制模板层地图（sceneId=""）到场景层，创建独立副本供场景内地图变更
            roomAdventureService.copyTemplateMapsToScene(roomId, sceneId)
            // Phase 1.7: 复制已同步落库（Phase 1.5 改为同步写入），此处先检查各成员是否已有完整人设。
            // 全部就绪时直接跳过 Phase 2，保证重置对话后不再重复触发 LLM 提取（"重置复制、不走 LLM"目标）。
            // 按 roleId 精确匹配（模板复制与种子写入均以 roleId 为键；按 roleName 匹配可能误中同名运行时 NPC）
            val sceneNpcs = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
            val membersNeedExtraction = members.any { member ->
                val existing = sceneNpcs.firstOrNull { it.roleId == member.roleId }
                existing == null || existing.roleDesc.isNullOrBlank()
            }
            if (!membersNeedExtraction) return
            // Phase 2: 并发提取各成员人设 + 种子写入 RoomMapRoleInfoEntity
            // 使用独立协程避免 LLM API 调用阻塞 UI 初始化
            // 使用 coroutineScope + async 并发提取，最多 4 个成员可同时调用 LLM，大幅缩短总耗时
            // 保存到 personaSeedJob，供 resetRoom/切换场景时取消
            personaSeedJob = viewModelScope.launch(Dispatchers.IO) {
                // 获取场景开场白，辅助 LLM 推断角色的常驻地图和身份
                val openingLine = try {
                    roomCardService.getRoomOpeningLine(roomId, userId)
                } catch (_: Exception) { null }
                coroutineScope {
                    members.map { member ->
                        async(Dispatchers.IO) {
                            try {
                                val roleCard = roleCardRepo.getByRoleId(member.roleId)
                                val raw = roleCard?.customContent

                                // 检查是否已存在场景层 NPC 记录（按 roleId 精确匹配，模板复制/种子写入均以 roleId 为键）
                                val existingRoleInfo = roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                                    .firstOrNull { it.roleId == member.roleId }

                                // 已有完整 roleDesc 数据，跳过
                                if (existingRoleInfo != null && !existingRoleInfo.roleDesc.isNullOrBlank()) {
                                    return@async
                                }

                                // 查找模板层记录（sceneId=""），补齐云端预设字段
                                // 防止 seed 创建场景层记录时丢失 homeMapName/identity 等云端数据
                                val templateRoleInfo = roomMapRoleInfoRepo.getAll(
                                    roomId = roomId, sceneId = ""
                                ).firstOrNull { it.roleId == member.roleId }

                                // 尝试 LLM 提取人设（可能失败返回 null），传入开场白辅助推断地图/身份
                                val extracted = if (!raw.isNullOrBlank()) {
                                    personaExtractionService.extractPersona(
                                        raw, roleCard.roleName, userId, openingLine
                                    )
                                } else null

                                if (extracted != null && extracted.roleDesc.isNotBlank()) {
                                    // 提取成功：创建或更新（LLM 提取值优先，模板层回退兜底）
                                    if (existingRoleInfo == null) {
                                        val entity = RoomMapRoleInfoEntity(
                                            roleId = member.roleId,
                                            roomId = roomId,
                                            sceneId = sceneId,
                                            roleName = member.roleName,
                                            roleDesc = extracted.roleDesc,
                                            powerDesc = extracted.powerDesc
                                                ?: templateRoleInfo?.powerDesc,
                                            itemList = templateRoleInfo?.itemList,
                                            equipList = templateRoleInfo?.equipList,
                                            roleStatus = "健康",
                                            nowMapId = templateRoleInfo?.nowMapId,
                                            homeMapName = extracted.homeMapName?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.homeMapName,
                                            identity = extracted.identity?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.identity,
                                            codeName = extracted.codeName.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.codeName,
                                            attitude = templateRoleInfo?.attitude,
                                            impression = templateRoleInfo?.impression,
                                            relationDesc = extracted.relationDesc?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.relationDesc,
                                            relationMemory = templateRoleInfo?.relationMemory,
                                            secretPlan = extracted.secretPlan?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.secretPlan,
                                            martialArt = extracted.martialArt?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.martialArt,
                                            createdAt = System.currentTimeMillis(),
                                            updatedAt = System.currentTimeMillis()
                                        )
                                        // 写入场景层（使用 insert 而非 update：首轮初始化时记录不存在，@Update 会静默失败）
                                        roomAdventureService.insertRoleInfosAsync(listOf(entity))
                                        // 同时写入模板层 (sceneId="")，供重置对话时复制，避免重复 LLM 提取
                                        try {
                                            roomMapRoleInfoRepo.save(entity.copy(sceneId = ""))
                                        } catch (_: Exception) {}
                                    } else {
                                        val updatedEntity = existingRoleInfo.copy(
                                            roleDesc = extracted.roleDesc,
                                            codeName = extracted.codeName.takeIf { it.isNotBlank() }
                                                ?: existingRoleInfo.codeName,
                                            // LLM 提取值优先，已存值次之，模板回退兜底
                                            homeMapName = existingRoleInfo.homeMapName
                                                ?: extracted.homeMapName?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.homeMapName,
                                            identity = existingRoleInfo.identity
                                                ?: extracted.identity?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.identity,
                                            powerDesc = existingRoleInfo.powerDesc
                                                ?: extracted.powerDesc
                                                ?: templateRoleInfo?.powerDesc,
                                            itemList = existingRoleInfo.itemList
                                                ?: templateRoleInfo?.itemList,
                                            equipList = existingRoleInfo.equipList
                                                ?: templateRoleInfo?.equipList,
                                            nowMapId = existingRoleInfo.nowMapId
                                                ?: templateRoleInfo?.nowMapId,
                                            attitude = existingRoleInfo.attitude
                                                ?: templateRoleInfo?.attitude,
                                            impression = existingRoleInfo.impression
                                                ?: templateRoleInfo?.impression,
                                            relationDesc = existingRoleInfo.relationDesc
                                                ?: extracted.relationDesc?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.relationDesc,
                                            relationMemory = existingRoleInfo.relationMemory
                                                ?: templateRoleInfo?.relationMemory,
                                            secretPlan = existingRoleInfo.secretPlan
                                                ?: extracted.secretPlan?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.secretPlan,
                                            martialArt = existingRoleInfo.martialArt
                                                ?: extracted.martialArt?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.martialArt,
                                            updatedAt = System.currentTimeMillis()
                                        )
                                        // 写入场景层
                                        roomAdventureService.updateRoleInfoAsync(
                                            updatedEntity,
                                            updatedFields = setOf(
                                                "roleDesc", "codeName", "homeMapName", "identity",
                                                "powerDesc", "itemList", "equipList", "nowMapId",
                                                "attitude", "impression", "relationDesc", "relationMemory",
                                                "secretPlan", "martialArt"
                                            )
                                        )
                                        // 同时写入模板层 (sceneId="")，供重置对话时复制，避免重复 LLM 提取
                                        try {
                                            roomMapRoleInfoRepo.save(updatedEntity.copy(sceneId = ""))
                                        } catch (_: Exception) {}
                                    }
                                } else if (existingRoleInfo == null) {
                                    // 提取失败但骨架记录不存在：创建空骨架，roleDesc 留空
                                    // system prompt 构建时 summarizeRoleInfo 会降级使用 role_card.customContent
                                    // 重试路径：
                                    //   1. NPC 对账 UPDATE → reconcileNpcs 中 existingLen==0 会覆盖写入
                                    //   2. 场景重置(resetRoom) → 重新触发 seedSceneMembersIfNeeded
                                    // 使用 insertRoleInfosAsync 而非 updateRoleInfoAsync：
                                    //   首轮初始化时记录不存在，@Update 会静默失败
                                    roomAdventureService.insertRoleInfosAsync(listOf(
                                        RoomMapRoleInfoEntity(
                                            roleId = member.roleId,
                                            roomId = roomId,
                                            sceneId = sceneId,
                                            roleName = member.roleName,
                                            roleDesc = null,
                                            powerDesc = extracted?.powerDesc
                                                ?: templateRoleInfo?.powerDesc,
                                            itemList = templateRoleInfo?.itemList,
                                            equipList = templateRoleInfo?.equipList,
                                            roleStatus = "健康",
                                            nowMapId = templateRoleInfo?.nowMapId,
                                            homeMapName = extracted?.homeMapName?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.homeMapName,
                                            identity = extracted?.identity?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.identity,
                                            codeName = templateRoleInfo?.codeName,
                                            attitude = templateRoleInfo?.attitude,
                                            impression = templateRoleInfo?.impression,
                                            relationDesc = extracted?.relationDesc?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.relationDesc,
                                            relationMemory = templateRoleInfo?.relationMemory,
                                            secretPlan = extracted?.secretPlan?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.secretPlan,
                                            martialArt = extracted?.martialArt?.takeIf { it.isNotBlank() }
                                                ?: templateRoleInfo?.martialArt,
                                            createdAt = System.currentTimeMillis(),
                                            updatedAt = System.currentTimeMillis()
                                        )
                                    ))
                                }
                                // else: 提取失败 + 骨架已存在 → 保持现状，roleDesc 仍为空，等后续重试
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("AIRoomVM", "Persona extraction/seed write failed for role ${member.roleName}: ${e.message}")
                            }
                        }
                    }.awaitAll()
                }
            }
        }
    }

    /**
     * 将模板层 NPC（sceneId=""）批量复制到场景层（sceneId=<实际场景ID>）。
     *
     * 模板层 NPC 是云端预设的房间级基础数据，场景层是独立副本供场景内查询和更新。
     * 仅在场景层尚无任何 NPC 记录时执行（幂等），避免重复复制。
     *
     * 与 [seedSceneMembersIfNeeded] 的 Phase 2 配合：
     * - 本方法先复制模板 NPC 到场景层（同步，纯 DB 操作）
     * - Phase 2 再对房间成员的 NPC 记录补充 LLM 提取的 roleDesc（异步）
     * - 场景重置（resetRoom）时先 deleteByRoomAndScene 再重新触发复制
     */
    private suspend fun copyTemplateNpcsToScene(sceneId: String) {
        try {
            // 幂等检查：场景层已有 NPC 记录则跳过
            val existingSceneNpcs = roomMapRoleInfoRepo.getAll(
                roomId = roomId, sceneId = sceneId, limit = 1
            )
            if (existingSceneNpcs.isNotEmpty()) {
                Log.d("AIRoomVM", "Scene-layer NPC already exists, skip template copy")
                return
            }
            // 查询模板层 NPC
            val templateNpcs = roomMapRoleInfoRepo.getAll(
                roomId = roomId, sceneId = ""
            )
            if (templateNpcs.isEmpty()) {
                Log.d("AIRoomVM", "No template-layer NPC data, skip copy")
                return
            }
            // 批量复制到场景层：roleId 保持不变，仅改变 sceneId
            // 复合主键 (roleId, roomId, sceneId) 不同，不会冲突
            val sceneNpcs = templateNpcs.map { template ->
                template.copy(
                    sceneId = sceneId,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
            }
            // 同步落库（不走异步通道）：seedSceneMembersIfNeeded 的 Phase 2 会立即同步读取场景层
            // 判断成员是否已有完整人设，若走通道插入则存在竞态——通道未消费完时 Phase 2 读到空，
            // 导致重置对话后仍重复触发 LLM 提取。
            roomMapRoleInfoRepo.saveAll(sceneNpcs)
            Log.d("AIRoomVM", "Template NPCs copied to scene layer: ${sceneNpcs.size}")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("AIRoomVM", "Failed to copy template NPCs to scene layer: ${e.message}")
        }
    }

    // ===== 菜单控制 =====
    fun showMessageMenu(messageId: String) {
        _selectedMessageId.value = messageId
        _isMenuExpanded.value = true
    }

    fun hideMessageMenu() {
        _isMenuExpanded.value = false
        _selectedMessageId.value = null
    }

    fun enterEditMode(messageId: String) {
        _editingMessageId.value = messageId
    }

    fun exitEditMode() {
        _editingMessageId.value = null
    }

    // ===== 工具方法 =====
    private fun formatTimestamp(millis: Long): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = millis }
        return "${cal.get(java.util.Calendar.YEAR)}-" +
                "${(cal.get(java.util.Calendar.MONTH) + 1).toString().padStart(2, '0')}-" +
                "${cal.get(java.util.Calendar.DAY_OF_MONTH).toString().padStart(2, '0')} " +
                "${cal.get(java.util.Calendar.HOUR_OF_DAY).toString().padStart(2, '0')}:" +
                "${cal.get(java.util.Calendar.MINUTE).toString().padStart(2, '0')}"
    }

    private fun formatCurrentTime(): String = formatTimestamp(System.currentTimeMillis())

    fun stopReceiving() {
        if (isAdventureRoom) {
            // 冒险模式：协作式优雅停止。
            // 不调用 streamJob?.cancel() —— 取消协程会在恢复点抛 JobCancellationException，
            // 触发 ART "No pending exception expected" 崩溃（native abort，try/catch 无法捕获）。
            // 改为：设置停止标志 + 直接 cancel 底层 OkHttp call（解除阻塞式 readUtf8Line），
            // 流式循环检测到标志后优雅退出；已显示的部分正文直接撤回（不保留半截内容）。
            adventureAgentService.requestStop()
            roomAdventureCallService.cancelActiveCall()
        } else {
            // 普通群聊分支：维持原取消逻辑（取消流式协程，OkHttp call 随协程取消而 cancel）
            streamJob?.cancel()
        }
        // 无论冒险/普通：点击停止后撤回流式中的 AI 消息（气泡 + 已接收的部分正文），
        // 界面表现为"本轮回复未发生"。消息仅存在于内存列表（未落库），移除即彻底撤回。
        _messages.update { list -> list.filter { !it.isStreaming } }
        // 同步恢复 UI 状态：停止流式动画与点名头像动画。
        // 协程侧的最终清理由 launch 的 finally 兜底（_isStreaming 等为幂等赋值）。
        _isStreaming.value = false
        _loadingRoleId.value = null
    }

    // ===== 背景图 =====
    fun resetBackgroundForNewScene() {
        _backgroundImageUrl.value = null
    }

    fun loadBackgroundImage(sceneId: String) {
        if (sceneId.isBlank()) return
        viewModelScope.launch {
            try {
                val scene = roomCardSceneRepo.getSceneById(sceneId)
                val imgPath = scene?.roleBackImg
                if (!imgPath.isNullOrBlank()) {
                    val file = File(imgPath)
                    if (file.exists()) {
                        _backgroundImageUrl.value = imgPath
                    } else {
                        _backgroundImageUrl.value = null
                    }
                } else {
                    _backgroundImageUrl.value = null
                }
            } catch (_: Exception) {}
        }
    }

    fun saveBackgroundImage(uri: Uri) {
        viewModelScope.launch {
            try {
                val context = getApplication<Application>()
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } ?: run {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_cannot_read_image)
                    return@launch
                }
                val backgroundsDir = File(context.filesDir, "backgrounds")
                if (!backgroundsDir.exists()) backgroundsDir.mkdirs()
                val fileName = "room_bg_${roomId}_${System.currentTimeMillis()}.jpg"
                val destFile = File(backgroundsDir, fileName)
                withContext(Dispatchers.IO) {
                    destFile.writeBytes(bytes)
                }
                val localPath = destFile.absolutePath
                val result = roomCardSceneService.updateRoomBackImg(
                    sceneId = sceneId,
                    userId = userId,
                    roomId = roomId,
                    roleBackImg = localPath
                )
                if (result.isSuccess) {
                    _backgroundImageUrl.value = localPath
                    _toastMessage.value = AppLocale.string(R.string.roomvm_background_updated)
                } else {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_background_save_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_background_save_failed_detail, e.message ?: "")
            }
        }
    }

    fun updateAutoScroll(enabled: Boolean) {
        _isAutoScrollEnabled.value = enabled
        viewModelScope.launch {
            try {
                userInfoRepo.updateUser(
                    userId = userId,
                    autoScroll = if (enabled) 1 else 0
                )
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_autoscroll_save_failed)
                _isAutoScrollEnabled.value = !enabled // 回滚
            }
        }
    }

    fun updateEyeCare(enabled: Boolean) {
        _isEyeCareEnabled.value = enabled
        prefs.edit().putBoolean("eye_care_$userId", enabled).apply()
    }

    // ========== 字体大小 & 气泡透明度 ==========

    fun updateFontSize(value: Int) {
        val clamped = value.coerceIn(12, 32)
        _fontSize.value = clamped
        viewModelScope.launch {
            try {
                userInfoRepo.updateUser(userId = userId, fontSize = clamped)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_fontsize_save_failed)
            }
        }
    }

    fun updateBubbleAlpha(value: Int) {
        val clamped = value.coerceIn(20, 100)
        _bubbleAlpha.value = clamped
        viewModelScope.launch {
            try {
                userInfoRepo.updateUser(userId = userId, bubbleAlpha = clamped)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_bubble_alpha_save_failed)
            }
        }
    }

    // ========== 深度思考开关 ==========

    private suspend fun loadThinkPreference() {
        try {
            val userInfo = userInfoRepo.getByUserId(userId)
            _isThinkEnabled.value = userInfo?.isThink != 0
        } catch (_: Exception) { }
    }

    fun toggleThinkMode() {
        viewModelScope.launch {
            try {
                val newValue = if (_isThinkEnabled.value) 0 else 1
                userInfoRepo.updateUser(userId = userId, isThink = newValue)
                _isThinkEnabled.value = newValue == 1
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_think_toggle_failed)
            }
        }
    }

    fun updateSceneBotReplyLength(value: Int) {
        _sceneBotReplyLength.value = value
        if (sceneId.isBlank()) return
        viewModelScope.launch {
            roomCardSceneService.updateBotReplyLength(
                sceneId = sceneId,
                userId = userId,
                roomId = roomId,
                sceneBotReplyLength = value
            )
        }
    }

    fun updateRoleReplyLength(value: Int) {
        _roleReplyLength.value = value
        if (sceneId.isBlank()) return
        viewModelScope.launch {
            roomCardSceneService.updateRoleReplyLength(
                sceneId = sceneId,
                userId = userId,
                roomId = roomId,
                roleReplyLength = value
            )
        }
    }

    fun refreshMembers() {
        viewModelScope.launch {
            try {
                val membersList = roomCardService.getRoomMembers(roomId, userId)
                _members.value = membersList.map { mem ->
                    RoomMember(
                        roleId = mem["roleId"] as? String ?: "",
                        roleName = mem["roleName"] as? String,
                        roleHeadImg = ImagePathResolver.resolve(getApplication(),mem["roleHeadImg"] as? String)
                    )
                }
            } catch (_: Exception) {}
        }
    }

    /**
     * 从 AIRoomItemScreen 返回时刷新聊天室信息（名称和头像），
     * 确保顶部栏头像在修改后能即时更新。
     */
    fun refreshRoomInfo() {
        if (roomId.isBlank()) return
        viewModelScope.launch {
            try {
                val roomList = roomCardService.getRoomInfo(roomId, null, null)
                if (roomList.isNotEmpty()) {
                    val room = roomList.first()
                    _roomName.value = room["roomName"] as? String ?: _roomName.value
                    _roomAvatar.value = ImagePathResolver.resolve(getApplication(),room["roomHeadImg"] as? String)

                    // 兜底：scene 的 tag_list 为空时从 room 获取（兼容旧场景）
                    if (_sceneTags.value.isNullOrBlank()) {
                        _sceneTags.value = room["tagList"] as? String
                    }
                }
            } catch (_: Exception) {}
        }
    }

    // ── 背包查询 ──

    /** 背包按钮可见性判断：tag_list 包含指定标签之一时显示 */
    companion object {
        /** 需要显示背包按钮的场景标签 */
        val ADVENTURE_TAGS = setOf("异能", "科幻", "奇幻", "玄幻", "仙侠", "末世", "游戏")

        /** 用户单条消息字符长度上限 */
        const val MAX_USER_MESSAGE_LENGTH = 1000

        /**
         * 在消息列表中定位 targetMessageId 之前最近的一条用户消息（不含 target 自身）。
         * 「重回」触发消息的 UI 兜底定位用；返回 null 表示列表中无前置用户消息
         * （如点名触发场景，触发消息不进 UI 列表），由调用方走 DB 查询/触发路径。
         */
        fun findNearestUserMessageBefore(
            messages: List<RoomMessage>,
            targetMessageId: String
        ): RoomMessage? {
            val idx = messages.indexOfFirst { it.id == targetMessageId }
            if (idx <= 0) return null
            return messages.subList(0, idx).lastOrNull { it.type == MessageType.USER }
        }
    }

    /**
     * 查询当前用户在当前场景下的背包资产，并作为暂态 SYSTEM 消息追加到消息列表。
     * 不存储到 room_dialogue_history，不发送给大模型。
     */
    fun queryBackpack() {
        if (sceneId.isBlank() || userId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.roomvm_backpack_scene_missing)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 优先从最新对话记录的 playerSnapshot 读取（撤回即回滚）
                val latestSnapshot = roomDialogueHistoryRepo.getDialoguesByRoomAndUser(
                    roomId = roomId, userId = userId,
                    orderByAsc = false, onlySuccess = true,
                    sceneId = sceneId, limit = 1
                ).firstOrNull()?.playerSnapshot

                val content = if (!latestSnapshot.isNullOrBlank()) {
                    AppLocale.string(R.string.roomvm_backpack_header, latestSnapshot)
                } else {
                    AppLocale.string(R.string.roomvm_backpack_empty)
                }
                val sysMsg = RoomMessage(
                    id = snowflakeIdGenerator.nextIdString(),
                    content = content,
                    type = MessageType.SYSTEM,
                    roleId = "system_backpack",
                    roleName = AppLocale.string(R.string.roomvm_backpack_role_name),
                    timestamp = formatCurrentTime()
                )
                _messages.update { it + sysMsg }
            } catch (e: Exception) {
                Log.e("AIRoomVM", "Backpack query failed", e)
                _toastMessage.value = AppLocale.string(R.string.roomvm_backpack_query_failed_detail, e.message ?: "")
            }
        }
    }

    // ── 剧情任务查询 ──

    // ── 冒险事件日志查询 ──

    /**
     * 查询当前场景下的冒险事件日志（task_type="事件日志"），
     * 按时间倒序展示关键事件/约定。不存储到 room_dialogue_history。
     */
    fun queryEventLogs() {
        if (sceneId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.roomvm_eventlog_scene_missing)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val allTasks = roomRoleTaskRepo.getByRoomAndScene(roomId, sceneId)
                val eventLogs = allTasks.filter { it.taskType == "事件日志" }
                    .sortedByDescending { it.createdAt }
                val content = if (eventLogs.isEmpty()) {
                    AppLocale.string(R.string.roomvm_eventlog_empty)
                } else {
                    buildString {
                        append(AppLocale.string(R.string.roomvm_eventlog_header))
                        append("━━━━━━━━━━━━━━\n")
                        eventLogs.forEachIndexed { index, log ->
                            append("${index + 1}. ")
                            log.taskName?.let {
                                val label = when (it) {
                                    "npc_interaction" -> AppLocale.string(R.string.roomvm_task_label_npc_interaction)
                                    "event" -> AppLocale.string(R.string.roomvm_task_label_event)
                                    "location_change" -> AppLocale.string(R.string.roomvm_task_label_location_change)
                                    "item_change" -> AppLocale.string(R.string.roomvm_task_label_item_change)
                                    "revelation" -> AppLocale.string(R.string.roomvm_task_label_revelation)
                                    else -> it
                                }
                                append("[$label] ")
                            }
                            append(log.taskDesc ?: "")
                            log.publisherNpc?.takeIf { it.isNotBlank() }?.let { append("  ——$it") }
                            if (index < eventLogs.lastIndex) append("\n\n")
                        }
                    }
                }
                val sysMsg = RoomMessage(
                    id = snowflakeIdGenerator.nextIdString(),
                    content = content,
                    type = MessageType.SYSTEM,
                    roleId = "system_event_log",
                    roleName = AppLocale.string(R.string.roomvm_eventlog_role_name),
                    timestamp = formatCurrentTime()
                )
                _messages.update { it + sysMsg }
            } catch (e: Exception) {
                Log.e("AIRoomVM", "Event log query failed", e)
                _toastMessage.value = AppLocale.string(R.string.roomvm_eventlog_query_failed_detail, e.message ?: "")
            }
        }
    }

    // ── 角色信息查询 ──

    /**
     * 查询当前场景下所有 AI 配角的详细信息（等级/能力/道具）。
     * 不存储到 room_dialogue_history，不发送给大模型。
     */
    fun queryCharacterInfo() {
        if (sceneId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.roomvm_character_scene_missing)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val content = formatCharacterInfoDisplay()
                val sysMsg = RoomMessage(
                    id = snowflakeIdGenerator.nextIdString(),
                    content = content,
                    type = MessageType.SYSTEM,
                    roleId = "system_character",
                    roleName = AppLocale.string(R.string.roomvm_character_role_name),
                    timestamp = formatCurrentTime()
                )
                _messages.update { it + sysMsg }
            } catch (e: Exception) {
                Log.e("AIRoomVM", "Character info query failed", e)
                _toastMessage.value = AppLocale.string(R.string.roomvm_character_query_failed_detail, e.message ?: "")
            }
        }
    }

    /**
     * 格式化角色信息展示：全部字段从 RoomMapRoleInfoEntity 读取（按 role_id 查询），
     * 仅货币从 playerSnapshot 提取（撤回即回滚）。
     */
    private suspend fun formatCharacterInfoDisplay(): String {
        // 先取房间成员 role_id 集合，只展示当前房间内的 NPC
        val memberRoleIds = try {
            roomMemberRepo.getMembersByRoom(roomId)
                .map { it.roleId }
                .toSet()
        } catch (_: Exception) { emptySet() }

        if (memberRoleIds.isEmpty()) {
            return AppLocale.string(R.string.roomvm_character_no_members)
        }

        val roleInfoList = try {
            roomMapRoleInfoRepo.getByRoomAndScene(roomId, sceneId)
                .filter { it.roleId in memberRoleIds }
        } catch (_: Exception) { emptyList() }

        if (roleInfoList.isEmpty()) {
            return AppLocale.string(R.string.roomvm_character_no_info)
        }

        // 从最新对话记录的 playerSnapshot 提取货币（撤回即回滚）
        val snapshotCurrency = try {
            val snapshot = roomDialogueHistoryRepo.getDialoguesByRoomAndUser(
                roomId = roomId, userId = userId,
                orderByAsc = false, onlySuccess = true,
                sceneId = sceneId, limit = 1
            ).firstOrNull()?.playerSnapshot
            snapshot?.let { parseSnapshotField(it, "财富描述") ?: parseSnapshotField(it, "货币") }
        } catch (_: Exception) { null }

        val sb = StringBuilder()
        sb.appendLine(AppLocale.string(R.string.roomvm_character_header))

        for (roleInfo in roleInfoList) {
            val displayName = roleInfo.roleName.ifBlank { roleInfo.roleId }
            sb.appendLine("━━━━━━━━━━━━━━")
            sb.appendLine("🎭 ${displayName}")

            // 称号
            if (!roleInfo.codeName.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_code_name, roleInfo.codeName))
            }

            // 身份
            if (!roleInfo.identity.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_identity, roleInfo.identity))
            }

            // 生命状态
            val health = roleInfo.roleStatus
            if (!health.isNullOrBlank()) {
                val icon = when {
                    health.contains("死亡") -> "💀"
                    health.contains("重伤") || health.contains("濒死") -> "🩸"
                    health.contains("轻伤") -> "🤕"
                    else -> "❤️"
                }
                sb.appendLine("$icon " + AppLocale.string(R.string.roomvm_character_title_health, health))
            }

            // 实力描述
            roleInfo.powerDesc?.let { desc ->
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_power, desc))
            }

            // 功法
            roleInfo.martialArt?.let { ma ->
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_martial_art, ma))
            }

            // 所在地图
            if (!roleInfo.homeMapName.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_map, roleInfo.homeMapName))
            }

            // 关系描述
            if (!roleInfo.relationDesc.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_relation, roleInfo.relationDesc))
            }

            // 用户印象
            if (!roleInfo.impression.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_impression, roleInfo.impression))
            }

            // 记忆
            if (!roleInfo.relationMemory.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_memory, roleInfo.relationMemory))
            }

            // 角色标签
            if (!roleInfo.roleTags.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_tags, roleInfo.roleTags))
            }

            // 性情
            if (!roleInfo.roleDisposition.isNullOrBlank()) {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_disposition, roleInfo.roleDisposition))
            }

            // 货币（仍从 playerSnapshot 提取）
            if (!snapshotCurrency.isNullOrBlank() && snapshotCurrency != "0") {
                sb.appendLine(AppLocale.string(R.string.roomvm_character_title_currency, snapshotCurrency))
            }
        }

        return sb.toString().trimEnd()
    }

    /**
     * 从 playerSnapshot 文本中提取指定字段的值。
     * 搜索所有行，匹配 "key: value" 格式的行首前缀。
     */
    private fun parseSnapshotField(snapshot: String, fieldKey: String): String? {
        for (line in snapshot.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("$fieldKey:")) {
                return trimmed.removePrefix("$fieldKey:").trim().takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    // ── 建议 ──
    fun toggleSuggestions() {
        _showSuggestions.value = !_showSuggestions.value
        if (_showSuggestions.value && _suggestions.value.isEmpty()) {
            loadSuggestions()
        }
    }

    fun hideSuggestions() { _showSuggestions.value = false }

    fun loadSuggestions() {
        viewModelScope.launch {
            _isLoadingSuggestions.value = true
            try {
                Log.d("AIRoomVM", "loadSuggestions: start, userId=$userId, roomId=$roomId, sceneId=$sceneId")
                val result = roomPossibleDialogueService.getPossibleDialogues(
                    userId, roomId, sceneId.takeIf { it.isNotBlank() }
                )
                if (result.isSuccess) {
                    val list = result.getOrDefault(emptyList())
                    Log.d("AIRoomVM", "loadSuggestions: success, count=${list.size}")
                    _suggestions.value = list
                } else {
                    val errMsg = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.roomvm_unknown_error)
                    Log.e("AIRoomVM", "loadSuggestions: failed, error=$errMsg")
                    _toastMessage.value = AppLocale.string(R.string.roomvm_suggestions_failed_detail, errMsg)
                }
            } catch (e: Exception) {
                Log.e("AIRoomVM", "loadSuggestions: exception", e)
                _toastMessage.value = AppLocale.string(R.string.roomvm_suggestions_error_detail, e.message ?: "")
            } finally {
                _isLoadingSuggestions.value = false
            }
        }
    }

    fun refreshSuggestions() {
        viewModelScope.launch {
            _isLoadingSuggestions.value = true
            try {
                Log.d("AIRoomVM", "refreshSuggestions: start, userId=$userId, roomId=$roomId, sceneId=$sceneId")
                val result = roomPossibleDialogueService.refreshPossibleDialogues(
                    userId, roomId, sceneId.takeIf { it.isNotBlank() }
                )
                if (result.isSuccess) {
                    val list = result.getOrDefault(emptyList())
                    Log.d("AIRoomVM", "refreshSuggestions: success, count=${list.size}")
                    _suggestions.value = list
                } else {
                    val errMsg = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.roomvm_unknown_error)
                    Log.e("AIRoomVM", "refreshSuggestions: failed, error=$errMsg")
                    _toastMessage.value = AppLocale.string(R.string.roomvm_suggestions_refresh_failed_detail, errMsg)
                }
            } catch (e: Exception) {
                Log.e("AIRoomVM", "refreshSuggestions: exception", e)
                _toastMessage.value = AppLocale.string(R.string.roomvm_suggestions_refresh_error_detail, e.message ?: "")
            } finally {
                _isLoadingSuggestions.value = false
            }
        }
    }

    /**
     * 从 UI 移除 SYSTEM 消息（不删除实际数据）。
     * 适用于背包/角色/事件等暂态信息卡片的 dismiss。
     */
    fun dismissSystemMessage(messageId: String) {
        _messages.update { list -> list.filter { it.id != messageId } }
    }

    fun clearToastMessage() {
        _toastMessage.value = null
    }

    // ==================== 场景马甲编辑 ====================

    /** 打开场景马甲编辑面板，从 RoomCardSceneEntity 加载当前 roleDesc */
    fun openRoleDescEditor() {
        viewModelScope.launch {
            try {
                val scene = roomCardSceneRepo.getByUserAndRoom(userId, roomId)
                _roleDescEditText.value = scene?.roleDesc ?: ""
                _showRoleDescEditor.value = true
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.roomvm_roledesc_load_failed_detail, e.message ?: "")
            }
        }
    }

    fun closeRoleDescEditor() {
        _showRoleDescEditor.value = false
    }

    fun updateRoleDescEditText(text: String) {
        _roleDescEditText.value = text
    }

    /** 保存场景马甲到 RoomCardSceneEntity */
    fun saveRoleDesc() {
        viewModelScope.launch {
            _isSavingRoleDesc.value = true
            try {
                val success = roomCardSceneRepo.saveScene(
                    sceneId = sceneId,
                    userId = userId,
                    roomId = roomId,
                    roleDesc = _roleDescEditText.value
                )
                if (success) {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_roledesc_saved)
                    _showRoleDescEditor.value = false
                } else {
                    _toastMessage.value = AppLocale.string(R.string.roomvm_roledesc_save_no_scene)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_save_failed_detail, e.message ?: "")
            } finally {
                _isSavingRoleDesc.value = false
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        // 冒险模式不能直接 cancel 流式协程：取消会在恢复点抛 JobCancellationException，
        // 触发 ART "No pending exception expected" native abort（try/catch 无法捕获，
        // 见 resetRoom/stopReceiving 注释）。改为协作式停止：requestStop + cancelActiveCall
        // 立即解除阻塞式 readUtf8Line，流式循环检测标志后优雅退出。
        // viewModelScope 即将随销毁取消，无法 launch 等待，故用 runBlocking 限时等待
        //（cancelActiveCall 解除阻塞后通常毫秒级返回；5s 为极端兜底上界）。
        // 残余风险：若 join 超时放行，viewModelScope 取消仍会在流的下一个挂起点抛
        // JobCancellationException（即本注释试图规避的 ART 路径）——VM 已销毁无更优解，
        // 仅在挂起点落在非流式段的极端情况下触发；requestStop 已使 Phase 6 不落库。
        val inFlightStream = streamJob
        if (inFlightStream?.isActive == true) {
            if (isAdventureRoom) {
                adventureAgentService.requestStop()
                roomAdventureCallService.cancelActiveCall()
                kotlinx.coroutines.runBlocking {
                    withTimeoutOrNull(5_000) { inFlightStream.join() }
                }
            } else {
                inFlightStream.cancel()
            }
        }
        // 释放 AdventureAgentService 的 serviceScope 与锁表：该实例为 ViewModel 私有（非单例），
        // 不 close 会导致 Phase 6.5 后台叙事提取任务在 VM 销毁后仍写库、scope 永不释放。
        // close 会取消 serviceScope（含在途后台任务），随本 VM 一起废弃。
        adventureAgentService.close()
    }
}