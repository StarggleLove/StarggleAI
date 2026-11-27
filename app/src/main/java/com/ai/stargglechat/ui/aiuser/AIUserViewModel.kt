package com.ai.stargglechat.ui.user

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.identity.IdentityKind
import com.ai.stargglechat.data.model.UserInfoData
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.service.*
import com.ai.stargglechat.ui.util.ImagePathResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class AIUserViewModel(application: Application) : AndroidViewModel(application) {

    private val db: AppDatabase = StarggleChatApp.getDatabase()

    // Repositories
    private val userInfoRepo = UserInfoRepository(db.userInfoDao())
    private val roleCardRepo = RoleCardRepository(db.roleCardDao())
    private val roomCardRepo = RoomCardRepository(db.roomCardDao())
    private val roomMemberRepo = RoomMemberRepository(db.roomMemberDao())
    private val roomDialogueHistoryRepo = RoomDialogueHistoryRepository(db.roomDialogueHistoryDao())
    private val roleCardSceneRepo = RoleCardSceneRepository(db.roleCardSceneDao())
    private val userDialogueHistoryRepo = UserDialogueHistoryRepository(db.userDialogueHistoryDao())
    private val userDialogueHistorySummaryRepo = UserDialogueHistorySummaryRepository(db.userDialogueHistorySummaryDao())
    private val chatSummaryInfoRepo = ChatSummaryInfoRepository(db.chatSummaryInfoDao())
    private val lorebookRepo = LorebookRepository(db.lorebookDao())
    private val lorebookEntryRepo = LorebookEntryRepository(db.lorebookEntryDao())
    private val lorebookService = LorebookService(lorebookRepo, lorebookEntryRepo)

    // Services
    private val userInfoService = UserInfoService(userInfoRepo)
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
    private val characterCardService = CharacterCardService(getApplication(), roleCardRepo,
        roleCardSceneRepo, lorebookService)

    private val prefs = getApplication<Application>().getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    private val identityStore = StarggleChatApp.instance.identityStore
    private val guestIdentityService = GuestIdentityService(userInfoRepo)

    // ── UI 状态 ──
    private val _userInfo = MutableStateFlow<UserInfoData?>(null)
    val userInfo: StateFlow<UserInfoData?> = _userInfo.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _systemSettingsVisible = MutableStateFlow(false)
    val systemSettingsVisible: StateFlow<Boolean> = _systemSettingsVisible.asStateFlow()

    /** 当用户不存在时触发退出登录的信号 */
    private val _forceLogout = MutableStateFlow(false)
    val forceLogout: StateFlow<Boolean> = _forceLogout.asStateFlow()

    /** 当前本地身份 ID（访客或云端）。 */
    val userId: String get() = identityStore.ensureLocalIdentity().activeUserId

    fun loadUserInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                val identity = identityStore.ensureLocalIdentity()
                if (identity.kind == IdentityKind.GUEST) {
                    guestIdentityService.ensureGuestUser(identity.localUserId)
                }
                val map = userInfoService.getUserInfo(identity.activeUserId)
                _userInfo.value = UserInfoData(
                    userId = map["userId"] as? String ?: "",
                    userName = map["userName"] as? String,
                    userHeadImg = ImagePathResolver.resolve(getApplication(),map["userHeadImg"] as? String),
                    userBasicInfo = map["userBasicInfo"] as? String,
                    systemSettings = map["systemSettings"] as? String,
                    compulsorySettings = map["compulsorySettings"] as? String,
                    replyLengthEnd = map["replyLengthEnd"] as? String
                )
            } catch (e: Exception) {
                // 本地身份不再以"强制登出"处理：仅提示，用户可在个人中心重试
                Log.w("AIUserVM", "loadUserInfo failed", e)
                _toastMessage.value = AppLocale.string(R.string.user_load_info_failed)
            } finally {
                _isLoading.value = false
            }
        }
    }

    /** 重置强制退出信号 */
    fun resetForceLogout() {
        _forceLogout.value = false
    }

    fun updateProfile(
        userName: String,
        basicSetting: String,
        systemSettings: String,
        compulsorySettings: String,
        replyLengthEnd: String,
        onSuccess: () -> Unit
    ) {
        if (userName.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.user_name_required)
            return
        }
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val updated = userInfoService.updateUserInfo(
                    userId = userId,
                    userName = userName,
                    userHeadImg = null,
                    userBasicInfo = basicSetting,
                    systemSettings = systemSettings,
                    compulsorySettings = compulsorySettings,
                    replyLengthStart = null,
                    replyLengthEnd = replyLengthEnd
                )
                if (updated) {
                    _toastMessage.value = AppLocale.string(R.string.common_save_success)
                    _userInfo.value = _userInfo.value?.copy(
                        userName = userName,
                        userBasicInfo = basicSetting,
                        systemSettings = systemSettings,
                        compulsorySettings = compulsorySettings,
                        replyLengthEnd = replyLengthEnd
                    )
                    onSuccess()
                } else {
                    _toastMessage.value = AppLocale.string(R.string.common_save_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_save_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * 静默更新词元长度限制（不提示保存成功）
     */
    fun updateReplyLengthSilently(replyLengthEnd: String) {
        if (userId.isBlank()) return
        viewModelScope.launch {
            try {
                val updated = userInfoService.updateUserInfo(
                    userId = userId,
                    userName = null,
                    userHeadImg = null,
                    userBasicInfo = null,
                    systemSettings = null,
                    compulsorySettings = null,
                    replyLengthStart = null,
                    replyLengthEnd = replyLengthEnd
                )
                if (updated) {
                    _userInfo.value = _userInfo.value?.copy(replyLengthEnd = replyLengthEnd)
                    // 不设置 toastMessage，实现静默保存
                }
            } catch (e: Exception) {
                Log.w("AIUserVM", "silent update reply length failed", e)
            }
        }
    }

    fun uploadAvatar(uri: Uri, context: Context) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = avatarService.uploadAvatar(
                    avatarUri = uri,
                    userId = userId,
                    roleId = null,
                    roomId = null
                )
                if (result.isSuccess) {
                    val url = result.getOrNull()?.get("url") as? String ?: ""
                    val localPath = ImagePathResolver.resolve(getApplication(),url)
                    _userInfo.value = _userInfo.value?.copy(userHeadImg = localPath)
                    _toastMessage.value = AppLocale.string(R.string.user_avatar_updated)
                } else {
                    _toastMessage.value = AppLocale.string(R.string.user_avatar_upload_failed_detail, result.exceptionOrNull()?.message ?: "")
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.user_upload_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun importCharacterCard(uri: Uri, context: Context, onSuccess: (String, String) -> Unit = { _, _ -> }) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val file = uriToFile(uri, context)
                val extension = file.extension.lowercase()
                val result: Result<Map<String, Any?>> = if (extension == "json") {
                    characterCardService.importFromJson(file.readText(), userId)
                } else {
                    val pngBytes = file.readBytes()
                    val pngResult = characterCardService.importFromPng(pngBytes, userId)
                    if (pngResult.isSuccess) pngResult
                    else {
                        val jsonString = file.readText()
                        characterCardService.importFromJson(jsonString, userId)
                    }
                }
                if (result.isSuccess) {
                    val data = result.getOrThrow()
                    val roleId = data["role_id"] as String
                    val sceneId = data["scene_id"] as String
                    _toastMessage.value = data["message"] as? String ?: AppLocale.string(R.string.user_import_success)
                    onSuccess(roleId, sceneId)
                } else {
                    _toastMessage.value = AppLocale.string(R.string.common_import_failed_detail, result.exceptionOrNull()?.message ?: "")
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_import_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun toggleSystemSettings() {
        _systemSettingsVisible.value = !_systemSettingsVisible.value
    }

    fun clearToast() { _toastMessage.value = null }

    private suspend fun uriToFile(uri: Uri, context: Context): File = withContext(Dispatchers.IO) {
        val inputStream = context.contentResolver.openInputStream(uri)
        val file = File(context.cacheDir, "upload_${System.currentTimeMillis()}")
        inputStream?.use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        file
    }
}