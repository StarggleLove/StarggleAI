package com.ai.stargglechat.ui.chat

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import android.app.Application
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.model.ChatMessage
import com.ai.stargglechat.data.model.MessageType
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.service.*
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.data.util.MessageVariants
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.CallModelStreamService
import com.ai.stargglechat.network.service.DeepSeekService
import com.ai.stargglechat.services.CharacterHistoryService
import com.ai.stargglechat.services.RoleBackgroundImgService
import com.ai.stargglechat.services.RoleContentSummaryService
import com.ai.stargglechat.services.UserDialogueHistoryService
import com.ai.stargglechat.services.UserPossibleDialogueService
import com.ai.stargglechat.ui.util.ImagePathResolver
import com.ai.stargglechat.embedding.EmbeddingService
import com.ai.stargglechat.services.tts.TTSManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.*

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private companion object {
        /** 用户手动停止生成时落库的占位文本，重进会话后仍可见 */
        const val STOPPED_TEXT = "（已停止生成）"
    }

    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    // ── 数据库 ──
    private val db: AppDatabase = StarggleChatApp.getDatabase()

    // ── Repository 层 ──
    private val userInfoRepo = UserInfoRepository(db.userInfoDao())
    private val roleCardRepo = RoleCardRepository(db.roleCardDao())
    private val roleCardSceneRepo = RoleCardSceneRepository(db.roleCardSceneDao())
    private val userDialogueHistoryRepo = UserDialogueHistoryRepository(db.userDialogueHistoryDao())
    private val userDialogueHistorySummaryRepo = UserDialogueHistorySummaryRepository(db.userDialogueHistorySummaryDao())
    private val userDialogueEventRepo = UserDialogueEventRepository(db.userDialogueEventDao())
    private val memoryChangeLogRepo = com.ai.stargglechat.data.repository.MemoryChangeLogRepository(db.memoryChangeLogDao())
    private val roleLiveStateRepo = com.ai.stargglechat.data.repository.RoleLiveStateRepository(db.roleLiveStateDao())
    private val chatSummaryInfoRepo = ChatSummaryInfoRepository(db.chatSummaryInfoDao())
    private val userPossibleDialogueRepo = UserPossibleDialogueRepository(db.userPossibleDialogueDao())
    private val roomCardRepo = RoomCardRepository(db.roomCardDao())
    private val roomMemberRepo = RoomMemberRepository(db.roomMemberDao())
    private val roomDialogueHistoryRepo = RoomDialogueHistoryRepository(db.roomDialogueHistoryDao())
    private val roleTTSVoiceRepo = RoleTTSVoiceRepository(db.roleTTSVoiceDao())
    private val ttsTaskRepo = TTSTaskRepository(db.ttsTaskDao())
    private val aiModelRepo = com.ai.stargglechat.data.repository.AiModelInfoRepository(db.aiModelInfoDao())
    private val companyRepo = com.ai.stargglechat.data.repository.CompanyInfoRepository(db.companyInfoDao())

    // ── 网络 / AI 核心服务 ──
    private val llmConfigResolver = LlmConfigResolver(db)
    private val lorebookRepo = com.ai.stargglechat.data.repository.LorebookRepository(db.lorebookDao())
    private val lorebookEntryRepo = com.ai.stargglechat.data.repository.LorebookEntryRepository(db.lorebookEntryDao())
    private val lorebookService = com.ai.stargglechat.data.service.LorebookService(lorebookRepo, lorebookEntryRepo)
    private val deepSeekService = DeepSeekService()
    private val callModelStreamService = CallModelStreamService()
    private val roleContentSummaryService = RoleContentSummaryService(
        chatSummaryInfoRepo, userDialogueHistoryRepo,
        roleCardRepo,
        deepSeekService, roleCardSceneRepo, llmConfigResolver,
        userDialogueEventRepo,
        memoryChangeLogRepo,
        db
    )
    private val roleStateUpdateService = com.ai.stargglechat.data.service.RoleStateUpdateService(
        roleLiveStateRepo, roleCardRepo, userDialogueHistoryRepo,
        memoryChangeLogRepo, deepSeekService, llmConfigResolver, db
    )

    // ── 业务 Service 层 ──
    private val userInfoService = UserInfoService(userInfoRepo)
    private val roleCardService = RoleCardService(
        roleCardRepo, userInfoRepo, roleCardSceneRepo,
        userDialogueHistoryRepo, userDialogueHistorySummaryRepo,
        chatSummaryInfoRepo, roomCardRepo, roomMemberRepo,
        userDialogueEventRepo,
        roleLiveStateRepo
    )
    private val chatDealService = ChatDealService(
        userDialogueHistoryRepo, roleCardRepo, roleCardSceneRepo,
        userInfoRepo, chatSummaryInfoRepo, userDialogueHistorySummaryRepo,
        memoryChangeLogRepository = memoryChangeLogRepo,
        roleLiveStateRepository = roleLiveStateRepo,
        userDialogueEventRepository = userDialogueEventRepo,
        db = db
    )
    // 进程级单例；引擎未就绪时 embed 抛 EmbeddingUnavailableException，
    // ChatStreamService 两处调用已有 try/catch 回退（embedding 留空 / 召回返回 null），天然降级
    private val embeddingService by lazy { EmbeddingService.getInstance(getApplication()) }
    private val chatStreamService = ChatStreamService(viewModelScope,
        userInfoRepo, roleCardRepo, userDialogueHistoryRepo,
        chatSummaryInfoRepo,
        deepSeekService, callModelStreamService, llmConfigResolver, roleContentSummaryService,
        roleCardSceneRepo, embeddingService, lorebookService,
        roleLiveStateRepo, roleStateUpdateService,
        userDialogueEventRepository = userDialogueEventRepo
    )
    private val characterCardService = CharacterCardService(getApplication(), roleCardRepo,
        roleCardSceneRepo, lorebookService)
    private val avatarService by lazy {
        AvatarService(
            getApplication(),
            userInfoRepo,
            roleCardRepo,
            roomCardRepo,
            roomDialogueHistoryRepo,
            roomMemberRepo
        )
    }
    private val characterHistoryService = CharacterHistoryService(roleCardRepo, userDialogueHistoryRepo)
    private val backgroundService by lazy {
        RoleBackgroundImgService(
            roleCardRepo,
            File(getApplication<Application>().filesDir, "avatars/backgroundimg")
        )
    }
    private val possibleDialogueService = UserPossibleDialogueService(
        userPossibleDialogueRepo, userDialogueHistoryRepo,
        roleCardRepo, userInfoRepo, deepSeekService, llmConfigResolver
    )

    private val userDialogueHistoryService = UserDialogueHistoryService(
        userDialogueHistoryRepo,
        roleCardRepo,
        userInfoRepo
    )

    private val ttsManager by lazy {
        TTSManager(
            ttsTaskRepo, roleTTSVoiceRepo,
            aiModelRepo, companyRepo,
            userInfoRepo, roleCardRepo
        )
    }
    private val chatTTSService = ChatTTSService(ttsManager)

    // ── 本地持久化 ──
    private val prefs = getApplication<Application>().getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    // ── UI 状态 ──
    private val _roleName = MutableStateFlow("")
    val roleName: StateFlow<String> = _roleName

    private val _userAvatar = MutableStateFlow("")
    val userAvatar: StateFlow<String> = _userAvatar

    private val _aiAvatar = MutableStateFlow("")
    val aiAvatar: StateFlow<String> = _aiAvatar

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming

    private var hasMoreHistory = true
    private var oldestHistoryId: String? = null

    private var streamJob: Job? = null
    private var streamingMessageId: String? = null
    /** 当前在途消息对应的历史记录 ID，用于停止/失败时落库 */
    private var activeHistoryId: String? = null
    /** 当前在途操作是否为「重新生成」 */
    private var activeIsRegenerate: Boolean = false

    var userId: String = ""
    var roleId: String = ""

    private val _sceneId = MutableStateFlow<String?>(null)
    val sceneId: StateFlow<String?> = _sceneId

    // 编辑菜单
    private val _selectedMessageId = MutableStateFlow<String?>(null)
    val selectedMessageId: StateFlow<String?> = _selectedMessageId
    private val _isMenuExpanded = MutableStateFlow(false)
    val isMenuExpanded: StateFlow<Boolean> = _isMenuExpanded
    private val _editingMessageId = MutableStateFlow<String?>(null)
    val editingMessageId: StateFlow<String?> = _editingMessageId

    // 建议
    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions
    private val _showSuggestions = MutableStateFlow(false)
    val showSuggestions: StateFlow<Boolean> = _showSuggestions
    private val _isLoadingSuggestions = MutableStateFlow(false)
    val isLoadingSuggestions: StateFlow<Boolean> = _isLoadingSuggestions

    // 用户名字
    private val _userName = MutableStateFlow("")
    val userName: StateFlow<String> = _userName

    // Toast
    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage

    // 背景图
    private val _backgroundImageUrl = MutableStateFlow<String?>(null)
    val backgroundImageUrl: StateFlow<String?> = _backgroundImageUrl

    // 单人聊天固定走非流式整包解析（见 ChatStreamService.ChatModel=1），不再暴露无效的流式开关
    private val _isThinkEnabled = MutableStateFlow(true)   // 默认开启思考
    val isThinkEnabled: StateFlow<Boolean> = _isThinkEnabled

    // 角色回复长度建议
    private val _roleReplyLength = MutableStateFlow(200)
    val roleReplyLength: StateFlow<Int> = _roleReplyLength

    // isThink 从 user_info 获取（云服务端接管模型管理后）
    private suspend fun loadThinkPreference() {
        try {
            val user = userInfoRepo.getByUserId(userId)
            _isThinkEnabled.value = (user?.isThink ?: 0) != 0
        } catch (_: Exception) { }
    }

    // 角色编辑校验
    private val _isCurrentUserRoleOwner = MutableStateFlow(false)
    val isCurrentUserRoleOwner: StateFlow<Boolean> = _isCurrentUserRoleOwner

    // 文件操作回调
    var fileCallback: FileOperationCallback? = null
    interface FileOperationCallback {
        fun onExportCharacterCard()
        fun onExportHistory()
        fun onImportHistory()
        fun onSelectBackgroundImage()
    }

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized

    fun initialize(userId: String, roleId: String, serverIp: String, sceneId: String? = null, newChat: Boolean = false) {
        // 切换角色/场景时先停掉上一条在途回复，避免旧流写进新会话
        streamJob?.cancel()
        streamJob = null
        streamingMessageId = null
        activeHistoryId = null
        activeIsRegenerate = false
        _isStreaming.value = false
        _messages.value = emptyList()
        oldestHistoryId = null
        hasMoreHistory = true

        this.userId = userId
        this.roleId = roleId
        _isInitialized.value = true
        if (newChat && sceneId.isNullOrBlank()) {
            _sceneId.value = null
        } else {
            _sceneId.value = sceneId
        }
        _showSuggestions.value = false
        _suggestions.value = emptyList()
        _isLoadingSuggestions.value = false
        _backgroundImageUrl.value = null
        loadRoleBackground()
        viewModelScope.launch {
            try {
                loadThinkPreference()
                // 加载用户信息
                val userMap = userInfoService.getUserInfo(userId)
                val avatarPath = userMap["userHeadImg"] as? String
                _userAvatar.value = ImagePathResolver.resolve(getApplication(),avatarPath)
                _userName.value = userMap["userName"] as? String ?: userId

                // 加载角色信息
                val roleMap = roleCardService.getRoleCard(userId, roleId)
                _roleName.value = roleMap["roleName"] as? String ?: ""
                _aiAvatar.value = ImagePathResolver.resolve(getApplication(),roleMap["roleHeadImg"] as? String)

                // 新增：判断角色所有权
                val roleOwnerUserId = roleMap["userId"] as? String ?: ""
                _isCurrentUserRoleOwner.value = roleOwnerUserId == userId
            } catch (e: Exception) {
                Log.e("ChatVM", "Failed to load user/role info", e)
            } finally {
                loadChatHistory()
            }
        }
    }

    // isThink 从 user_info 切换
    fun toggleThinkMode() {
        viewModelScope.launch {
            try {
                val newValue = if (_isThinkEnabled.value) 0 else 1
                userInfoRepo.updateUser(userId, isThink = newValue)
                _isThinkEnabled.value = newValue == 1
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.chat_think_mode_switch_failed)
            }
        }
    }

    private fun loadChatHistory() {
        viewModelScope.launch {
            try {
                val currentSceneId = _sceneId.value ?: ""
                val (newSceneId, dialogueList) = roleCardService.initSceneInfo(userId, roleId, currentSceneId)
                _sceneId.value = newSceneId

                // 加载角色回复长度建议
                roleCardSceneRepo.getSceneById(newSceneId)?.let { scene ->
                    _roleReplyLength.value = scene.roleReplyLength
                }

                val msgs = mutableListOf<ChatMessage>()
                dialogueList.forEach { record ->
                    record["userDialogue"]?.takeIf { (it as? String)?.isNotBlank() == true }?.let {
                        msgs.add(ChatMessage(
                            id = snowflakeIdGenerator.nextIdString(),
                            content = it as String,
                            type = MessageType.USER,
                            historyId = record["historyId"] as? String,
                            avatarUrl = _userAvatar.value,
                            timestamp = record["dialogueTime"] as? String ?: ""
                        ))
                    }
                    record["systemDialogue"]?.takeIf { (it as? String)?.isNotBlank() == true }?.let {
                        val cleaned = cleanStreamContent(it as String)
                        val variantList = MessageVariants.decodeJson(record["systemDialogueVariants"] as? String)
                        msgs.add(ChatMessage(
                            id = snowflakeIdGenerator.nextIdString(),
                            content = cleaned,
                            type = MessageType.AI,
                            historyId = record["historyId"] as? String,
                            avatarUrl = _aiAvatar.value,
                            timestamp = record["dialogueTime"] as? String ?: "",
                            variantCount = variantList.size,
                            variantIndex = MessageVariants.normalizeIndex(
                                record["systemDialogueVariantIndex"] as? Int, variantList.size
                            )
                        ))
                    }
                }
                _messages.value = msgs
                // 无条件重置分页锚点，避免切换会话后继续沿用上一个会话的 oldestId
                oldestHistoryId = dialogueList.firstOrNull()?.get("historyId") as? String
                hasMoreHistory = dialogueList.size >= 10
            } catch (e: Exception) {
                Log.e("ChatVM", "Failed to load chat history", e)
            }
        }
    }

    fun loadMoreHistory() {
        Log.d("ChatVM", "loadMoreHistory called: hasMore=$hasMoreHistory, loading=${_isLoading.value}, oldestId=$oldestHistoryId")
        if (!hasMoreHistory || _isLoading.value || oldestHistoryId == null) return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val records = userDialogueHistoryService.getHistoryByPage(
                    roleId = roleId,
                    userId = userId,
                    sceneId = _sceneId.value ?: "",
                    limit = 10,
                    beforeId = oldestHistoryId
                )
                if (records.isFailure) {
                    _toastMessage.value = AppLocale.string(R.string.chat_load_more_failed)
                    return@launch
                }
                val list = records.getOrDefault(emptyList())
                val newMsgs = mutableListOf<ChatMessage>()
                list.forEach { record ->
                    record["userDialogue"]?.takeIf { (it as? String)?.isNotBlank() == true }?.let {
                        newMsgs.add(ChatMessage(
                            id = snowflakeIdGenerator.nextIdString(),
                            content = it as String,
                            type = MessageType.USER,
                            historyId = record["historyId"] as? String,
                            avatarUrl = _userAvatar.value,
                            timestamp = record["dialogueTime"] as? String ?: ""
                        ))
                    }
                    record["systemDialogue"]?.takeIf { (it as? String)?.isNotBlank() == true }?.let {
                        val cleaned = cleanStreamContent(it as String)
                        val variantList = MessageVariants.decodeJson(record["systemDialogueVariants"] as? String)
                        newMsgs.add(ChatMessage(
                            id = snowflakeIdGenerator.nextIdString(),
                            content = cleaned,
                            type = MessageType.AI,
                            historyId = record["historyId"] as? String,
                            avatarUrl = _aiAvatar.value,
                            timestamp = record["dialogueTime"] as? String ?: "",
                            variantCount = variantList.size,
                            variantIndex = MessageVariants.normalizeIndex(
                                record["systemDialogueVariantIndex"] as? Int, variantList.size
                            )
                        ))
                    }
                }
                if (newMsgs.isNotEmpty()) {
                    _messages.update { current -> newMsgs + current }
                    oldestHistoryId = list.firstOrNull()?.get("historyId") as? String
                    hasMoreHistory = list.size >= 10
                } else {
                    hasMoreHistory = false
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.chat_load_more_failed)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun sendMessage(content: String) {
        if (content.isBlank()) return
        _isStreaming.value = true

        val userMsgId = snowflakeIdGenerator.nextIdString()
        val userMessage = ChatMessage(
            id = userMsgId,
            content = content,
            type = MessageType.USER,
            avatarUrl = _userAvatar.value,
            timestamp = formatCurrentTime()
        )
        _messages.update { it + userMessage }

        val streamingId = snowflakeIdGenerator.nextIdString()
        streamingMessageId = streamingId
        activeIsRegenerate = false
        val streamingMessage = ChatMessage(
            id = streamingId,
            content = "",
            type = MessageType.AI,
            avatarUrl = _aiAvatar.value,
            isStreaming = true
        )
        _messages.update { it + streamingMessage }

        streamJob = viewModelScope.launch {
            var failed = false
            var preparedHistoryId: String? = null
            try {
                // 预处理
                val historyId = chatStreamService.prepareMessage(userId, roleId, _sceneId.value ?: "", content)
                preparedHistoryId = historyId
                activeHistoryId = historyId
                // 更新用户消息的 historyId
                _messages.update { list -> list.map { if (it.id == userMsgId) it.copy(historyId = historyId) else it } }

                val fullContent = StringBuilder()
                chatStreamService.sendMessageStream(
                    userMessage = content,
                    historyId = historyId,
                    userId = userId,
                    roleId = roleId,
                    sceneId = _sceneId.value ?: ""
                ).catch { e ->
                    failed = true
                    _isStreaming.value = false
                    val msg = e.message?.takeIf { it.isNotBlank() } ?: "发送失败"
                    _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = AppLocale.string(R.string.chat_error_bubble, msg), isStreaming = false) else it } }
                    ChatStreamService.markDialogueAsFailed(historyId, msg, userDialogueHistoryRepo)
                }.collect { chunk ->
                    if (chunk.startsWith("error: ")) {
                        failed = true
                        _isStreaming.value = false
                        val msg = chunk.removePrefix("error: ")
                        _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = msg, isStreaming = false) else it } }
                        ChatStreamService.markDialogueAsFailed(historyId, msg, userDialogueHistoryRepo)
                        return@collect
                    }
                    fullContent.append(chunk)
                    val cleaned = cleanStreamContent(fullContent.toString())
                    _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = cleaned) else it } }
                }
                // 只有成功才做「流完成」覆盖，失败时保留 catch 里写入的错误文本
                if (!failed) {
                    _isStreaming.value = false
                    val finalContent = cleanStreamContent(fullContent.toString())
                    _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = finalContent, isStreaming = false, historyId = historyId) else it } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _isStreaming.value = false
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "发送失败"
                _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = AppLocale.string(R.string.chat_error_bubble, msg), isStreaming = false) else it } }
                _toastMessage.value = AppLocale.string(R.string.chat_send_failed_detail, msg)
                preparedHistoryId?.let {
                    ChatStreamService.markDialogueAsFailed(it, msg, userDialogueHistoryRepo)
                }
            } finally {
                if (streamingMessageId == streamingId) streamingMessageId = null
                if (activeHistoryId == preparedHistoryId) activeHistoryId = null
            }
        }
    }

    fun stopReceiving() {
        val historyId = activeHistoryId
        val wasRegenerate = activeIsRegenerate
        val bubbleId = streamingMessageId
        streamJob?.cancel()
        streamJob = null
        _isStreaming.value = false
        streamingMessageId = null
        activeHistoryId = null
        activeIsRegenerate = false

        if (wasRegenerate) {
            // 重回被停止：还原原回复，不能让旧回复凭空消失
            bubbleId?.let { id -> _messages.update { list -> list.filterNot { it.id == id } } }
            if (historyId != null) {
                viewModelScope.launch {
                    chatStreamService.restoreRegenerate(historyId)
                    loadChatHistory()
                }
            }
        } else {
            // 普通发送被停止：气泡与数据库都落一条「已停止生成」
            bubbleId?.let { id ->
                _messages.update { list -> list.map { if (it.id == id) it.copy(content = STOPPED_TEXT, isStreaming = false) else it } }
            }
            if (historyId != null) {
                viewModelScope.launch {
                    ChatStreamService.markDialogueAsFailed(historyId, STOPPED_TEXT, userDialogueHistoryRepo)
                }
            }
        }
    }

    // ── 编辑 / 撤回 / 重回 ──
    fun editMessage(messageId: String, newContent: String, historyId: String?, type: String) {
        viewModelScope.launch {
            try {
                val result = chatDealService.updateMessage(
                    userId = userId,
                    roleId = roleId,
                    sceneId = _sceneId.value ?: "",
                    newContent = newContent,
                    historyId = historyId,
                    type = type
                )
                if (result.isSuccess) {
                    _messages.update { list -> list.map { if (it.id == messageId) it.copy(content = newContent) else it } }
                    exitEditMode()
                    _toastMessage.value = AppLocale.string(R.string.chat_edit_success)
                } else {
                    _toastMessage.value = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.chat_edit_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.chat_edit_failed_detail, e.message)
            }
        }
    }

    fun recallMessage(messageId: String, historyId: String?, type: String) {
        viewModelScope.launch {
            try {
                val result = chatDealService.recallMessage(
                    userId = userId,
                    roleId = roleId,
                    sceneId = _sceneId.value ?: "",
                    historyId = historyId ?: "",
                    recallType = type
                )
                if (result.isSuccess) {
                    val action = result.getOrNull()?.get("action") as? String
                    when (action) {
                        "partial" -> _messages.update { it.filter { msg -> msg.id != messageId } }
                        "delete" -> _messages.update { it.filter { msg -> msg.historyId != historyId } }
                    }
                } else {
                    _toastMessage.value = AppLocale.string(R.string.chat_recall_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.chat_recall_failed_detail, e.message)
            }
        }
    }

    fun regenerateMessage(oldHistoryId: String) {
        if (oldHistoryId.isBlank()) return
        if (_isStreaming.value) return // 生成中禁止再次重回
        _isStreaming.value = true

        // **新增：移除旧的 AI 消息（避免重复显示）**
        _messages.update { messages ->
            messages.filterNot { it.historyId == oldHistoryId && it.type == MessageType.AI }
        }

        val streamingId = snowflakeIdGenerator.nextIdString()
        streamingMessageId = streamingId
        activeIsRegenerate = true
        activeHistoryId = oldHistoryId
        val streamingMessage = ChatMessage(
            id = streamingId,
            content = "",
            type = MessageType.AI,
            avatarUrl = _aiAvatar.value,
            isStreaming = true
        )
        // 这里已经是去掉了旧消息的列表，直接追加即可
        _messages.update { it + streamingMessage }

        streamJob = viewModelScope.launch {
            var failed = false
            var failureMessage = ""
            try {
                // 重新生成预处理（服务内会备份原回复，失败时还原）
                chatStreamService.regeneratePre(oldHistoryId, userId, roleId)

                val fullContent = StringBuilder()
                chatStreamService.regenerateStream(
                    historyId = oldHistoryId,
                    userId = userId,
                    roleId = roleId,
                    sceneId = _sceneId.value ?: ""
                ).catch { e ->
                    failed = true
                    failureMessage = e.message?.takeIf { it.isNotBlank() } ?: AppLocale.string(R.string.chat_rewind_failed)
                    _isStreaming.value = false
                    _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = AppLocale.string(R.string.chat_error_bubble, failureMessage), isStreaming = false) else it } }
                }.collect { chunk ->
                    if (chunk.startsWith("error: ")) {
                        failed = true
                        failureMessage = chunk.removePrefix("error: ")
                        _isStreaming.value = false
                        _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = failureMessage, isStreaming = false) else it } }
                        return@collect
                    }
                    fullContent.append(chunk)
                    val cleaned = cleanStreamContent(fullContent.toString())
                    _messages.update { list -> list.map { if (it.id == streamingId) it.copy(content = cleaned) else it } }
                }
                if (!failed) {
                    _isStreaming.value = false
                    val finalContent = cleanStreamContent(fullContent.toString())
                    // 回查 DB 取变体信息（handleReply 已把新回复追加为候选）
                    val latest = chatStreamService.getLatestDialogue(oldHistoryId)
                    val variantCount = latest?.let { MessageVariants.decode(it).size } ?: 0
                    val variantIndex = latest?.systemDialogueVariantIndex ?: 0
                    _messages.update { list -> list.map {
                        if (it.id == streamingId) it.copy(
                            content = finalContent, isStreaming = false, historyId = oldHistoryId,
                            variantCount = variantCount, variantIndex = variantIndex
                        ) else it
                    } }
                    chatStreamService.clearRegenerateBackup()
                } else {
                    restoreAfterRegenerateFailure(oldHistoryId, failureMessage)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _isStreaming.value = false
                restoreAfterRegenerateFailure(oldHistoryId, e.message ?: AppLocale.string(R.string.chat_rewind_failed))
            } finally {
                if (streamingMessageId == streamingId) streamingMessageId = null
                if (activeHistoryId == oldHistoryId) activeHistoryId = null
                if (activeIsRegenerate) activeIsRegenerate = false
            }
        }
    }

    /** 重回失败/停止时还原原回复并刷新列表，避免「旧回复已删、新回复没来」。 */
    private suspend fun restoreAfterRegenerateFailure(historyId: String, message: String) {
        _isStreaming.value = false
        chatStreamService.restoreRegenerate(historyId)
        _toastMessage.value = AppLocale.string(R.string.chat_rewind_failed_detail, message)
        loadChatHistory()
    }

    /**
     * 切换 AI 回复候选变体（左右滑/箭头）。
     * UI 先按 DB 最新内容原地切换，落库失败仅 toast——下次加载自愈。
     */
    fun switchVariant(message: ChatMessage, newIndex: Int) {
        if (_isStreaming.value) return
        val historyId = message.historyId ?: return
        if (newIndex !in 0 until message.variantCount) return
        viewModelScope.launch {
            try {
                val latest = chatStreamService.getLatestDialogue(historyId) ?: return@launch
                val switched = MessageVariants.switchedTo(latest, newIndex) ?: return@launch
                stopTTS()
                val newContent = cleanStreamContent(switched.systemDialogue ?: "")
                _messages.update { list -> list.map {
                    if (it.id == message.id) it.copy(content = newContent, variantIndex = newIndex) else it
                } }
                val result = chatDealService.switchVariant(userId, roleId, historyId, newIndex)
                if (result.isFailure) {
                    _toastMessage.value = AppLocale.string(
                        R.string.chat_variant_switch_failed,
                        result.exceptionOrNull()?.message ?: ""
                    )
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.chat_variant_switch_failed, e.message ?: "")
            }
        }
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
                val lastHistoryId = _messages.value.findLast { it.type == MessageType.AI }?.historyId ?: ""
                Log.d("ChatVM", "loadSuggestions: start fetching suggestions, userId=$userId, roleId=$roleId, lastHistoryId=$lastHistoryId")
                val result = possibleDialogueService.getPossibleDialogues(userId, roleId, lastHistoryId)
                if (result.isSuccess) {
                    val list = result.getOrDefault(emptyList())
                    Log.d("ChatVM", "loadSuggestions: success, count=${list.size}, content=$list")
                    _suggestions.value = list
                } else {
                    val errMsg = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.chat_unknown_error)
                    Log.e("ChatVM", "loadSuggestions: failed, error=$errMsg")
                    _toastMessage.value = AppLocale.string(R.string.chat_suggestions_load_failed_detail, errMsg)
                }
            } catch (e: Exception) {
                Log.e("ChatVM", "loadSuggestions: exception", e)
                _toastMessage.value = AppLocale.string(R.string.chat_suggestions_load_error_detail, e.message)
            } finally {
                _isLoadingSuggestions.value = false
            }
        }
    }

    fun refreshSuggestions() {
        viewModelScope.launch {
            _isLoadingSuggestions.value = true
            try {
                val lastHistoryId = _messages.value.findLast { it.type == MessageType.AI }?.historyId ?: ""
                Log.d("ChatVM", "refreshSuggestions: start refreshing suggestions, userId=$userId, roleId=$roleId, lastHistoryId=$lastHistoryId")
                val result = possibleDialogueService.refreshPossibleDialogues(userId, roleId, lastHistoryId)
                if (result.isSuccess) {
                    val list = result.getOrDefault(emptyList())
                    Log.d("ChatVM", "refreshSuggestions: success, count=${list.size}, content=$list")
                    _suggestions.value = list
                } else {
                    val errMsg = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.chat_unknown_error)
                    Log.e("ChatVM", "refreshSuggestions: failed, error=$errMsg")
                    _toastMessage.value = AppLocale.string(R.string.chat_suggestions_refresh_failed_detail, errMsg)
                }
            } catch (e: Exception) {
                Log.e("ChatVM", "refreshSuggestions: exception", e)
                _toastMessage.value = AppLocale.string(R.string.chat_suggestions_refresh_error_detail, e.message)
            } finally {
                _isLoadingSuggestions.value = false
            }
        }
    }

    // ── 文件操作 ──
    fun exportCharacterCard() { fileCallback?.onExportCharacterCard() }
    fun exportHistory() { fileCallback?.onExportHistory() }
    fun importHistory() { fileCallback?.onImportHistory() }
    fun selectBackgroundImage() { fileCallback?.onSelectBackgroundImage() }

    fun performImportHistory(fileUri: Uri, context: Context) {
        viewModelScope.launch {
            var file: File? = null
            try {
                file = contentResolverToFile(fileUri, context)
                val result = characterHistoryService.importDialogueHistoryFromStream(
                    roleId, userId, _sceneId.value ?: "", file.inputStream()
                )
                if (result.isSuccess) {
                    _toastMessage.value = AppLocale.string(R.string.chat_import_success)
                    loadChatHistory()
                } else {
                    _toastMessage.value = AppLocale.string(R.string.common_import_failed_detail, result.exceptionOrNull()?.message)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_import_failed_detail, e.message)
            } finally {
                file?.delete()  // 清理临时文件
            }
        }
    }

    fun performUploadBackground(fileUri: Uri, context: Context) {
        viewModelScope.launch {
            try {
                val bytes = readBytesFromUri(fileUri, context)
                val fileName = fileUri.lastPathSegment ?: "bg.jpg"
                val ext = File(fileName).extension.ifEmpty { "jpg" }
                val result = backgroundService.uploadBackground(userId, roleId, bytes, ext)
                if (result.isSuccess) {
                    _toastMessage.value = AppLocale.string(R.string.chat_background_upload_success)
                    loadRoleBackground()
                } else {
                    _toastMessage.value = AppLocale.string(R.string.chat_upload_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.user_upload_failed_detail, e.message)
            }
        }
    }

    suspend fun performExportCharacterCard(context: Context): Boolean {
        return try {
            val currentSceneId = _sceneId.value ?: return false
            val pngBytes = characterCardService.generatePng(roleId, userId,currentSceneId).getOrThrow()
            val file = File(context.getExternalFilesDir(null), "${_roleName.value}_card.png")
            file.writeBytes(pngBytes)
            MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/png"), null)
            true
        } catch (e: Exception) {
            false
        }
    }

    suspend fun performExportHistory(context: Context): Boolean {
        return try {
            val result = characterHistoryService.exportDialogueHistory(roleId, userId, _sceneId.value ?: "")
            if (result.isSuccess) {
                val json = result.getOrThrow()
                val file = File(context.getExternalFilesDir(null), "${_roleName.value}_history_${System.currentTimeMillis()}.json")
                file.writeText(json)
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("application/json"), null)
                true
            } else false
        } catch (e: Exception) { false }
    }

    private suspend fun contentResolverToFile(uri: Uri, context: Context): File {
        return withContext(Dispatchers.IO) {
            val file = File(context.cacheDir, "import_${System.currentTimeMillis()}")
            context.contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            file
        }
    }

    private suspend fun readBytesFromUri(uri: Uri, context: Context): ByteArray =
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        }

    // ── 背景图 ──
    fun loadRoleBackground() {
        if (roleId.isBlank() || userId.isBlank()) return
        viewModelScope.launch {
            try {
                val result = backgroundService.getBackground(roleId)
                if (result.isSuccess) {
                    _backgroundImageUrl.value = result.getOrNull()
                }
            } catch (_: Exception) {}
        }
    }

    fun refreshBackgroundAfterUpload() { loadRoleBackground() }

    // ── 清空记忆 ──
    fun clearMemory() {
        viewModelScope.launch {
            try {
                roleCardService.resetRoleMemory(userId, roleId, _sceneId.value ?: "")
                _messages.value = emptyList()
                loadChatHistory()
                _toastMessage.value = AppLocale.string(R.string.chat_reset_success)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.chat_reset_failed)
            }
        }
    }

    // ── TTS ──
    fun synthesizeAndPlay(context: Context, messageId: String, text: String) {
        viewModelScope.launch {
            // 未启用语音模型时直接提示，避免回落到免费 Edge 接口后报一堆网络错误码
            if (aiModelRepo.getActiveTtsModel(userId) == null) {
                TTSPlayer.setErrorState(messageId)
                _toastMessage.value = AppLocale.string(R.string.chat_tts_no_model)
                return@launch
            }
            TTSPlayer.setLoadingState(messageId)
            try {
                val (data, _, error) = chatTTSService.synthesize(
                    text = text,
                    userIdEnc = userId,
                    roleId = roleId,
                    messageId = messageId
                )
                if (data != null && error.isEmpty()) {
                    TTSPlayer.play(context, messageId, data)
                } else {
                    TTSPlayer.setErrorState(messageId)
                    _toastMessage.value = AppLocale.string(R.string.chat_tts_failed_detail, error)
                }
            } catch (e: Exception) {
                TTSPlayer.setErrorState(messageId)
                _toastMessage.value = AppLocale.string(R.string.chat_tts_failed_detail, e.message)
            }
        }
    }

    fun stopTTS() { TTSPlayer.stop() }

    // ── 角色信息刷新 ──
    fun refreshRoleInfo() {
        if (roleId.isBlank() || userId.isBlank()) return
        viewModelScope.launch {
            try {
                val map = roleCardService.getRoleCard(userId, roleId)
                _roleName.value = map["roleName"] as? String ?: ""
                _aiAvatar.value = ImagePathResolver.resolve(getApplication(),map["roleHeadImg"] as? String)
            } catch (e: Exception) { Log.e("ChatVM", "refreshRoleInfo failed", e) }
        }
    }

    fun updateRoleReplyLength(value: Int) {
        _roleReplyLength.value = value
        val sid = _sceneId.value ?: return
        viewModelScope.launch {
            try {
                roleCardSceneRepo.updateRoleReplyLength(sid, value)
            } catch (e: Exception) {
                Log.e("ChatVM", "Failed to update reply length", e)
            }
        }
    }

    suspend fun initNewScene(userId: String, roleId: String): String? {
        return try {
            val (newSceneId, _) = roleCardService.initSceneInfo(userId, roleId, "")
            newSceneId
        } catch (e: Exception) {
            _toastMessage.value = AppLocale.string(R.string.chat_clone_scene_failed_detail, e.message)
            null
        }
    }

    // ── 菜单控制 ──
    fun showMessageMenu(messageId: String) { _selectedMessageId.value = messageId; _isMenuExpanded.value = true }
    fun hideMessageMenu() { _isMenuExpanded.value = false; _selectedMessageId.value = null }
    fun enterEditMode(messageId: String) { _editingMessageId.value = messageId }
    fun exitEditMode() { _editingMessageId.value = null }
    fun showToast(message: String) {
        _toastMessage.value = message
    }
    fun clearToastMessage() { _toastMessage.value = null }

    // ── 工具方法 ──
    private fun formatCurrentTime(): String {
        val cal = Calendar.getInstance()
        return "${cal.get(Calendar.YEAR)}-${pad(cal.get(Calendar.MONTH) + 1)}-${pad(cal.get(Calendar.DAY_OF_MONTH))} " +
                "${pad(cal.get(Calendar.HOUR_OF_DAY))}:${pad(cal.get(Calendar.MINUTE))}"
    }
    private fun pad(num: Int) = num.toString().padStart(2, '0')

    private fun cleanStreamContent(raw: String): String {
        var cleaned = raw
        // 先剥思考标签再替换尖括号，否则标签会被替换成中文括号而漏删
        cleaned = cleaned.replace(Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL), "")
        cleaned = cleaned.replace("<", "（");
        cleaned = cleaned.replace(">", "）");
        // 只压空格/制表符，保留换行（多段回复折成一行）
        cleaned = cleaned.replace(Regex("[^\\S\\n]+"), " ")
        cleaned = cleaned.replace("\"", "")
        cleaned = cleaned.replace("我：", "").replace("我:", "")
        cleaned = cleaned.replace("“", "").replace("”", "")
        val role = _roleName.value
        if (role.isNotBlank()) {
            cleaned = cleaned.replace("$role：", "").replace("$role:", "")
        }
        cleaned = cleaned.replace(") (", "，").replace("） （", "，").replace(") （", "，").replace("） (", "，")
        cleaned = cleaned.replace(Regex("(\\d+)\\)"), "$1，").replace(Regex("(\\d+)）"), "$1，")
        return cleaned.trim()
    }

    override fun onCleared() {
        super.onCleared()
        streamJob?.cancel()
        stopTTS()
    }
}