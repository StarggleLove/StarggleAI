package com.ai.stargglechat.ui.airoom

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.R
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.repository.adventure.RoomRoleTaskRepository
import com.ai.stargglechat.data.service.AvatarService
import com.ai.stargglechat.data.service.RoomCardSceneService
import com.ai.stargglechat.data.service.RoomCardService
import com.ai.stargglechat.network.service.CallModelStreamService
import com.ai.stargglechat.network.service.RoomAIService
import com.ai.stargglechat.ui.util.ImagePathResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AIRoomItemViewModel(application: Application) : AndroidViewModel(application) {

    private val db: AppDatabase = StarggleChatApp.getDatabase()

    private val userInfoRepo = UserInfoRepository(db.userInfoDao())
    private val roomCardRepo = RoomCardRepository(db.roomCardDao())
    private val roomCardSceneRepo = RoomCardSceneRepository(db.roomCardSceneDao())
    private val roomMemberRepo = RoomMemberRepository(db.roomMemberDao())
    private val roleCardRepo = RoleCardRepository(db.roleCardDao())
    private val roomDialogueHistoryRepo = RoomDialogueHistoryRepository(db.roomDialogueHistoryDao())
    private val roomDialogueHistorySummaryRepo = RoomDialogueHistorySummaryRepository(db.roomDialogueHistorySummaryDao())
    private val roomDialogueEventRepo = RoomDialogueEventRepository(db.roomDialogueEventDao())

    private val roomRoleTaskRepo = RoomRoleTaskRepository(db.roomRoleTaskDao())
    private val roomAIService = RoomAIService(
        CallModelStreamService(), userInfoRepo,
        roleCardRepo, roomCardRepo, roomMemberRepo,
        roomDialogueHistoryRepo, roomDialogueHistorySummaryRepo,
        roomDialogueEventRepo,
        roomCardSceneRepo,
        roomRoleTaskRepo,
        com.ai.stargglechat.network.llm.LlmConfigResolver(db),
        lorebookService = com.ai.stargglechat.data.service.LorebookService(
            com.ai.stargglechat.data.repository.LorebookRepository(db.lorebookDao()),
            com.ai.stargglechat.data.repository.LorebookEntryRepository(db.lorebookEntryDao())
        )
    )

    private val roomCardService = RoomCardService(
        roomCardRepo, roomMemberRepo, roomDialogueHistoryRepo,
        roomDialogueHistorySummaryRepo, roomDialogueEventRepo,
        userInfoRepo, roleCardRepo,
        roomAIService
    )

    private val roomCardSceneService = RoomCardSceneService(
        roomCardSceneRepo, roomCardRepo, roomDialogueHistoryRepo,
        roomDialogueHistorySummaryRepo, roomDialogueEventRepo,
        userInfoRepo
    )

    private val avatarService by lazy {
        AvatarService(
            getApplication(),
            userInfoRepo, roleCardRepo, roomCardRepo,
            roomDialogueHistoryRepo, roomMemberRepo
        )
    }

    // ===== UI 状态 =====
    private val _roomName = MutableStateFlow("")
    val roomName: StateFlow<String> = _roomName

    private val _roomHeadImg = MutableStateFlow("")
    val roomHeadImg: StateFlow<String> = _roomHeadImg

    private val _sceneType = MutableStateFlow("private")
    val sceneType: StateFlow<String> = _sceneType

    private val _roomContent = MutableStateFlow("")
    val roomContent: StateFlow<String> = _roomContent

    private val _roomOpeningLine = MutableStateFlow("")
    val roomOpeningLine: StateFlow<String> = _roomOpeningLine

    private val _specialContentSupplement = MutableStateFlow("")
    val specialContentSupplement: StateFlow<String> = _specialContentSupplement

    private val _userMainSettings = MutableStateFlow("")
    val userMainSettings: StateFlow<String> = _userMainSettings

    private val _tagList = MutableStateFlow("")
    val tagList: StateFlow<String> = _tagList

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _isOwner = MutableStateFlow(true)
    val isOwner: StateFlow<Boolean> = _isOwner

    private val _members = MutableStateFlow<List<RoomMemberEntity>>(emptyList())
    val members: StateFlow<List<RoomMemberEntity>> = _members

    private val _isSceneEdit = MutableStateFlow(false)
    val isSceneEdit: StateFlow<Boolean> = _isSceneEdit

    private val _currentRoomId = MutableStateFlow("")
    val currentRoomId: StateFlow<String> = _currentRoomId

    var userId: String = ""
    var roomId: String = ""
    var sceneId: String = ""

    /** 串行化保存：字段自动保存与「开始对话」保存并发时，避免空 roomId 下重复建房间 */
    private val saveMutex = Mutex()

    fun clearToast() {
        _toastMessage.value = null
    }

    fun loadRoomData(roomId: String, userId: String) {
        this.roomId = roomId
        this.userId = userId
        this.sceneId = ""
        _currentRoomId.value = roomId
        _isSceneEdit.value = false
        // 新建（roomId 为空）时默认是本人可编辑；已有房间会在加载后被真实归属覆盖
        _isOwner.value = true
        _members.value = emptyList()  // 防止 ViewModel 复用时残留上一个场景的成员数据
        _roomName.value = ""
        _roomHeadImg.value = ""
        _sceneType.value = "private"
        _roomContent.value = ""
        _roomOpeningLine.value = ""
        _specialContentSupplement.value = ""
        _userMainSettings.value = ""
        _tagList.value = ""

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val roomInfo = roomCardService.getRoomInfo(roomId, userId, null)
                if (roomInfo.isNotEmpty()) {
                    val room = roomInfo[0]
                    _roomName.value = room["roomName"] as? String ?: ""
                    _roomHeadImg.value = ImagePathResolver.resolve(getApplication(),room["roomHeadImg"] as? String)
                    _sceneType.value = room["sceneType"] as? String ?: "private"
                    _roomContent.value = room["roomContent"] as? String ?: ""
                    _roomOpeningLine.value = room["roomOpeningLine"] as? String ?: ""
                    _specialContentSupplement.value = room["specialContentSupplement"] as? String ?: ""
                    _userMainSettings.value = room["userMainSettings"] as? String ?: ""
                    _tagList.value = room["tagList"] as? String ?: ""

                    val ownerId = room["userId"] as? String ?: ""
                    _isOwner.value = ownerId == userId
                }

                val members = roomMemberRepo.getMembersByRoom(roomId)
                _members.value = members.map { it.copy(roleHeadImg = ImagePathResolver.resolve(getApplication(),it.roleHeadImg)) }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.room_load_room_info_failed_detail, e.message)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun loadSceneData(sceneId: String, userId: String, roomId: String) {
        this.sceneId = sceneId
        this.userId = userId
        this.roomId = roomId
        _currentRoomId.value = roomId
        _isSceneEdit.value = true
        _isOwner.value = true

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = roomCardSceneService.getScene(sceneId, userId, roomId)
                result.onSuccess { sceneData ->
                    _roomHeadImg.value = ImagePathResolver.resolve(getApplication(),sceneData.roomHeadImg)
                    _roomName.value = sceneData.roomName
                    _roomContent.value = sceneData.dialogueScene
                    _roomOpeningLine.value = sceneData.openingLine
                    _specialContentSupplement.value = sceneData.specialContent
                    _userMainSettings.value = sceneData.userMainSettings
                    _tagList.value = sceneData.tagList
                }.onFailure { e ->
                    _toastMessage.value = AppLocale.string(R.string.room_load_scene_info_failed_detail, e.message)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.room_load_scene_info_failed_detail, e.message)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun saveRoomData(
        roomName: String,
        roomContent: String,
        roomOpeningLine: String,
        specialContentSupplement: String,
        tagList: String = _tagList.value,
        userMainSettings: String? = null,
        onSaved: ((String) -> Unit)? = null
    ) {
        // 静默校验必填项：房间名、故事基础设定、初始场景
        if (roomName.isBlank() || roomContent.isBlank() || roomOpeningLine.isBlank()) {
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            try {
                saveMutex.withLock {
                    val result = roomCardService.saveRoomData(
                        userId = userId,
                        roomId = roomId,
                        roomName = roomName,
                        sceneType = "private",
                        roleContent = null,
                        roomContent = roomContent,
                        roomOpeningLine = roomOpeningLine,
                        sceneSummary = null,
                        specialContentSupplement = specialContentSupplement,
                        tagList = tagList,
                        members = null,
                        userMainSettings = userMainSettings
                    )
                    val newRoomId = result["roomId"] as? String
                    if (!newRoomId.isNullOrBlank()) {
                        this@AIRoomItemViewModel.roomId = newRoomId
                        _currentRoomId.value = newRoomId
                    }
                    _roomName.value = roomName
                    _sceneType.value = "private"
                    _roomContent.value = roomContent
                    _roomOpeningLine.value = roomOpeningLine
                    _specialContentSupplement.value = specialContentSupplement
                    if (userMainSettings != null) {
                        _userMainSettings.value = userMainSettings
                    }
                    _toastMessage.value = AppLocale.string(R.string.common_save_success)
                    val savedRoomId = newRoomId?.takeIf { it.isNotBlank() }
                        ?: roomId.takeIf { it.isNotBlank() }
                    if (savedRoomId != null) onSaved?.invoke(savedRoomId)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_save_failed_detail, e.message)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun saveSceneData(
        dialogueScene: String,
        openingLine: String,
        specialContent: String,
        userMainSettings: String? = null,
        onSaved: (() -> Unit)? = null
    ) {
        // 静默校验必填项：故事基础设定、初始场景
        if (dialogueScene.isBlank() || openingLine.isBlank()) {
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            try {
                saveMutex.withLock {
                    val result = roomCardSceneService.saveScene(
                        sceneId = sceneId,
                        userId = userId,
                        roomId = roomId,
                        dialogueScene = dialogueScene,
                        openingLine = openingLine,
                        specialContent = specialContent,
                        userMainSettings = userMainSettings
                    )
                    result.onSuccess {
                        if (userMainSettings != null) {
                            _userMainSettings.value = userMainSettings
                        }
                        _toastMessage.value = AppLocale.string(R.string.common_save_success)
                        onSaved?.invoke()
                    }.onFailure { e ->
                        _toastMessage.value = AppLocale.string(R.string.common_save_failed_detail, e.message)
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_save_failed_detail, e.message)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun saveTagList(tagList: String) {
        _tagList.value = tagList
        viewModelScope.launch {
            try {
                // 房间必填项未齐时不落库，等「开始对话」统一保存，避免建出空房间
                if (!isSceneEdit.value && (_roomName.value.isBlank() || _roomContent.value.isBlank() || _roomOpeningLine.value.isBlank())) {
                    return@launch
                }
                saveMutex.withLock {
                    if (isSceneEdit.value) {
                        roomCardSceneService.saveScene(
                            sceneId = sceneId,
                            userId = userId,
                            roomId = roomId,
                            dialogueScene = _roomContent.value,
                            openingLine = _roomOpeningLine.value,
                            specialContent = _specialContentSupplement.value,
                            tagList = tagList
                        )
                    } else {
                        val result = roomCardService.saveRoomData(
                            userId = userId,
                            roomId = roomId,
                            roomName = _roomName.value,
                            sceneType = _sceneType.value,
                            roleContent = null,
                            roomContent = _roomContent.value,
                            roomOpeningLine = _roomOpeningLine.value,
                            sceneSummary = null,
                            specialContentSupplement = _specialContentSupplement.value,
                            tagList = tagList,
                            members = null
                        )
                        // 标签保存可能先一步把新房间建出来，必须回写 roomId
                        val newRoomId = result["roomId"] as? String
                        if (!newRoomId.isNullOrBlank()) {
                            roomId = newRoomId
                            _currentRoomId.value = newRoomId
                        }
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.room_save_tags_failed_detail, e.message)
            }
        }
    }

    fun deleteRoom() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                roomCardService.deleteRoomCard(userId, roomId)
                _toastMessage.value = AppLocale.string(R.string.room_delete_success)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.room_delete_failed_detail, e.message)
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun uploadAvatar(uri: Uri) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = avatarService.uploadAvatar(
                    avatarUri = uri,
                    userId = userId,
                    roleId = null,
                    roomId = roomId
                )
                result.onSuccess { data ->
                    val url = data["url"] as? String
                    if (!url.isNullOrBlank()) {
                        _roomHeadImg.value = ImagePathResolver.resolve(getApplication(),url)
                        _toastMessage.value = AppLocale.string(R.string.room_avatar_update_success)
                    }
                }.onFailure { e ->
                    _toastMessage.value = AppLocale.string(R.string.user_avatar_upload_failed_detail, e.message)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.user_avatar_upload_failed_detail, e.message)
            } finally {
                _isLoading.value = false
            }
        }
    }
}
