package com.ai.stargglechat.ui.ailist

import android.app.Application
import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.dao.RoleTTSVoiceDao
import com.ai.stargglechat.data.local.dao.TTSTaskDao
import com.ai.stargglechat.data.model.ModelInfo
import com.ai.stargglechat.data.model.RoleCardData
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.service.*
import com.ai.stargglechat.services.RoleCardSceneService
import com.ai.stargglechat.services.tts.TTSManager
import com.ai.stargglechat.ui.util.ImagePathResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream

class AIListViewModel(application: Application) : AndroidViewModel(application) {

    // ========= 数据库 =========
    private val db: AppDatabase = StarggleChatApp.getDatabase()

    // ---------- Repository 层 ----------
    private val userInfoRepo = UserInfoRepository(db.userInfoDao())
    private val roleCardRepo = RoleCardRepository(db.roleCardDao())
    private val roleCardSceneRepo = RoleCardSceneRepository(db.roleCardSceneDao())
    private val roomCardRepo = RoomCardRepository(db.roomCardDao())
    private val roomMemberRepo = RoomMemberRepository(db.roomMemberDao())
    private val roomDialogueHistoryRepo = RoomDialogueHistoryRepository(db.roomDialogueHistoryDao())
    private val userDialogueHistoryRepo = UserDialogueHistoryRepository(db.userDialogueHistoryDao())
    private val userDialogueHistorySummaryRepo = UserDialogueHistorySummaryRepository(db.userDialogueHistorySummaryDao())
    private val userDialogueEventRepo = com.ai.stargglechat.data.repository.UserDialogueEventRepository(db.userDialogueEventDao())
    private val roleLiveStateRepo = com.ai.stargglechat.data.repository.RoleLiveStateRepository(db.roleLiveStateDao())
    private val chatSummaryInfoRepo = ChatSummaryInfoRepository(db.chatSummaryInfoDao())
    private val ttsTaskRepo = TTSTaskRepository(db.ttsTaskDao())
    private val roleTTSVoiceRepo = RoleTTSVoiceRepository(db.roleTTSVoiceDao())
    private val aiModelRepo = com.ai.stargglechat.data.repository.AiModelInfoRepository(db.aiModelInfoDao())
    private val companyRepo = com.ai.stargglechat.data.repository.CompanyInfoRepository(db.companyInfoDao())
    private val lorebookRepo = com.ai.stargglechat.data.repository.LorebookRepository(db.lorebookDao())
    private val lorebookEntryRepo = com.ai.stargglechat.data.repository.LorebookEntryRepository(db.lorebookEntryDao())
    private val lorebookService = com.ai.stargglechat.data.service.LorebookService(lorebookRepo, lorebookEntryRepo)

    // ---------- Service 层 ----------
    private val authService = AuthService(userInfoRepo)
    private val userInfoService = UserInfoService(userInfoRepo)
    private val roleCardService = RoleCardService(
        roleCardRepo, userInfoRepo, roleCardSceneRepo,
        userDialogueHistoryRepo, userDialogueHistorySummaryRepo,
        chatSummaryInfoRepo, roomCardRepo, roomMemberRepo,
        userDialogueEventRepo,
        roleLiveStateRepo
    )
    private val roleCardSceneService = RoleCardSceneService(
        roleCardSceneRepo, roleCardRepo, chatSummaryInfoRepo,
        userDialogueHistoryRepo, userDialogueHistorySummaryRepo,
        userDialogueEventRepo, roleLiveStateRepo
    )
    // 头像服务
    private val avatarService by lazy {
        AvatarService(
            getApplication(),
            userInfoRepo,
            roleCardRepo,
            roomCardRepo,
            RoomDialogueHistoryRepository(db.roomDialogueHistoryDao()),
            roomMemberRepo
        )
    }
    // 角色卡解析（设置页导入后回填表单，不落库）
    private val characterCardService by lazy {
        CharacterCardService(getApplication(), roleCardRepo, roleCardSceneRepo, lorebookService)
    }
    // TTS 服务（使用 TTSManager）
    private val ttsManager by lazy {
        TTSManager(
            taskRepo = ttsTaskRepo,
            voiceRepo = roleTTSVoiceRepo,
            aiModelRepo = aiModelRepo,
            companyRepo = companyRepo,
            userRepo = userInfoRepo,
            roleCardRepo = roleCardRepo
        )
    }
    private val chatTTSService by lazy { ChatTTSService(ttsManager) }

    // ========= 本地持久化 =========
    private val prefs = getApplication<Application>().getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    // ========= UI 状态 =========
    private val _roleInfo = MutableStateFlow<RoleCardData?>(null)
    val roleInfo: StateFlow<RoleCardData?> = _roleInfo.asStateFlow()

    /** 导入流暂存的世界书：角色落库（roleId 定型）后建书 */
    private val _pendingImportedLorebook =
        MutableStateFlow<com.ai.stargglechat.data.service.LorebookImportPayload?>(null)

    /** 世界书编辑器的条目列表（打开编辑器时加载） */
    private val _lorebookEntries = MutableStateFlow<List<com.ai.stargglechat.data.local.entity.LorebookEntryEntity>>(emptyList())
    val lorebookEntries: StateFlow<List<com.ai.stargglechat.data.local.entity.LorebookEntryEntity>> =
        _lorebookEntries.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _deleteSuccess = MutableStateFlow(false)
    val deleteSuccess: StateFlow<Boolean> = _deleteSuccess.asStateFlow()

    private val _isOwner = MutableStateFlow(true)      // 默认为 true
    val isOwner: StateFlow<Boolean> = _isOwner.asStateFlow()

    /** 设置页导入角色卡后的待回填数据（不落库，消费后清空） */
    private val _importedCard = MutableStateFlow<ImportedCharacterCard?>(null)
    val importedCard: StateFlow<ImportedCharacterCard?> = _importedCard.asStateFlow()

    /** 用户 ID */
    val userId: String get() = prefs.getString("userId", "") ?: ""

    private var currentRoleId: String? = null
    private var currentSceneId: String? = null

    // ========= 语音模型相关 =========
    private val _voiceModels = MutableStateFlow<List<ModelInfo>>(emptyList())
    val voiceModels: StateFlow<List<ModelInfo>> = _voiceModels.asStateFlow()

    val activeVoiceModels: List<ModelInfo>
        get() = _voiceModels.value.filter { it.isUsing == "1" }

    private val _previewPlaying = MutableStateFlow(false)
    val previewPlaying: StateFlow<Boolean> = _previewPlaying.asStateFlow()

    // 空串哨兵=初始 idle 态：构造期取串会跨 recreate（ViewModelStore 存活）过期，
    // idle 文案由 UI 组合期按当前 locale 渲染（见 AIListScreen ifEmpty 分支）
    private val _previewStatus = MutableStateFlow("")
    val previewStatus: StateFlow<String> = _previewStatus.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var previewAudioFile: File? = null

    init {
        loadVoiceModels()
    }

    // ========= 语音模型列表（来自本地「模型管理」，ai_model_type = "2"） =========
    private fun loadVoiceModels() {
        viewModelScope.launch {
            try {
                val models = aiModelRepo.getModelList(userId = userId, aiModelType = "2")
                _voiceModels.value = models.map {
                    ModelInfo(
                        aiModelId = it.aiModelId,
                        comId = it.comId,
                        comName = it.comName,
                        aiModelName = it.aiModelName,
                        aiModelType = it.aiModelType,
                        isUsing = it.isUsing,
                        extraConfig = it.extraConfig
                    )
                }
            } catch (e: Exception) {
                Log.e("AIListVM", "Failed to load voice models", e)
            }
        }
    }

    // ========= 语音试听（完全本地化） =========
    fun startPreview(model: ModelInfo) {
        stopPreview()
        viewModelScope.launch {
            _previewPlaying.value = true
            _previewStatus.value = AppLocale.string(R.string.list_preview_synthesizing)
            try {
                // 调用本地 ChatTTSService，返回 (ByteArray?, String, String)
                val (audioData, _, error) = chatTTSService.synthesize(
                    text = AppLocale.string(R.string.list_preview_sample_text),
                    userIdEnc = userId,
                    roleId = "",          // 试听无需角色
                    messageId = null,
                    voiceId = null,
                    provider = null,
                    speed = 1.0,
                    audioFormat = "mp3"
                )
                if (audioData == null || error.isNotEmpty()) {
                    _previewPlaying.value = false
                    _previewStatus.value = AppLocale.string(R.string.list_preview_synthesis_failed)
                    _toastMessage.value = AppLocale.string(R.string.list_tts_failed_detail, error)
                    return@launch
                }

                // 写入缓存文件以播放
                val file = File(
                    getApplication<Application>().cacheDir,
                    "preview_${System.currentTimeMillis()}.mp3"
                )
                withContext(Dispatchers.IO) {
                    file.writeBytes(audioData)
                }
                previewAudioFile = file

                // 播放
                withContext(Dispatchers.Main) {
                    mediaPlayer = MediaPlayer().apply {
                        setDataSource(getApplication(), Uri.fromFile(file))
                        setOnPreparedListener { mp ->
                            mp.start()
                            _previewStatus.value = AppLocale.string(R.string.list_preview_playing)
                        }
                        setOnCompletionListener {
                            _previewPlaying.value = false
                            _previewStatus.value = AppLocale.string(R.string.list_preview_finished)
                            release()
                            mediaPlayer = null
                        }
                        setOnErrorListener { _, _, _ ->
                            _previewPlaying.value = false
                            _previewStatus.value = AppLocale.string(R.string.list_preview_play_failed)
                            _toastMessage.value = AppLocale.string(R.string.list_audio_play_failed)
                            false
                        }
                        prepareAsync()
                    }
                }
            } catch (e: Exception) {
                _previewPlaying.value = false
                _previewStatus.value = AppLocale.string(R.string.list_preview_synthesis_failed)
                _toastMessage.value = AppLocale.string(R.string.list_tts_failed_detail, e.message ?: "")
                Log.e("AIListVM", "Voice preview failed", e)
            }
        }
    }

    fun stopPreview() {
        mediaPlayer?.apply {
            if (isPlaying) stop()
            release()
        }
        mediaPlayer = null
        previewAudioFile?.delete()
        previewAudioFile = null
        _previewPlaying.value = false
        _previewStatus.value = AppLocale.string(R.string.list_preview_tap_to_listen)
    }

    // ========= 角色数据加载 =========
    fun loadRoleData(roleId: String, userId: String) {
        currentRoleId = roleId
        currentSceneId = null
        _deleteSuccess.value = false
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val roleMap = roleCardService.getRoleCard(userId, roleId)
                _roleInfo.value = RoleCardData(
                    roleName = roleMap["roleName"] as? String,
                    roleHeadImg = ImagePathResolver.resolve(getApplication(),roleMap["roleHeadImg"] as? String),
                    roleSex = roleMap["roleSex"] as? String,
                    roleAge = roleMap["roleAge"] as? String,
                    sceneType = roleMap["sceneType"] as? String,
                    voiceType = roleMap["voiceType"] as? String,
                    customContent = roleMap["customContent"] as? String,
                    dialogueScene = roleMap["dialogueScene"] as? String,
                    openingLine = roleMap["openingLine"] as? String,
                    specialContentSupplement = roleMap["specialContentSupplement"] as? String,
                    userId = roleMap["userId"] as? String,
                    userPerception = roleMap["userPerception"] as? String,
                    sceneSummary = roleMap["sceneSummary"] as? String,
                    personality = roleMap["personality"] as? String,
                    mesExample = roleMap["mesExample"] as? String,
                    postHistoryInstructions = roleMap["postHistoryInstructions"] as? String,
                    lorebookEntryCount = loadLorebookEntryCount(roleId, userId)
                )
                _isOwner.value = (userId == roleMap["userId"] as? String)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.list_load_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun loadRoleWithScene(roleId: String, sceneId: String, userId: String) {
        currentRoleId = roleId
        currentSceneId = sceneId
        _deleteSuccess.value = false
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val roleMap = roleCardService.getRoleCard(userId, roleId)
                val baseRole = RoleCardData(
                    roleName = roleMap["roleName"] as? String,
                    roleHeadImg = ImagePathResolver.resolve(getApplication(),roleMap["roleHeadImg"] as? String),
                    roleSex = roleMap["roleSex"] as? String,
                    roleAge = roleMap["roleAge"] as? String,
                    sceneType = roleMap["sceneType"] as? String,
                    voiceType = roleMap["voiceType"] as? String,
                    customContent = roleMap["customContent"] as? String,
                    dialogueScene = roleMap["dialogueScene"] as? String,
                    openingLine = roleMap["openingLine"] as? String,
                    specialContentSupplement = roleMap["specialContentSupplement"] as? String,
                    userId = roleMap["userId"] as? String,
                    userPerception = roleMap["userPerception"] as? String,
                    sceneSummary = roleMap["sceneSummary"] as? String,
                    personality = roleMap["personality"] as? String,
                    mesExample = roleMap["mesExample"] as? String,
                    postHistoryInstructions = roleMap["postHistoryInstructions"] as? String,
                    lorebookEntryCount = loadLorebookEntryCount(roleId, userId)
                )
                _roleInfo.value = baseRole
                _isOwner.value = (userId == baseRole.userId)

                val sceneResult = roleCardSceneService.getScene(sceneId, userId, roleId)
                sceneResult.onSuccess { sceneData ->
                    _roleInfo.value = baseRole.copy(
                        dialogueScene = sceneData.dialogueScene,
                        openingLine = sceneData.openingLine,
                        specialContentSupplement = sceneData.specialContent
                    )
                }.onFailure { e ->
                    _toastMessage.value = AppLocale.string(R.string.list_load_scene_failed_detail, e.message ?: "")
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_network_error_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun resetForm() {
        currentRoleId = null
        currentSceneId = null
        _roleInfo.value = null
        _isOwner.value = true
        _deleteSuccess.value = false
        _importedCard.value = null
        _pendingImportedLorebook.value = null
    }

    // ========= 导入角色卡（只解析回填，不落库） =========
    fun importCharacterCard(uri: Uri, context: Context) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                }
                if (bytes == null) {
                    _toastMessage.value = AppLocale.string(R.string.list_file_read_failed)
                    return@launch
                }
                characterCardService.parseCharacterCard(bytes, uri.lastPathSegment)
                    .onSuccess { card ->
                        _importedCard.value = card
                        _pendingImportedLorebook.value = card.lorebook
                        _toastMessage.value = AppLocale.string(R.string.list_import_success_confirm)
                    }
                    .onFailure { e ->
                        _toastMessage.value = AppLocale.string(
                            R.string.common_import_failed_detail,
                            e.message ?: AppLocale.string(R.string.list_import_unsupported_format)
                        )
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_import_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun clearImportedCard() {
        _importedCard.value = null
    }

    // ========= 统一保存 =========
    private var isSaving = false
    // 在飞期间的最新编辑快照：保存完成后重放，避免第二次修改被静默丢弃
    private var pendingSave: (() -> Unit)? = null

    fun saveData(
        roleName: String,
        roleSex: String,
        roleAge: String,
        voiceType: String,
        customContent: String,
        dialogueScene: String,
        openingLine: String,
        specialContent: String,
        personality: String = "",
        mesExample: String = "",
        postHistoryInstructions: String = "",
        onSaved: ((String) -> Unit)? = null
    ) {
        // 静默校验必填项，不弹出错误提示
        if (roleName.isBlank() && currentSceneId == null) {
            return
        }
        // 在飞防重：autoSave 与手动保存并发时两次全量覆盖写会创建重复角色。
        // 不直接丢弃：记录最新一次编辑，当前保存完成后重放。
        if (isSaving) {
            pendingSave = {
                saveData(
                    roleName, roleSex, roleAge, voiceType,
                    customContent, dialogueScene, openingLine, specialContent,
                    personality, mesExample, postHistoryInstructions, onSaved
                )
            }
            return
        }
        isSaving = true
        viewModelScope.launch {
            _isLoading.value = true
            try {
                if (currentSceneId != null) {
                    // 场景编辑模式
                    val result = roleCardSceneService.saveScene(
                        sceneId = currentSceneId!!,
                        userId = userId,
                        roleId = currentRoleId ?: "",
                        dialogueScene = dialogueScene,
                        openingLine = openingLine,
                        specialContent = specialContent
                    )
                    if (result.isSuccess) {
                        _toastMessage.value = AppLocale.string(R.string.list_scene_save_success)
                        currentRoleId?.let { onSaved?.invoke(it) }
                    } else {
                        _toastMessage.value = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.common_save_failed)
                    }
                } else {
                    // 角色编辑模式。
                    // saveRoleData 为全量覆盖写：sceneType/userPerception/sceneSummary 三个字段
                    // 不在编辑表单内，必须回传加载时的原值，否则公开角色被改回 private、
                    // userPerception 被 specialContentSupplement 错位覆盖、sceneSummary 被清空。
                    // 新建角色（无原值）时按默认私密处理。
                    val existing = _roleInfo.value
                    val result = roleCardService.saveRoleData(
                        userId = userId,
                        roleId = currentRoleId,
                        roleName = roleName,
                        roleSex = roleSex,
                        roleAge = roleAge,
                        roleHeadImg = existing?.roleHeadImg ?: "",
                        sceneType = existing?.sceneType?.takeIf { it.isNotBlank() } ?: "private",
                        customContent = customContent,
                        dialogueScene = dialogueScene,
                        openingLine = openingLine,
                        userPerception = existing?.userPerception ?: "",
                        sceneSummary = existing?.sceneSummary ?: "",
                        specialContentSupplement = specialContent,
                        personality = personality,
                        mesExample = mesExample,
                        postHistoryInstructions = postHistoryInstructions,
                        voiceType = voiceType
                    )
                    val newId = result["roleId"] as? String
                    if (newId != null) {
                        currentRoleId = newId
                        // 导入流的世界书落库（解析后暂存，角色定型即建书）；失败不阻断保存
                        _pendingImportedLorebook.value?.let { payload ->
                            runCatching {
                                lorebookService.createBookForRole(userId, newId, payload.name, payload.entries)
                            }
                            _pendingImportedLorebook.value = null
                        }
                        _toastMessage.value = AppLocale.string(R.string.common_save_success)
                        onSaved?.invoke(newId)
                    } else {
                        _toastMessage.value = AppLocale.string(R.string.common_save_failed)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_network_error_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
                isSaving = false
                // 重放在飞期间记录的最新编辑（先清引用再执行，防递归死循环）
                val replay = pendingSave
                pendingSave = null
                replay?.invoke()
            }
        }
    }

    // ========= 世界书编辑 =========
    private suspend fun loadLorebookEntryCount(roleId: String, userId: String): Int {
        return try {
            val book = lorebookRepo.getByRole(roleId).firstOrNull { it.userId == userId } ?: return 0
            lorebookEntryRepo.countByLorebookId(book.lorebookId)
        } catch (e: Exception) {
            0
        }
    }

    /** 打开编辑器时加载角色世界书全部条目 */
    fun loadLorebookEntries() {
        val roleId = currentRoleId ?: return
        viewModelScope.launch {
            _lorebookEntries.value = try {
                val book = lorebookRepo.getByRole(roleId).firstOrNull { it.userId == userId }
                if (book != null) {
                    lorebookEntryRepo.getByLorebookIds(listOf(book.lorebookId))
                } else {
                    emptyList()
                }
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    /** 整书保存编辑结果（导入语义：整书替换条目） */
    fun saveLorebookEntries(entries: List<com.ai.stargglechat.data.local.entity.LorebookEntryEntity>) {
        val roleId = currentRoleId ?: return
        viewModelScope.launch {
            try {
                val bookId = lorebookService.createBookForRole(userId, roleId, null, entries)
                if (bookId != null) {
                    _toastMessage.value = AppLocale.string(R.string.common_save_success)
                    _roleInfo.value = _roleInfo.value?.copy(lorebookEntryCount = entries.size)
                    loadLorebookEntries()
                } else {
                    _toastMessage.value = AppLocale.string(R.string.common_save_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_save_failed)
            }
        }
    }

    fun deleteRole() {
        val roleId = currentRoleId ?: return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val success = roleCardService.deleteRoleCard(userId, roleId)
                if (success) {
                    _toastMessage.value = AppLocale.string(R.string.common_deleted)
                    _deleteSuccess.value = true
                } else {
                    _toastMessage.value = AppLocale.string(R.string.common_delete_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_network_error_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    // ========= 头像上传 =========
    fun uploadAvatar(uri: Uri, context: Context, onFinished: (() -> Unit)? = null) {
        val roleId = currentRoleId ?: run {
            _toastMessage.value = AppLocale.string(R.string.list_save_role_first)
            onFinished?.invoke()
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = avatarService.uploadAvatar(
                    avatarUri = uri,
                    userId = userId,
                    roleId = roleId,
                    roomId = null
                )
                if (result.isSuccess) {
                    val url = result.getOrNull()?.get("url") as? String ?: ""
                    val localPath = ImagePathResolver.resolve(getApplication(),url)
                    _roleInfo.value = _roleInfo.value?.copy(roleHeadImg = localPath)
                    _toastMessage.value = AppLocale.string(R.string.list_avatar_upload_success)
                } else {
                    _toastMessage.value = AppLocale.string(R.string.user_upload_failed_detail, result.exceptionOrNull()?.message ?: "")
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.user_upload_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
                onFinished?.invoke()
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    /** 重置删除成功标记，防止 ViewModel 复用时 LaunchedEffect 秒触发回调 */
    fun clearDeleteSuccess() {
        _deleteSuccess.value = false
    }

    private fun uriToFile(uri: Uri, context: Context): File {
        val inputStream = context.contentResolver.openInputStream(uri)
        val file = File(context.cacheDir, "role_avatar_${System.currentTimeMillis()}")
        inputStream?.use { input ->
            FileOutputStream(file).use { output ->
                input.copyTo(output)
            }
        }
        return file
    }

    override fun onCleared() {
        super.onCleared()
        stopPreview()
    }
}