package com.ai.stargglechat.ui.aiitem

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.identity.IdentityKind
import com.ai.stargglechat.data.local.identity.IdentityStore
import com.ai.stargglechat.data.model.MyItemCard
import com.ai.stargglechat.data.model.MyRolesAndRoomsData
import com.ai.stargglechat.data.model.RoleCardItem
import com.ai.stargglechat.data.model.RoomCardItem
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.repository.adventure.*
import com.ai.stargglechat.data.service.*
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.network.NetworkGuard
import com.ai.stargglechat.network.NetworkMonitor
import com.ai.stargglechat.network.service.CallModelStreamService
import com.ai.stargglechat.network.service.RoomAIService
import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.config.SwitchConfig
import com.ai.stargglechat.services.RoleCardSceneService
import com.ai.stargglechat.ui.util.ImagePathResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoomCardEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

class AIItemViewModel(application: Application) : AndroidViewModel(application) {
    // ========= 数据库与服务实例 =========
    private val db: AppDatabase = StarggleChatApp.getDatabase()

    // Repository
    private val roleCardRepo = RoleCardRepository(db.roleCardDao())
    private val roleCardSceneRepo = RoleCardSceneRepository(db.roleCardSceneDao())
    private val roomCardRepo = RoomCardRepository(db.roomCardDao())
    private val roomMemberRepo = RoomMemberRepository(db.roomMemberDao())
    private val roomDialogueHistoryRepo = RoomDialogueHistoryRepository(db.roomDialogueHistoryDao())
    private val roomDialogueHistorySummaryRepo = RoomDialogueHistorySummaryRepository(db.roomDialogueHistorySummaryDao())
    private val roomDialogueEventRepo = RoomDialogueEventRepository(db.roomDialogueEventDao())
    private val userInfoRepo = UserInfoRepository(db.userInfoDao())
    private val userDialogueHistoryRepo = UserDialogueHistoryRepository(db.userDialogueHistoryDao())
    private val userDialogueHistorySummaryRepo = UserDialogueHistorySummaryRepository(db.userDialogueHistorySummaryDao())
    private val userDialogueEventRepo = com.ai.stargglechat.data.repository.UserDialogueEventRepository(db.userDialogueEventDao())
    private val roleLiveStateRepo = com.ai.stargglechat.data.repository.RoleLiveStateRepository(db.roleLiveStateDao())
    private val chatSummaryInfoRepo = ChatSummaryInfoRepository(db.chatSummaryInfoDao())
    private val aiSwitchRepo = AiSwitchRepository(db.aiSwitchDao())
    private val userPossibleDialogueRepo = UserPossibleDialogueRepository(db.userPossibleDialogueDao())

    // Adventure repositories
    private val roomMapRepo = RoomMapRepository(db.roomMapDao())
    private val roomMapPowerRepo = RoomMapPowerRepository(db.roomMapPowerDao())
    private val roomMapMonsterRepo = RoomMapMonsterRepository(db.roomMapMonsterDao())
    private val roomMapItemRepo = RoomMapItemRepository(db.roomMapItemDao())
    private val roomMapEquipRepo = RoomMapEquipRepository(db.roomMapEquipDao())
    private val roomMapRoleInfoRepo = RoomMapRoleInfoRepository(db.roomMapRoleInfoDao())
    private val roomRoleTaskRepo = RoomRoleTaskRepository(db.roomRoleTaskDao())
    private val roomMapRoleMemoryRepo = RoomMapRoleMemoryRepository(db.roomMapRoleMemoryDao())
    private val roomRagIndexRepo = RoomRagIndexRepository(db.roomRagIndexDao())
    private val entityEventMemoryRepo = EntityEventMemoryRepository(db.entityEventMemoryDao())
    private val foreshadowingRepo = ForeshadowingRepository(db.foreshadowingDao())
    private val roomAdventureSnapshotRepo = RoomAdventureSnapshotRepository(db.roomAdventureSnapshotDao())
    private val roomMonsterSceneStateRepo = RoomMonsterSceneStateRepository(db.roomMonsterSceneStateDao())

    // Service
    private val roomAdventureService = RoomAdventureService(
        roomMapRepo, roomMapRoleInfoRepo,
        roomMapRoleMemoryRepo, roomRagIndexRepo,
        entityEventMemoryRepo,
        foreshadowingRepo,
        roomRoleTaskRepo,
        roomMemberRepo,
        roomAdventureSnapshotRepo,
        roleCardRepo
    )
    private val authService = AuthService(userInfoRepo)
    private val userInfoService = UserInfoService(userInfoRepo)
    private val roleCardService = RoleCardService(
        roleCardRepo, userInfoRepo, roleCardSceneRepo,
        userDialogueHistoryRepo, userDialogueHistorySummaryRepo,
        chatSummaryInfoRepo, roomCardRepo, roomMemberRepo,
        userDialogueEventRepo,
        roleLiveStateRepo
    )
    private val roomCardSceneRepo = RoomCardSceneRepository(db.roomCardSceneDao())
    private val roomCardSceneService = RoomCardSceneService(
        roomCardSceneRepo, roomCardRepo, roomDialogueHistoryRepo,
        roomDialogueHistorySummaryRepo, roomDialogueEventRepo,
        userInfoRepo, roomAdventureService
    )
    private val roomCardService = RoomCardService(
        roomCardRepo, roomMemberRepo, roomDialogueHistoryRepo,
        roomDialogueHistorySummaryRepo, roomDialogueEventRepo,
        userInfoRepo, roleCardRepo,
        RoomAIService(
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
    )
    private val roleCardSceneService = RoleCardSceneService(
        roleCardSceneRepo, roleCardRepo, chatSummaryInfoRepo,
        userDialogueHistoryRepo, userDialogueHistorySummaryRepo,
        userDialogueEventRepo, roleLiveStateRepo
    )

    // Adventure sync service
    private val adventureSyncService = AdventureSyncService(
        roomCardRepo, roomMemberRepo, roleCardRepo, roomMapRepo, roomMapMonsterRepo,
        roomMapItemRepo, roomMapEquipRepo, roomMapPowerRepo,
        roomMapRoleInfoRepo,
        db = db
    )

    // ── 本地身份 / 访客模式 ──
    private val identityStore: IdentityStore = StarggleChatApp.instance.identityStore
    private val guestIdentityService = GuestIdentityService(userInfoRepo)
    private val presetRoleSeeder = PresetRoleSeeder(application, roleCardRepo)
    private val userDataMigrationService = UserDataMigrationService(db, userInfoRepo)

    // ── 本地持久化 ──
    private val prefs = getApplication<Application>().getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    // ── UI 状态 ──
    private val _currentTab = MutableStateFlow("role")
    val currentTab: StateFlow<String> = _currentTab.asStateFlow()

    private val _roles = MutableStateFlow<List<RoleCardItem>>(emptyList())
    val roles: StateFlow<List<RoleCardItem>> = _roles.asStateFlow()

    private val _rooms = MutableStateFlow<List<RoomCardItem>>(emptyList())
    val rooms: StateFlow<List<RoomCardItem>> = _rooms.asStateFlow()

    private val _myItemsData = MutableStateFlow<MyRolesAndRoomsData?>(null)
    val myItemsData: StateFlow<MyRolesAndRoomsData?> = _myItemsData.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _activeFilters = MutableStateFlow<Set<String>>(emptySet())
    val activeFilters: StateFlow<Set<String>> = _activeFilters.asStateFlow()

    private val _isLoggedIn = MutableStateFlow(false)
    val isLoggedIn: StateFlow<Boolean> = _isLoggedIn.asStateFlow()

    private val _userId = MutableStateFlow("") // 加密后的用户ID
    val userId: StateFlow<String> = _userId.asStateFlow()

    private val _showAuthDialog = MutableStateFlow(false)
    val showAuthDialog: StateFlow<Boolean> = _showAuthDialog.asStateFlow()

    // 验证码倒计时（秒）：deadline 持久化到 prefs，关闭弹窗或重启应用后仍保持
    private val _codeCountdown = MutableStateFlow(0)
    val codeCountdown: StateFlow<Int> = _codeCountdown.asStateFlow()
    private var codeCountdownJob: Job? = null

    private val _showLogoutDialog = MutableStateFlow(false)
    val showLogoutDialog: StateFlow<Boolean> = _showLogoutDialog.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _deleteSceneResult = MutableStateFlow<String?>(null)
    val deleteSceneResult: StateFlow<String?> = _deleteSceneResult.asStateFlow()

    // 注册成功状态，用于自动切换到登录界面
    private val _registrationSuccess = MutableStateFlow(false)
    val registrationSuccess: StateFlow<Boolean> = _registrationSuccess.asStateFlow()

    // 云端角色获取独立状态，避免主页全局 loading
    private val _isFetchingCloudRoles = MutableStateFlow(false)
    val isFetchingCloudRoles: StateFlow<Boolean> = _isFetchingCloudRoles.asStateFlow()

    // 云端聊天室获取独立状态，避免主页全局 loading
    private val _isFetchingCloudRooms = MutableStateFlow(false)
    val isFetchingCloudRooms: StateFlow<Boolean> = _isFetchingCloudRooms.asStateFlow()

    // 故事冒险云端全量数据同步状态
    private val _isFetchingCloudAdventureData = MutableStateFlow(false)
    val isFetchingCloudAdventureData: StateFlow<Boolean> = _isFetchingCloudAdventureData.asStateFlow()

    // ── 分页常量 ──
    companion object {
        const val CLOUD_PAGE_SIZE = 10
        const val PAGE_SIZE = 10
        private const val CODE_COOLDOWN_MS = 60_000L
        private const val KEY_CODE_DEADLINE = "verificationCodeDeadline"
    }

    // 云端角色分页
    private val _cloudRolesPage = MutableStateFlow(1)
    val cloudRolesPage: StateFlow<Int> = _cloudRolesPage.asStateFlow()
    private val _cloudRolesTotalPages = MutableStateFlow(1)
    val cloudRolesTotalPages: StateFlow<Int> = _cloudRolesTotalPages.asStateFlow()
    private val _cloudRolesHasMore = MutableStateFlow(true)
    val cloudRolesHasMore: StateFlow<Boolean> = _cloudRolesHasMore.asStateFlow()
    private val _isLoadingMoreCloudRoles = MutableStateFlow(false)
    val isLoadingMoreCloudRoles: StateFlow<Boolean> = _isLoadingMoreCloudRoles.asStateFlow()

    // 云端房间分页
    private val _cloudRoomsPage = MutableStateFlow(1)
    val cloudRoomsPage: StateFlow<Int> = _cloudRoomsPage.asStateFlow()
    private val _cloudRoomsTotalPages = MutableStateFlow(1)
    val cloudRoomsTotalPages: StateFlow<Int> = _cloudRoomsTotalPages.asStateFlow()
    private val _cloudRoomsHasMore = MutableStateFlow(true)
    val cloudRoomsHasMore: StateFlow<Boolean> = _cloudRoomsHasMore.asStateFlow()
    private val _isLoadingMoreCloudRooms = MutableStateFlow(false)
    val isLoadingMoreCloudRooms: StateFlow<Boolean> = _isLoadingMoreCloudRooms.asStateFlow()

    // ── 本地分页状态（故事冒险 / 角色卡库） ──
    // 本地角色分页
    private val _localRolesHasMore = MutableStateFlow(true)
    val localRolesHasMore: StateFlow<Boolean> = _localRolesHasMore.asStateFlow()
    private val _isLoadingMoreLocalRoles = MutableStateFlow(false)
    val isLoadingMoreLocalRoles: StateFlow<Boolean> = _isLoadingMoreLocalRoles.asStateFlow()
    private val localRolesPage = AtomicInteger(1)

    // 本地房间分页
    private val _localRoomsHasMore = MutableStateFlow(true)
    val localRoomsHasMore: StateFlow<Boolean> = _localRoomsHasMore.asStateFlow()
    private val _isLoadingMoreLocalRooms = MutableStateFlow(false)
    val isLoadingMoreLocalRooms: StateFlow<Boolean> = _isLoadingMoreLocalRooms.asStateFlow()
    private val localRoomsPage = AtomicInteger(1)

    // 房间首页加载失败状态（仅表示"加载出错"，空搜索结果/云端无数据不算失败）
    private val _roomsLoadFailed = MutableStateFlow(false)
    val roomsLoadFailed: StateFlow<Boolean> = _roomsLoadFailed.asStateFlow()

    // 个人中心子标签（我的角色/我的聊天室），持久化以在导航返回时恢复
    private val _personalSubTab = MutableStateFlow("myRoles")
    val personalSubTab: StateFlow<String> = _personalSubTab.asStateFlow()

    fun setPersonalSubTab(tab: String) {
        _personalSubTab.value = tab
    }

    // 探索页子标签（经典推荐/故事冒险）；默认恢复为角色探索
    private val _exploreSubTab = MutableStateFlow("recommend")
    val exploreSubTab: StateFlow<String> = _exploreSubTab.asStateFlow()

    fun setExploreSubTab(tab: String) {
        _exploreSubTab.value = tab
    }

    // 故事冒险页的标签过滤
    private val _selectedAdventureTag = MutableStateFlow("全部")
    val selectedAdventureTag: StateFlow<String> = _selectedAdventureTag.asStateFlow()

    fun setAdventureTag(tag: String) {
        _selectedAdventureTag.value = tag
        if (tag == "全部") {
            loadRoomsPaginated(1)
        } else {
            performSearch()
        }
    }

    init {
        // 本地身份先于一切 UI 动作就绪；访客也有完整的 user_info 行。
        val identity = identityStore.ensureLocalIdentity()
        _userId.value = identity.activeUserId
        _isLoggedIn.value = identity.isCloudSession
        resumeCodeCountdown()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                guestIdentityService.ensureGuestUser(identity.localUserId)
            } catch (e: Exception) {
                Log.w("AIItemVM", "Failed to ensure guest identity", e)
            }
        }

        checkLoginStatus()
        enforceOnlineLoginGate()
        // 首页默认「经典推荐」展示角色；故事冒险在切到对应子标签时再加载
        loadRolesPaginated(1)
    }

    fun switchTab(tab: String) {
        _currentTab.value = tab
        when (tab) {
            // "role" 按当前子标签加载角色或房间
            "role" -> if (_exploreSubTab.value == "adventure") loadRoomsPaginated(1) else loadRolesPaginated(1)
            "room" -> loadRoomsPaginated(1)
            "message", "personal" -> {
                // 本地身份恒存在（访客或云端），消息/我的不再要求登录
                val identity = identityStore.ensureLocalIdentity()
                _userId.value = identity.activeUserId
                loadMyItems()
            }
        }
    }

    /** 只清云会话、回落本地身份；绝不删除本地数据。 */
    private fun fallbackToGuest(reason: String = "", showLogin: Boolean = false) {
        val identity = identityStore.clearCloudSession()
        _isLoggedIn.value = false
        _userId.value = identity.activeUserId
        _myItemsData.value = null
        _showLogoutDialog.value = false
        if (showLogin || SwitchConfig.isOnlineMode) _showAuthDialog.value = true
        if (reason.isNotBlank()) _toastMessage.value = reason
        // 立即切回本地数据，避免继续显示云端账号的列表
        loadRolesPaginated(1)
        if (_currentTab.value in listOf("message", "personal")) loadMyItems()
    }

    fun initializeTabData(tab: String) {
        when (tab) {
            "role" -> {
                if (_exploreSubTab.value == "adventure") {
                    if (_rooms.value.isEmpty() && !_isLoading.value) loadRoomsPaginated(1)
                } else {
                    if (_roles.value.isEmpty() && !_isLoading.value) loadRolesPaginated(1)
                }
            }
            "room" -> if (_rooms.value.isEmpty() && !_isLoading.value) loadRoomsPaginated(1)
            "message", "personal" -> loadMyItems()
        }
    }

    // 公共 loadRoles，保持外部调用兼容，内部委托给分页版本
    fun loadRoles() = loadRolesPaginated(1)

    /**
     * 分页加载角色（本地优先）
     * page=1 时替换列表，page>1 时追加
     * 本地无数据且 page=1 时自动触发云端拉取
     */
    fun loadRolesPaginated(page: Int = 1, pageSize: Int = PAGE_SIZE, forceReload: Boolean = false) {
        val isFirstPage = page <= 1
        if (!forceReload) {
            if (isFirstPage) {
                if (_isLoading.value) return  // 防止并发首页加载
            } else {
                if (_isLoadingMoreLocalRoles.value) return
                _isLoadingMoreLocalRoles.value = true  // 同步设置，避免 TOCTOU
            }
        }

        viewModelScope.launch {
            if (isFirstPage) {
                _isLoading.value = true
                localRolesPage.set(1)
                _localRolesHasMore.value = true
            }

            try {
                val offset = (page - 1) * pageSize
                var entities = roleCardRepo.advancedSearch(
                    roleName = null,
                    userId = null,
                    sceneType = "public",
                    searchParams = null,
                    limit = pageSize,
                    offset = offset
                )

                // 本地没有任何角色：首次进入探索页时注入内置预设角色后重新查询
                if (isFirstPage && entities.isEmpty() && presetRoleSeeder.seedIfEmpty() > 0) {
                    entities = roleCardRepo.advancedSearch(
                        roleName = null,
                        userId = null,
                        sceneType = "public",
                        searchParams = null,
                        limit = pageSize,
                        offset = offset
                    )
                }

                if (entities.isNotEmpty()) {
                    val roleItems = entities.map { role ->
                        RoleCardItem(
                            roleId = role.roleId,
                            roleName = role.roleName,
                            roleAge = role.roleAge,
                            roleSex = role.roleSex,
                            customContent = role.customContent,
                            roleHeadImg = ImagePathResolver.resolve(getApplication(), role.roleHeadImg)
                        )
                    }
                    if (isFirstPage) {
                        _roles.value = roleItems.distinctBy { it.roleId }
                    } else {
                        _roles.value = (_roles.value + roleItems).distinctBy { it.roleId }
                    }
                    localRolesPage.set(page)
                    _localRolesHasMore.value = entities.size >= pageSize
                } else {
                    if (isFirstPage) {
                        // 本地为空：只有云会话才尝试云端第一页；访客保持空列表且不再翻页
                        if (identityStore.isCloudSession() && _userId.value.isNotBlank()) {
                            fetchCloudRoles(page = 1, pageSize = pageSize)
                        } else {
                            _roles.value = emptyList()
                            _localRolesHasMore.value = false
                        }
                    } else if (_cloudRolesHasMore.value &&
                        identityStore.isCloudSession() &&
                        _userId.value.isNotBlank()) {
                        // 本地数据不够，拉取云端下一页后再试
                        fetchCloudRolesForPage(page)
                    } else {
                        _localRolesHasMore.value = false
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_load_roles_failed_detail, e.message ?: "")
            } finally {
                if (isFirstPage) _isLoading.value = false
                else _isLoadingMoreLocalRoles.value = false
            }
        }
    }

    /**
     * 本地数据不够时，拉取云端下一页，存储后重试加载同一本地页
     * 委托给 fetchCloudRoles，消除重复代码
     */
    private fun fetchCloudRolesForPage(targetLocalPage: Int) {
        val nextCloudPage = _cloudRolesPage.value + 1
        fetchCloudRoles(
            page = nextCloudPage,
            pageSize = PAGE_SIZE,
            skipSetLoading = true,
            retryLocalPage = targetLocalPage
        )
    }

    /** 加载下一页角色（供 UI 滚动到底时调用） */
    fun loadMoreRoles() {
        if (!_localRolesHasMore.value || _isLoadingMoreLocalRoles.value) return
        loadRolesPaginated(localRolesPage.get() + 1)
    }

    // 公共 loadRooms，保持外部调用兼容，内部委托给分页版本
    fun loadRooms() = loadRoomsPaginated(1)

    /**
     * 分页加载房间（本地优先）
     * page=1 时替换列表，page>1 时追加
     * 本地无数据且 page=1 时自动触发云端拉取
     */
    fun loadRoomsPaginated(page: Int = 1, pageSize: Int = PAGE_SIZE, forceReload: Boolean = false, forceRefreshImages: Boolean = false) {
        val isFirstPage = page <= 1
        if (!forceReload) {
            if (isFirstPage) {
                if (_isLoading.value) return  // 防止并发首页加载
            } else {
                if (_isLoadingMoreLocalRooms.value) return
                _isLoadingMoreLocalRooms.value = true  // 同步设置，避免 TOCTOU
            }
        }

        viewModelScope.launch {
            if (isFirstPage) {
                _isLoading.value = true
                localRoomsPage.set(1)
                _localRoomsHasMore.value = true
                _roomsLoadFailed.value = false
            }

            try {
                val offset = (page - 1) * pageSize
                val entities = roomCardRepo.getAll(
                    sceneType = "public",
                    limit = pageSize,
                    offset = offset
                )

                if (entities.isNotEmpty()) {
                    val roomItems = entities.map { room ->
                        RoomCardItem(
                            roomId = room.roomId,
                            roomName = room.roomName,
                            roomHeadImg = ImagePathResolver.resolve(getApplication(), room.roomHeadImg),
                            roomOpeningLine = room.roomOpeningLine,
                            memberCount = null,
                            tagList = room.tagList
                        )
                    }
                    if (isFirstPage) {
                        _rooms.value = roomItems.distinctBy { it.roomId }
                    } else {
                        _rooms.value = (_rooms.value + roomItems).distinctBy { it.roomId }
                    }
                    localRoomsPage.set(page)
                    _localRoomsHasMore.value = entities.size >= pageSize
                } else {
                    if (isFirstPage) {
                        // 本地为空：只有云会话才尝试云端第一页；访客保持空列表且不再翻页
                        if (identityStore.isCloudSession() && _userId.value.isNotBlank()) {
                            fetchCloudRooms(page = 1, pageSize = pageSize, forceRefreshImages = forceRefreshImages)
                        } else {
                            _rooms.value = emptyList()
                            _localRoomsHasMore.value = false
                        }
                    } else if (_cloudRoomsHasMore.value &&
                        identityStore.isCloudSession() &&
                        _userId.value.isNotBlank()) {
                        // 本地数据不够，拉取云端下一页后再试
                        fetchCloudRoomsForPage(page)
                    } else {
                        _localRoomsHasMore.value = false
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_load_rooms_failed_detail, e.message ?: "")
                if (isFirstPage) _roomsLoadFailed.value = true
            } finally {
                if (isFirstPage) _isLoading.value = false
                else _isLoadingMoreLocalRooms.value = false
            }
        }
    }

    /**
     * 本地房间数据不够时，拉取云端下一页，存储后重试加载同一本地页
     * 委托给 fetchCloudRooms，消除重复代码
     */
    private fun fetchCloudRoomsForPage(targetLocalPage: Int) {
        val nextCloudPage = _cloudRoomsPage.value + 1
        fetchCloudRooms(
            page = nextCloudPage,
            pageSize = PAGE_SIZE,
            skipSetLoading = true,
            retryLocalPage = targetLocalPage
        )
    }

    /** 加载下一页房间（供 UI 滚动到底时调用） */
    fun loadMoreRooms() {
        if (!_localRoomsHasMore.value || _isLoadingMoreLocalRooms.value) return
        loadRoomsPaginated(localRoomsPage.get() + 1)
    }

    /** 清空本地公开角色数据并重新分页加载（替代原云端同步按钮） */
    fun clearLocalAndReloadRoles() {
        if (_isFetchingCloudRoles.value) return
        viewModelScope.launch {
            try {
                // 删除本地所有 public 角色（分批删除，避免遗漏超过默认 limit 的数据）
                deleteAllPublicRoles()
                // 重置分页状态并触发首次加载（本地为空会自动触发云端拉取）
                _roles.value = emptyList()
                localRolesPage.set(1)
                _localRolesHasMore.value = true
                loadRolesPaginated(1)
                // fetchCloudRoles 内部自行管理 _isFetchingCloudRoles 标志位，
                // 此处不设置，否则会导致 fetchCloudRoles 被自身的防重复检查阻塞
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_clear_roles_failed_detail, e.message ?: "")
            }
        }
    }

    private suspend fun deleteAllPublicRoles() {
        var hasMore = true
        while (hasMore) {
            val batch = roleCardRepo.getRoles(sceneType = "public", limit = 500)
            if (batch.isEmpty()) {
                hasMore = false
            } else {
                for (role in batch) {
                    roleCardRepo.deleteRole(role.roleId)
                }
            }
        }
    }

    /** 清空本地公开房间数据并重新分页加载（替代原云端同步按钮） */
    fun clearLocalAndReloadRooms() {
        if (_isFetchingCloudAdventureData.value || _isFetchingCloudRooms.value) return
        viewModelScope.launch {
            try {
                // 删除本地所有 public 房间（分批删除，避免遗漏超过默认 limit 的数据）
                deleteAllPublicRooms()
                // 重置分页状态并触发首次加载（本地为空会自动触发云端拉取）
                _rooms.value = emptyList()
                localRoomsPage.set(1)
                _localRoomsHasMore.value = true
                loadRoomsPaginated(1, forceRefreshImages = false)
                // fetchCloudRooms 内部自行管理 _isFetchingCloudRooms 标志位，
                // 此处不设置 _isFetchingCloudAdventureData，否则 UI 转圈永远不会停止
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_clear_rooms_failed_detail, e.message ?: "")
            }
        }
    }

    private suspend fun deleteAllPublicRooms() {
        var hasMore = true
        while (hasMore) {
            val batch = roomCardRepo.getAll(sceneType = "public", limit = 500)
            if (batch.isEmpty()) {
                hasMore = false
            } else {
                for (room in batch) {
                    // 先清理该房间的冒险基础数据（地图、怪物、道具、装备、力量、NPC模板、房间成员），
                    // 避免 room_card 删除后遗留孤儿数据
                    adventureSyncService.clearRoomAdventureData(room.roomId)
                    roomMemberRepo.deleteMembersByRoom(room.roomId)
                    roomCardRepo.deleteRoom(room.roomId)
                }
            }
        }
    }

    fun loadMyItems() {
        val identity = identityStore.ensureLocalIdentity()
        if (_userId.value.isBlank()) _userId.value = identity.activeUserId
        if (identity.activeUserId.isBlank()) return

        viewModelScope.launch {
            _isLoading.value = true
            try {
                // 访客也必须有 user_info 行，getMyRolesAndRooms 依赖它做身份校验
                if (identity.kind == IdentityKind.GUEST) {
                    guestIdentityService.ensureGuestUser(identity.localUserId)
                }
                val dataMap = roleCardService.getMyRolesAndRooms(identity.activeUserId)
                @Suppress("UNCHECKED_CAST")
                val roleChatData = dataMap["roleChatData"] as? List<Map<String, Any?>>
                @Suppress("UNCHECKED_CAST")
                val roomChatData = dataMap["roomChatData"] as? List<Map<String, Any?>>
                @Suppress("UNCHECKED_CAST")
                val roleData = dataMap["roleData"] as? List<Map<String, Any?>>
                @Suppress("UNCHECKED_CAST")
                val roomData = dataMap["roomData"] as? List<Map<String, Any?>>

                val myData = MyRolesAndRoomsData(
                    roleChatData = roleChatData?.map { item ->
                        MyItemCard(
                            type = item["type"] as? String,
                            roleId = item["roleId"] as? String,
                            roleName = item["roleName"] as? String,
                            roleHeadImg = ImagePathResolver.resolve(getApplication(),item["roleHeadImg"] as? String),
                            roomId = item["roomId"] as? String,
                            roomName = item["roomName"] as? String,
                            roomHeadImg = ImagePathResolver.resolve(getApplication(),item["roomHeadImg"] as? String),
                            sceneId = item["sceneId"] as? String,
                            lastMessage = item["lastMessage"] as? String,
                            lastChatTime = item["lastChatTime"] as? String,
                            chatCount = item["chatCount"] as? Int,
                            memberCount = item["memberCount"] as? Int
                        )
                    },
                    roomChatData = roomChatData?.map { item ->
                        MyItemCard(
                            type = item["type"] as? String,
                            roomId = item["roomId"] as? String,
                            roomName = item["roomName"] as? String,
                            sceneId = item["sceneId"] as? String,
                            roomHeadImg = ImagePathResolver.resolve(getApplication(),item["roomHeadImg"] as? String),
                            roleHeadImg = ImagePathResolver.resolve(getApplication(),item["roleHeadImg"] as? String),
                            lastMessage = item["lastMessage"] as? String,
                            lastChatTime = item["lastChatTime"] as? String,
                            memberCount = item["memberCount"] as? Int
                        )
                    },
                    roleData = roleData?.map { role ->
                        RoleCardItem(
                            roleId = role["roleId"] as? String ?: "",
                            roleName = role["roleName"] as? String ?: "",
                            roleAge = role["roleAge"] as? String,
                            roleSex = role["roleSex"] as? String,
                            customContent = role["customContent"] as? String,
                            roleHeadImg = ImagePathResolver.resolve(getApplication(),role["roleHeadImg"] as? String)
                        )
                    },
                    roomData = roomData?.map { room ->
                        RoomCardItem(
                            roomId = room["roomId"] as? String ?: "",
                            roomName = room["roomName"] as? String ?: "",
                            roomHeadImg = ImagePathResolver.resolve(getApplication(),room["roomHeadImg"] as? String),
                            roomOpeningLine = room["roomOpeningLine"] as? String,
                            memberCount = (room["members"] as? List<*>)?.size?.toString()
                        )
                    }
                )
                _myItemsData.value = myData
            } catch (e: Exception) {
                // 本地身份异常不再强制退出：提示重试即可，云会话由 token 校验单独管理
                if (e is NoSuchElementException || e is IllegalArgumentException) {
                    Log.w("AIItemVM", "loadMyItems invalid user data", e)
                    _toastMessage.value = AppLocale.string(R.string.item_local_data_load_failed_retry)
                } else {
                    _toastMessage.value = AppLocale.string(R.string.item_load_failed_detail, e.message ?: "")
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun updateSearchQuery(query: String) { _searchQuery.value = query }

    fun toggleFilterTag(tag: String) {
        val current = _activeFilters.value.toMutableSet()
        if (tag == "all") {
            _activeFilters.value = emptySet()
            loadRoles()
            return
        }
        if (current.contains(tag)) current.remove(tag) else current.add(tag)
        _activeFilters.value = current
        performSearch()
    }

    fun performSearch() {
        val query = _searchQuery.value.trim()
        val filters = _activeFilters.value.toList()
        viewModelScope.launch {
            _isLoading.value = true
            try {
                if (_exploreSubTab.value == "recommend") {
                    if (query.isEmpty() && filters.isEmpty()) {
                        loadRolesPaginated(1)
                        return@launch
                    }
                    val roles = roleCardService.searchRoleCardList(
                        roleName = query.ifEmpty { null },
                        userId = null,
                        searchParams = filters.ifEmpty { null },
                        sceneType = "public"
                    )
                    _roles.value = roles.map { role ->
                        RoleCardItem(
                            roleId = role["roleId"] as String,
                            roleName = role["roleName"] as String,
                            roleAge = role["roleAge"] as? String,
                            roleSex = role["roleSex"] as? String,
                            customContent = role["customContent"] as? String,
                            roleHeadImg = ImagePathResolver.resolve(getApplication(),role["roleHeadImg"] as? String)
                        )
                    }
                } else if (_exploreSubTab.value == "adventure") {
                    val tag = _selectedAdventureTag.value
                    val tagFilter = if (tag == "全部" || tag.isBlank()) null else tag
                    val rooms = roomCardService.searchRoomCardList(
                        roomName = query.ifEmpty { null },
                        tagFilter = tagFilter
                    )
                    _rooms.value = rooms.map { room ->
                        RoomCardItem(
                            roomId = room["roomId"] as? String ?: "",
                            roomName = room["roomName"] as? String ?: "",
                            roomHeadImg = ImagePathResolver.resolve(getApplication(),room["roomHeadImg"] as? String),
                            roomOpeningLine = room["roomOpeningLine"] as? String,
                            memberCount = (room["members"] as? List<*>)?.size?.toString(),
                            tagList = room["tagList"] as? String
                        )
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_search_error_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    /** 本地动作（打开角色/聊天室、创建、我的）只需本地身份，访客恒可用。 */
    fun requireActiveIdentity(): Boolean =
        identityStore.ensureLocalIdentity().activeUserId.isNotBlank()

    fun isCloudSession(): Boolean = identityStore.isCloudSession()

    /** 云端动作（发现页刷新、云同步、登录）才需要云会话。 */
    fun requireCloudSession(): Boolean {
        return if (identityStore.isCloudSession()) {
            true
        } else {
            showAuthDialog()
            false
        }
    }

    fun showAuthDialog() { _showAuthDialog.value = true }
    fun hideAuthDialog() { _showAuthDialog.value = false }

    /**
     * online 开关打开时的启动登录拦截：未登录立即弹 AuthDialog。
     * - 关（单机默认）：零行为，访客直用；
     * - 离线时不筑墙：登录/注册全依赖网络，弹了也登录不了，只提示（横幅/toast 解释），
     *   此时联网请求会以访客身份被网关拒绝并走既有错误链。
     */
    private fun enforceOnlineLoginGate() {
        if (!SwitchConfig.isOnlineMode) return
        if (identityStore.isCloudSession()) return
        if (NetworkMonitor.isOffline()) {
            _toastMessage.value = NetworkGuard.OFFLINE_MESSAGE
            return
        }
        showAuthDialog()
    }

    fun login(account: String, password: String) {
        if (!NetworkGuard.ensureOnline()) {
            _toastMessage.value = AppLocale.string(R.string.common_offline_message)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val gson = Gson()
                val jsonMediaType = "application/json".toMediaType()
                val loginBody = gson.toJson(mapOf("email" to account, "password" to password))

                var serverFound = false

                val authUrl = "${ServerConfig.staticServerUrl}/auth/verifyPassword"
                val request = Request.Builder()
                    .url(authUrl)
                    .post(loginBody.toRequestBody(jsonMediaType))
                    .build()
                val response = client.newCall(request).execute()
                serverFound = true
                val bodyStr = response.body?.string() ?: ""

                // 处理 HTTP 错误响应（FastAPI HTTPException → {"detail": "..."}）
                if (!response.isSuccessful) {
                    val errorMap = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>
                    _toastMessage.value = errorMap?.get("detail") as? String
                        ?: AppLocale.string(R.string.item_login_failed_code, response.code)
                    return@launch
                }

                @Suppress("UNCHECKED_CAST")
                val map = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val data = map?.get("data") as? Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val innerData = data?.get("data") as? Map<String, Any?>

                if (data?.get("success") == "true") {
                    val uid = innerData?.get("userId") as? String ?: ""
                    val lid = innerData?.get("loginId") as? String ?: account
                    val token = innerData?.get("token") as? String ?: ""

                    // 【关键】先将用户信息同步到本地数据库，再更新 UI 状态
                    // 避免 UI 已可交互但数据库尚未提交的竞态条件
                    val email = innerData?.get("email") as? String ?: account
                    // 服务器原始值（可能为 null），避免 fallback 默认值覆盖本地已保存的数据
                    val serverUserName = innerData?.get("userName") as? String
                    val serverHeadImg = innerData?.get("userHeadImg") as? String
                    val serverBasicInfo = innerData?.get("userBasicInfo") as? String
                    val serverSystemSettings = innerData?.get("systemSettings") as? String
                    val serverIpAddr = innerData?.get("ipAddr") as? String

                    // 访客首次登录：把本机访客身份下的作品迁移到云端账号。
                    // 必须在 user_info 同步之前执行，迁移出的 user_info 行会被下面的逻辑更新为云端资料。
                    val identityBeforeLogin = identityStore.current()
                    // 只迁移"真正的访客数据"（local_ 前缀）。
                    // 登出后的本地身份已提升为上一个云账号 id，不能再迁入新账号，避免串号。
                    if (identityBeforeLogin.kind == IdentityKind.GUEST &&
                        identityBeforeLogin.localUserId.startsWith(IdentityStore.LOCAL_ID_PREFIX) &&
                        identityBeforeLogin.localUserId != uid
                    ) {
                        try {
                            userDataMigrationService.migrate(
                                from = identityBeforeLogin.localUserId,
                                to = uid,
                                targetLoginId = lid,
                                targetEmail = email
                            ).onFailure { Log.w("AIItemVM", "Guest data migration failed", it) }
                        } catch (e: Exception) {
                            Log.w("AIItemVM", "Guest data migration error", e)
                        }
                    }

                    try {
                        // 优先按 userId 查询；查不到时按 loginId 复用旧行。
                        // 云端 userId 在重新登录时可能变化（同一账号映射到新 userId），
                        // 原实现"删除旧行再重建"会丢失本地头像/基本设定，改为迁移复用。
                        val existingByUid = userInfoRepo.getByUserId(uid)
                        val existingByLoginId = if (existingByUid == null) {
                            userInfoRepo.getByLoginId(lid)
                        } else null

                        if (existingByUid == null && existingByLoginId == null) {
                            // 全新账号：使用默认值填充必填字段
                            userInfoRepo.createUser(UserInfoEntity(
                                userId = uid,
                                userName = serverUserName ?: "UserOne",
                                userHeadImg = serverHeadImg ?: "default-avatar.png",
                                userBasicInfo = serverBasicInfo,
                                systemSettings = serverSystemSettings
                                    ?: "沉浸式角色扮演，你是{{char}}，用户是{{user}}。",
                                loginId = lid,
                                password = password,
                                email = email,
                                ipAddr = serverIpAddr ?: "127.0.0.1"
                            ))
                        } else {
                            val existing = existingByUid ?: existingByLoginId!!
                            // 服务器返回默认头像占位视为"无头像"，保留本地自定义头像
                            val effectiveHeadImg = serverHeadImg?.takeUnless {
                                it.isBlank() || it.equals("default-avatar.png", ignoreCase = true)
                            }
                            // 账号已存在：局部更新，null 字段保留本地值（头像/基本设定等不丢失）
                            userInfoRepo.updateUser(
                                userId = existing.userId,
                                userName = serverUserName,
                                userHeadImg = effectiveHeadImg,
                                userBasicInfo = serverBasicInfo,
                                systemSettings = serverSystemSettings,
                                email = email,
                                ipAddr = serverIpAddr
                            )
                            // 云端 userId 变化时迁移本地行主键，保证后续 getUserInfo(uid) 能命中
                            if (existing.userId != uid && uid.isNotBlank()) {
                                userInfoRepo.rekeyUser(existing.userId, uid)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("AIItemVM", "Failed to sync user info to local DB", e)
                        // 非致命错误：UI 状态仍然正常设置，loadMyItems 会处理缺失
                    }

                    // 数据库同步完成后再更新 UI 状态，避免竞态
                    val activated = identityStore.activateCloud(uid, lid, token)
                    _userId.value = activated.activeUserId
                    _isLoggedIn.value = true
                    _showAuthDialog.value = false
                    _toastMessage.value = AppLocale.string(R.string.item_login_success)

                    if (_currentTab.value in listOf("message", "personal")) {
                        loadMyItems()
                    }
                    return@launch
                } else {
                    val msg = innerData?.get("message") as? String
                        ?: data?.get("message") as? String
                        ?: AppLocale.string(R.string.item_login_failed)
                    _toastMessage.value = msg
                    return@launch
                }

                _toastMessage.value = if (serverFound) AppLocale.string(R.string.item_server_response_abnormal) else AppLocale.string(R.string.item_no_cloud_service)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_login_error_detail, e.message ?: "")
            }
        }
    }

    fun register(email: String, password: String, userName: String, confirmPassword: String, verificationCode: String) {
        if (!NetworkGuard.ensureOnline()) {
            _toastMessage.value = AppLocale.string(R.string.common_offline_message)
            return
        }
        if (password != confirmPassword) {
            _toastMessage.value = AppLocale.string(R.string.item_password_mismatch)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val gson = Gson()
                val jsonMediaType = "application/json".toMediaType()
                val registerData = mutableMapOf(
                    "email" to email,
                    "password" to password,
                    "verificationCode" to verificationCode
                )
                if (userName.isNotBlank()) {
                    registerData["userName"] = userName
                }
                val registerBody = gson.toJson(registerData)

                var serverFound = false
                val registerUrl = "${ServerConfig.staticServerUrl}/auth/register"

                val request = Request.Builder()
                    .url(registerUrl)
                    .post(registerBody.toRequestBody(jsonMediaType))
                    .build()
                val response = client.newCall(request).execute()
                serverFound = true
                val bodyStr = response.body?.string() ?: ""

                // 处理 HTTP 错误响应（FastAPI HTTPException → {"detail": "..."}）
                if (!response.isSuccessful) {
                    val errorMap = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>
                    _toastMessage.value = errorMap?.get("detail") as? String
                        ?: AppLocale.string(R.string.item_register_failed_code, response.code)
                    return@launch
                }

                @Suppress("UNCHECKED_CAST")
                val map = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>

                @Suppress("UNCHECKED_CAST")
                val data = map?.get("data") as? Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val innerData = data?.get("data") as? Map<String, Any?>

                if (data?.get("success") == "true") {
                    _toastMessage.value = data["message"] as? String ?: AppLocale.string(R.string.item_register_success_default)
                    _registrationSuccess.value = true

                    // 初始化默认运营商数据
                    val uid = innerData?.get("userId") as? String
                    if (!uid.isNullOrBlank()) {
                        try {
                            authService.initDefaultCompaniesForUser(uid)
                        } catch (e: Exception) {
                            Log.w("AIItemVM", "Failed to init default providers", e)
                        }
                    }

                    return@launch
                } else {
                    val msg = (data?.get("message") as? String)
                        ?: (map?.get("message") as? String)
                        ?: AppLocale.string(R.string.item_register_failed)
                    _toastMessage.value = msg
                    return@launch
                }

                _toastMessage.value = if (serverFound) AppLocale.string(R.string.item_server_response_abnormal) else AppLocale.string(R.string.item_no_cloud_service)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_register_error_detail, e.message ?: "")
            }
        }
    }

    fun sendVerificationCode(email: String) {
        if (email.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.item_email_required)
            return
        }
        if (!NetworkGuard.ensureOnline()) {
            _toastMessage.value = AppLocale.string(R.string.common_offline_message)
            return
        }
        startCodeCountdown()
        viewModelScope.launch(Dispatchers.IO) {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val gson = Gson()
            val jsonMediaType = "application/json".toMediaType()
            val body = gson.toJson(mapOf("email" to email))

            var serverFound = false
            val url = "${ServerConfig.staticServerUrl}/auth/sendVerificationCode"
            try {
                val request = Request.Builder()
                    .url(url)
                    .post(body.toRequestBody(jsonMediaType))
                    .build()
                val response = client.newCall(request).execute()
                serverFound = true
                val bodyStr = response.body?.string() ?: ""

                // 处理 HTTP 错误响应（FastAPI HTTPException → {"detail": "..."}）
                if (!response.isSuccessful) {
                    val errorMap = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>
                    _toastMessage.value = errorMap?.get("detail") as? String
                        ?: AppLocale.string(R.string.item_send_code_failed_code, response.code)
                    return@launch
                }

                @Suppress("UNCHECKED_CAST")
                val map = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>

                @Suppress("UNCHECKED_CAST")
                val data = map?.get("data") as? Map<String, Any?>

                if (data?.get("success") == "true") {
                    _toastMessage.value = AppLocale.string(R.string.item_code_sent)
                } else {
                    _toastMessage.value = (data?.get("message") as? String)
                        ?: (map?.get("message") as? String)
                                ?: AppLocale.string(R.string.item_send_code_failed)
                }
                return@launch

                _toastMessage.value =
                    if (serverFound) AppLocale.string(R.string.item_server_response_abnormal) else AppLocale.string(R.string.item_no_cloud_service)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_send_code_error_detail, e.message ?: "")
            }
        }
    }

    fun clearRegistrationSuccess() {
        _registrationSuccess.value = false
    }

    /** 开始 60s 验证码倒计时，deadline 落盘以便弹窗重开/重启后继续倒数 */
    private fun startCodeCountdown() {
        val deadline = System.currentTimeMillis() + CODE_COOLDOWN_MS
        prefs.edit().putLong(KEY_CODE_DEADLINE, deadline).apply()
        launchCodeCountdown(deadline)
    }

    /** 冷启动恢复未结束的验证码倒计时 */
    private fun resumeCodeCountdown() {
        val deadline = prefs.getLong(KEY_CODE_DEADLINE, 0L)
        if (deadline > System.currentTimeMillis()) {
            launchCodeCountdown(deadline)
        } else if (deadline != 0L) {
            prefs.edit().remove(KEY_CODE_DEADLINE).apply()
        }
    }

    private fun launchCodeCountdown(deadline: Long) {
        codeCountdownJob?.cancel()
        codeCountdownJob = viewModelScope.launch {
            while (true) {
                val remaining = ((deadline - System.currentTimeMillis() + 999) / 1000).toInt()
                if (remaining <= 0) {
                    _codeCountdown.value = 0
                    prefs.edit().remove(KEY_CODE_DEADLINE).apply()
                    break
                }
                _codeCountdown.value = remaining
                delay(500)
            }
        }
    }

    fun showLogoutConfirm() { _showLogoutDialog.value = true }
    fun dismissLogoutDialog() { _showLogoutDialog.value = false }

    fun logout() {
        // 只退出云端会话：本地身份与本地数据保留，可继续离线使用
        val identity = identityStore.clearCloudSession()
        _isLoggedIn.value = false
        _userId.value = identity.activeUserId
        _myItemsData.value = null
        _showLogoutDialog.value = false
        _currentTab.value = "role"
        _toastMessage.value = AppLocale.string(R.string.item_logout_success)
        // online 模式登出即重新筑墙（未登录不可用）；单机模式保持登出后自由使用
        if (SwitchConfig.isOnlineMode) showAuthDialog()
        viewModelScope.launch(Dispatchers.IO) {
            try {
                guestIdentityService.ensureGuestUser(identity.localUserId)
            } catch (e: Exception) {
                Log.w("AIItemVM", "Failed to restore guest identity after logout", e)
            }
        }
        loadRolesPaginated(1)
    }

    private fun checkLoginStatus() {
        val identity = identityStore.current()
        _userId.value = identity.activeUserId
        _isLoggedIn.value = identity.isCloudSession

        val savedToken = prefs.getString("authToken", "")?.takeIf { it.isNotBlank() }
        if (!identity.isCloudSession || savedToken == null) return
        // 离线时跳过 token 校验，保留离线云身份；横幅负责解释
        if (NetworkMonitor.isOffline()) return

        // 乐观使用云端身份，异步验证 token；失败才回落访客，网络异常保持离线云身份。
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val gson = Gson()
                val jsonMediaType = "application/json".toMediaType()
                val verifyBody = gson.toJson(mapOf("token" to savedToken))

                val verifyUrl = "${ServerConfig.staticServerUrl}/auth/verifyToken"

                val request = Request.Builder()
                    .url(verifyUrl)
                    .post(verifyBody.toRequestBody(jsonMediaType))
                    .build()
                val response = client.newCall(request).execute()
                val bodyStr = response.body?.string() ?: ""
                @Suppress("UNCHECKED_CAST")
                val map = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val data = map?.get("data") as? Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val innerData = data?.get("data") as? Map<String, Any?>

                if (data?.get("success") == "true" && innerData != null) {
                    val uid = innerData["userId"] as? String ?: return@launch
                    val lid = innerData["loginId"] as? String ?: return@launch
                    val previousUserId = identity.activeUserId
                    // 云端 userId 变化时，把旧身份下的全部业务数据迁移到新 id
                    if (previousUserId.isNotBlank() && previousUserId != uid) {
                        try {
                            userDataMigrationService.migrate(
                                from = previousUserId,
                                to = uid,
                                targetLoginId = lid
                            ).onFailure { Log.w("AIItemVM", "Session restore: userId migration failed", it) }
                        } catch (e: Exception) {
                            Log.w("AIItemVM", "Session restore: userId migration error", e)
                        }
                    }
                    val activated = identityStore.activateCloud(uid, lid, savedToken)
                    _userId.value = activated.activeUserId
                    _isLoggedIn.value = true
                    return@launch
                }

                // token 验证失败：回落本地模式，不弹登录墙
                fallbackToGuest(AppLocale.string(R.string.item_cloud_session_expired))
            } catch (e: Exception) {
                // 网络异常时保留云身份，允许离线使用；离线横幅负责解释
                Log.w("AIItemVM", "Token verification error, keeping cloud session", e)
            }
        }
    }

    fun clearToast() { _toastMessage.value = null }

    fun deleteScene(sceneId: String, userId: String, roleId: String) {
        if (userId.isBlank() || sceneId.isBlank() || roleId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.common_params_missing)
            return
        }
        viewModelScope.launch {
            try {
                val success = roleCardSceneService.deleteScene(sceneId, userId, roleId)
                if (success.isSuccess) {
                    _deleteSceneResult.value = "success"
                    loadMyItems()
                } else {
                    _deleteSceneResult.value = success.exceptionOrNull()?.message ?: AppLocale.string(R.string.common_delete_failed)
                }
            } catch (e: Exception) {
                _deleteSceneResult.value = AppLocale.string(R.string.common_network_error_detail, e.message ?: "")
            }
        }
    }

    fun deleteRoomScene(sceneId: String, userId: String, roomId: String) {
        if (userId.isBlank() || sceneId.isBlank() || roomId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.common_params_missing)
            return
        }
        viewModelScope.launch {
            try {
                val result = roomCardSceneService.deleteScene(sceneId, userId, roomId)
                if (result.isSuccess) {
                    _deleteSceneResult.value = "success"
                    loadMyItems()
                } else {
                    _deleteSceneResult.value = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.common_delete_failed)
                }
            } catch (e: Exception) {
                _deleteSceneResult.value = AppLocale.string(R.string.common_network_error_detail, e.message ?: "")
            }
        }
    }

    fun clearDeleteSceneResult() { _deleteSceneResult.value = null }

    // ==================== AIItemViewModel.kt 新增方法 ====================
    suspend fun initNewScene(userId: String, roleId: String): String? {
        return try {
            val (newSceneId, _) = roleCardService.initSceneInfo(userId, roleId, "")
            newSceneId
        } catch (e: Exception) {
            _toastMessage.value = AppLocale.string(R.string.item_create_scene_failed_detail, e.message ?: "")
            null
        }
    }

    suspend fun findOrCreateRoomScene(userId: String, roomId: String): String? {
        return try {
            val minSceneId = roomCardSceneRepo.getMinSceneId(userId, roomId)
            if (minSceneId != null) {
                val historyCount = roomDialogueHistoryRepo.countByRoomUserScene(roomId, userId, minSceneId)
                if (historyCount > 0) {
                    minSceneId
                } else {
                    val result = roomCardSceneService.initRoomSceneInfo(null, userId, roomId)
                    result.getOrNull()?.sceneId
                }
            } else {
                val result = roomCardSceneService.initRoomSceneInfo(null, userId, roomId)
                result.getOrNull()?.sceneId
            }
        } catch (e: Exception) {
            _toastMessage.value = AppLocale.string(R.string.item_init_room_scene_failed_detail, e.message ?: "")
            null
        }
    }

    suspend fun findOrCreateScene(userId: String, roleId: String): String? {
        return try {
            // 续上最近一次会话，而不是最早创建的会话
            val existing = roleCardSceneRepo.getLatestSceneId(userId, roleId)
            if (existing != null) {
                existing
            } else {
                val (newSceneId, _) = roleCardService.initSceneInfo(userId, roleId, "")
                newSceneId
            }
        } catch (e: Exception) {
            _toastMessage.value = AppLocale.string(R.string.item_load_scene_failed_detail, e.message ?: "")
            null
        }
    }

    suspend fun findOrCreateSceneWithHistoryCheck(userId: String, roleId: String): String? {
        return try {
            val existing = roleCardSceneRepo.getLatestSceneId(userId, roleId)
            if (existing != null) {
                val historyCount = userDialogueHistoryRepo.countByRoleUserScene(roleId, userId, existing)
                if (historyCount > 0) {
                    existing
                } else {
                    val (newSceneId, _) = roleCardService.initSceneInfo(userId, roleId, "")
                    newSceneId
                }
            } else {
                val (newSceneId, _) = roleCardService.initSceneInfo(userId, roleId, "")
                newSceneId
            }
        } catch (e: Exception) {
            _toastMessage.value = AppLocale.string(R.string.item_load_scene_failed_detail, e.message ?: "")
            null
        }
    }

    //批量删除
    fun batchDeleteScenes(selectedItems: List<MyItemCard>, userId: String) {
        viewModelScope.launch {
            var successCount = 0
            for (item in selectedItems) {
                if (item.type == "role" && item.sceneId != null && item.roleId != null) {
                    try {
                        val result = roleCardSceneService.deleteScene(item.sceneId, userId, item.roleId)
                        if (result.isSuccess) successCount++
                    } catch (e: Exception) {
                        _toastMessage.value = AppLocale.string(R.string.item_batch_delete_error_detail, e.message ?: "")
                    }
                } else if (item.type == "room" && item.sceneId != null && item.roomId != null) {
                    try {
                        val result = roomCardSceneService.deleteScene(item.sceneId, userId, item.roomId)
                        if (result.isSuccess) successCount++
                    } catch (e: Exception) {
                        _toastMessage.value = AppLocale.string(R.string.item_batch_delete_error_detail, e.message ?: "")
                    }
                }
            }
            if (successCount > 0) {
                loadMyItems()
                _toastMessage.value = AppLocale.string(R.string.item_batch_delete_success, successCount)
            } else {
                _toastMessage.value = AppLocale.string(R.string.item_no_deletable_records)
            }
        }
    }

    /**
     * 从云端分页获取公开角色
     * @param page 页码，从 1 开始；page=1 时重置分页状态
     * @param pageSize 每页数量
     * @param retryLocalPage 云端数据存储后重试的本地页码，null 则默认加载第1页
     */
    fun fetchCloudRoles(page: Int = 1, pageSize: Int = CLOUD_PAGE_SIZE, skipSetLoading: Boolean = false, retryLocalPage: Int? = null) {
        val currentUserId = _userId.value
        if (!identityStore.isCloudSession() || currentUserId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.item_cloud_sync_requires_login)
            return
        }
        if (!NetworkGuard.ensureOnline()) {
            _toastMessage.value = NetworkGuard.OFFLINE_MESSAGE
            return
        }

        // 防止重复请求
        if (_isFetchingCloudRoles.value || _isLoadingMoreCloudRoles.value) return

        val isFirstPage = page <= 1
        // 同步占位（含内部本地翻页补拉），避免两次快速调用同时通过守卫
        if (isFirstPage) {
            _isFetchingCloudRoles.value = true
            _cloudRolesPage.value = 1
            _cloudRolesHasMore.value = true
        } else {
            _isLoadingMoreCloudRoles.value = true
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val gson = Gson()
                val jsonMediaType = "application/json".toMediaType()
                val authToken = prefs.getString("authToken", "")?.takeIf { it.isNotBlank() }

                if (authToken.isNullOrBlank()) {
                    _toastMessage.value = AppLocale.string(R.string.item_relogin_required)
                    return@launch
                }

                // 1. 验证 JWT token
                val availableIp = verifyTokenAndGetIp(client, gson, jsonMediaType, authToken)
                if (availableIp == null) {
                    _toastMessage.value = AppLocale.string(R.string.item_no_cloud_service)
                    return@launch
                }

                // 2. 分页获取公开角色
                val roleUrl = "${availableIp}room/getAllCharacter"
                val roleBody = gson.toJson(
                    mapOf(
                        "userId" to currentUserId,
                        "sceneType" to "public",
                        "page" to page,
                        "pageSize" to pageSize
                    )
                )
                val roleRequest = Request.Builder()
                    .url(roleUrl)
                    .addHeader("Authorization", "Bearer $authToken")
                    .post(roleBody.toRequestBody(jsonMediaType))
                    .build()
                val roleResponse = client.newCall(roleRequest).execute()
                if (!roleResponse.isSuccessful) {
                    _toastMessage.value = AppLocale.string(R.string.item_fetch_cloud_roles_failed_code, roleResponse.code)
                    return@launch
                }
                val roleBodyStr = roleResponse.body?.string()
                @Suppress("UNCHECKED_CAST")
                val roleMap = gson.fromJson(roleBodyStr, Map::class.java) as? Map<String, Any?>
                if (roleMap == null || roleMap["code"] != 200.0) {
                    _toastMessage.value = AppLocale.string(
                        R.string.item_cloud_response_abnormal,
                        roleMap?.get("message")?.toString() ?: AppLocale.string(R.string.item_unknown_error)
                    )
                    return@launch
                }

                @Suppress("UNCHECKED_CAST")
                val dataMap = roleMap["data"] as? Map<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val roleCards = dataMap?.get("roleCards") as? List<Map<String, Any?>>
                val totalPages = (dataMap?.get("totalPages") as? Number)?.toInt() ?: 1

                if (roleCards.isNullOrEmpty()) {
                    if (isFirstPage) _toastMessage.value = AppLocale.string(R.string.item_no_cloud_roles)
                    _cloudRolesHasMore.value = false
                    return@launch
                }

                // 3. 存入本地（存在则更新，不存在则新增）
                var storedCount = 0
                for (card in roleCards) {
                    val roleId = card["roleId"] as? String ?: continue
                    val relPath = card["roleHeadImg"] as? String
                    // 仅存储相对路径，加载时由 ImagePathResolver 拼装完整 URL
                    val headImg = if (!relPath.isNullOrBlank()) relPath else ""
                    // 保留云端原始 userId，不替换为本地用户 ID
                    val cloudUserId = card["userId"] as? String ?: currentUserId

                    val existing = roleCardRepo.getByRoleId(roleId)
                    val entity = RoleCardEntity(
                        roleId = roleId,
                        userId = cloudUserId,
                        roleName = card["roleName"] as? String ?: "",
                        roleSex = card["roleSex"] as? String ?: "",
                        roleAge = card["roleAge"] as? String ?: "",
                        roleHeadImg = headImg,
                        roleBackImg = card["roleBackImg"] as? String,
                        customContent = card["customContent"] as? String,
                        dialogueScene = card["dialogueScene"] as? String,
                        openingLine = card["openingLine"] as? String,
                        userPerception = card["userPerception"] as? String,
                        sceneType = card["sceneType"] as? String ?: "public",
                        sceneSummary = card["sceneSummary"] as? String,
                        specialContentSupplement = card["specialContentSupplement"] as? String,
                        voiceType = card["voiceType"] as? String,
                        createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis()
                    )
                    roleCardRepo.createRole(entity)
                    storedCount++

                    // 下载头像到本地缓存，后续 ImagePathResolver 优先命中本地文件
                    // 清空本地重新加载时强制刷新所有图片，确保云端图片变更后本地同步最新版本
                    if (!relPath.isNullOrBlank()) {
                        // 从 clearLocalAndReloadRoles 触发时（本地已被清空），existing 为 null，需要强制刷新已缓存的文件
                        val forceRefresh = existing == null || (existing.roleHeadImg != headImg)
                        ImagePathResolver.downloadToLocal(getApplication(), relPath, forceRefresh = forceRefresh)
                    }
                    // 头像路径变更时清理旧缓存文件
                    if (existing != null && !existing.roleHeadImg.isNullOrBlank() &&
                        existing.roleHeadImg != headImg) {
                        val oldFile = File(getApplication<android.app.Application>().filesDir, existing.roleHeadImg)
                        if (oldFile.exists()) oldFile.delete()
                    }
                }

                // 4. 更新分页状态
                _cloudRolesPage.value = page
                _cloudRolesTotalPages.value = totalPages
                _cloudRolesHasMore.value = page < totalPages

                // 直接用内存中的 roleCards 构建 RoleCardItem 追加到 UI 列表，
                // 避免绕道 DB 查询时 ORDER BY updated_at DESC 导致后获取的页排到前面、
                // OFFSET 跳过新数据返回旧数据、distinctBy 去重后无新增的 bug
                val newItems = roleCards.mapNotNull { card ->
                    val roleId = card["roleId"] as? String ?: return@mapNotNull null
                    RoleCardItem(
                        roleId = roleId,
                        roleName = card["roleName"] as? String ?: "",
                        roleAge = card["roleAge"] as? String,
                        roleSex = card["roleSex"] as? String,
                        customContent = card["customContent"] as? String,
                        roleHeadImg = ImagePathResolver.resolve(getApplication(), card["roleHeadImg"] as? String)
                    )
                }
                if (isFirstPage) {
                    _roles.value = newItems.distinctBy { it.roleId }
                    localRolesPage.set(1)
                } else {
                    _roles.value = (_roles.value + newItems).distinctBy { it.roleId }
                    localRolesPage.set(retryLocalPage ?: localRolesPage.get() + 1)
                }
                _localRolesHasMore.value = _cloudRolesHasMore.value || newItems.size >= pageSize

                _toastMessage.value = if (isFirstPage) {
                    AppLocale.string(R.string.item_cloud_roles_synced_page, storedCount, page, totalPages)
                } else {
                    AppLocale.string(R.string.item_cloud_roles_page_appended, page, storedCount)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_fetch_cloud_roles_error_detail, e.message ?: "")
            } finally {
                if (isFirstPage) _isFetchingCloudRoles.value = false
                else _isLoadingMoreCloudRoles.value = false
            }
        }
    }

    /**
     * 加载下一页云端角色（供 UI 下滑到底部时调用）
     */
    fun fetchMoreCloudRoles() {
        if (!_cloudRolesHasMore.value || _isLoadingMoreCloudRoles.value || _isFetchingCloudRoles.value) return
        // 不在这里预置加载标志：fetchCloudRoles 内部会同步置位并在 finally 清除
        val nextPage = _cloudRolesPage.value + 1
        fetchCloudRoles(page = nextPage)
    }

    /**
     * 从云端分页获取房间全量冒险数据（房间卡、成员、地图、怪物、物品、装备、战力、角色信息）
     * 调用 POST /getAllRoomInfo 接口，分页同步房间数据到本地数据库
     *
     * @param page 页码，从 1 开始；page=1 时重置分页状态
     * @param pageSize 每页数量
     * @param retryLocalPage 云端数据存储后重试的本地页码，null 则默认加载第1页
     */
    fun fetchCloudRooms(page: Int = 1, pageSize: Int = CLOUD_PAGE_SIZE, skipSetLoading: Boolean = false, retryLocalPage: Int? = null, forceRefreshImages: Boolean = false) {
        val currentUserId = _userId.value
        if (!identityStore.isCloudSession() || currentUserId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.item_cloud_sync_requires_login)
            return
        }
        if (!NetworkGuard.ensureOnline()) {
            _toastMessage.value = NetworkGuard.OFFLINE_MESSAGE
            return
        }

        // 防止重复请求
        if (_isFetchingCloudRooms.value || _isLoadingMoreCloudRooms.value) return

        val isFirstPage = page <= 1
        // 同步占位（含内部本地翻页补拉），避免两次快速调用同时通过守卫
        if (isFirstPage) {
            _isFetchingCloudRooms.value = true
            _cloudRoomsPage.value = 1
            _cloudRoomsHasMore.value = true
            _roomsLoadFailed.value = false
        } else {
            _isLoadingMoreCloudRooms.value = true
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val gson = Gson()
                val jsonMediaType = "application/json".toMediaType()
                val authToken = prefs.getString("authToken", "")?.takeIf { it.isNotBlank() }

                if (authToken.isNullOrBlank()) {
                    _toastMessage.value = AppLocale.string(R.string.item_relogin_required)
                    if (isFirstPage) _roomsLoadFailed.value = true
                    return@launch
                }

                // 验证 token
                val availableIp = verifyTokenAndGetIp(client, gson, jsonMediaType, authToken)
                if (availableIp == null) {
                    _toastMessage.value = AppLocale.string(R.string.item_no_cloud_service)
                    if (isFirstPage) _roomsLoadFailed.value = true
                    return@launch
                }

                // POST 分页获取全量冒险数据
                val url = "${availableIp}room/getAllRoomInfo"
                val body = gson.toJson(
                    mapOf(
                        "userId" to currentUserId,
                        "page" to page,
                        "pageSize" to pageSize
                    )
                )
                val request = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $authToken")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()

                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    _toastMessage.value = AppLocale.string(R.string.item_fetch_cloud_rooms_failed_code, response.code)
                    if (isFirstPage) _roomsLoadFailed.value = true
                    return@launch
                }

                val bodyStr = response.body?.string()
                @Suppress("UNCHECKED_CAST")
                val responseMap = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>
                if (responseMap == null || responseMap["code"] != 200.0) {
                    _toastMessage.value = AppLocale.string(
                        R.string.item_cloud_response_abnormal,
                        responseMap?.get("message")?.toString() ?: AppLocale.string(R.string.item_unknown_error)
                    )
                    if (isFirstPage) _roomsLoadFailed.value = true
                    return@launch
                }

                @Suppress("UNCHECKED_CAST")
                val dataMap = responseMap["data"] as? Map<String, Any?>
                if (dataMap == null) {
                    if (isFirstPage) _toastMessage.value = AppLocale.string(R.string.item_no_cloud_rooms)
                    _cloudRoomsHasMore.value = false
                    return@launch
                }

                val totalRooms = (dataMap["totalRooms"] as? Number)?.toInt() ?: 0
                val totalPages = (dataMap["totalPages"] as? Number)?.toInt() ?: 1

                // 使用同步服务将房间数据写入本地数据库
                val result = adventureSyncService.syncAllRooms(currentUserId, dataMap)
                // 分页列表容忍部分房间失败（roomCount > 0 即推进页面），
                // 严格 success 判定仅用于全量同步入口，避免单房间失败卡死列表分页
                if (result.success || result.roomCount > 0) {
                    // 更新分页状态
                    _cloudRoomsPage.value = page
                    _cloudRoomsTotalPages.value = totalPages
                    _cloudRoomsHasMore.value = page < totalPages

                    // 后台下载所有房间头像和成员头像到本地缓存
                    downloadRoomAvatars(dataMap, forceRefresh = forceRefreshImages)

                    // 直接用内存中的 dataMap 构建 RoomCardItem 追加到 UI 列表，
                    // 避免绕道 DB 查询时 ORDER BY updated_at DESC 导致后获取的页排到前面、
                    // OFFSET 跳过新数据返回旧数据、distinctBy 去重后无新增的 bug
                    @Suppress("UNCHECKED_CAST")
                    val roomsList = dataMap["rooms"] as? List<Map<String, Any?>>
                    val newItems = roomsList?.mapNotNull { room ->
                        val roomCardData = room["roomCard"] as? Map<String, Any?> ?: return@mapNotNull null
                        val roomId = room["roomId"] as? String ?: return@mapNotNull null
                        RoomCardItem(
                            roomId = roomId,
                            roomName = roomCardData["roomName"] as? String ?: "",
                            roomHeadImg = ImagePathResolver.resolve(getApplication(), roomCardData["roomHeadImg"] as? String),
                            roomOpeningLine = roomCardData["roomOpeningLine"] as? String,
                            memberCount = null,
                            tagList = roomCardData["tagList"] as? String
                        )
                    } ?: emptyList()
                    if (isFirstPage) {
                        _rooms.value = newItems.distinctBy { it.roomId }
                        localRoomsPage.set(1)
                    } else {
                        _rooms.value = (_rooms.value + newItems).distinctBy { it.roomId }
                        localRoomsPage.set(retryLocalPage ?: localRoomsPage.get() + 1)
                    }
                    _localRoomsHasMore.value = _cloudRoomsHasMore.value || newItems.size >= PAGE_SIZE

                    if (isFirstPage) {
                        _toastMessage.value = AppLocale.string(
                            R.string.item_adventure_sync_success_page,
                            result.roomCount, result.totalCount, page, totalPages
                        )
                    } else {
                        _toastMessage.value = AppLocale.string(
                            R.string.item_adventure_page_appended, page, result.roomCount
                        )
                    }
                } else {
                    _toastMessage.value = AppLocale.string(R.string.item_sync_failed_detail, result.error ?: "")
                    if (isFirstPage) _roomsLoadFailed.value = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_fetch_cloud_rooms_error_detail, e.message ?: "")
                if (isFirstPage) _roomsLoadFailed.value = true
            } finally {
                if (isFirstPage) _isFetchingCloudRooms.value = false
                else _isLoadingMoreCloudRooms.value = false
            }
        }
    }

    /**
     * 加载下一页云端房间（供 UI 下滑到底部时调用）
     */
    fun fetchMoreCloudRooms() {
        if (!_cloudRoomsHasMore.value || _isLoadingMoreCloudRooms.value || _isFetchingCloudRooms.value) return
        // 不在这里预置加载标志：fetchCloudRooms 内部会同步置位并在 finally 清除
        val nextPage = _cloudRoomsPage.value + 1
        fetchCloudRooms(page = nextPage)
    }

    /**
     * 删除"我的角色"中的某个角色
     */
    fun deleteMyRole(roleId: String, userId: String) {
        if (userId.isBlank() || roleId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.common_params_missing)
            return
        }
        viewModelScope.launch {
            try {
                val success = roleCardService.deleteRoleCard(userId, roleId)
                if (success) {
                    _toastMessage.value = AppLocale.string(R.string.common_deleted)
                    loadMyItems()          // 刷新"我的"标签页数据
                } else {
                    _toastMessage.value = AppLocale.string(R.string.common_delete_failed)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_network_error_detail, e.message ?: "")
            }
        }
    }

    /**
     * 删除"我的聊天室"中的某个聊天室
     * 同步删除 room_card、room_card_scene、room_dialogue_history 表对应记录。
     * room_members 由 RoomCardService.deleteRoomCard 一并清理，
     * 其他表（如 room_dialogue_history_summary、room_dialogue_event 等）由定时任务清除孤儿数据。
     */
    fun deleteMyRoom(roomId: String, userId: String) {
        if (userId.isBlank() || roomId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.common_params_missing)
            return
        }
        viewModelScope.launch {
            try {
                // 1. 清理该用户房间的所有冒险运行时数据（任务/资产/NPC/RAG索引等）
                val scene = roomCardSceneRepo.getByUserAndRoom(userId, roomId)
                if (scene != null) {
                    roomAdventureService.cleanupSceneAdventureData(userId, roomId, scene.sceneId)
                }
                // 2. 删除 room_card_scene（先删子表）
                roomCardSceneRepo.deleteByRoomAndUser(roomId, userId)
                // 3. 清理房间级模板数据（room_map 模板层地图）
                try { roomMapRepo.deleteByRoomId(roomId) } catch (_: Exception) {}
                // 4. 删除 room_card + room_dialogue_history + room_members
                roomCardService.deleteRoomCard(userId, roomId)
                _toastMessage.value = AppLocale.string(R.string.common_deleted)
                loadMyItems()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: SecurityException) {
                _toastMessage.value = e.message ?: AppLocale.string(R.string.item_room_delete_forbidden)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_delete_room_failed_detail, e.message ?: "")
            }
        }
    }

    /**
     * 从云端获取所有故事冒险房间的全量数据（房间卡、成员、地图、怪物、物品、装备、战力、角色信息）
     * 调用 POST /getAllRoomInfo 接口，分页同步房间数据到本地 Room 数据库
     */
    fun fetchAllCloudAdventureData() {
        val currentUserId = _userId.value
        if (!identityStore.isCloudSession() || currentUserId.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.item_cloud_sync_requires_login)
            return
        }
        if (!NetworkGuard.ensureOnline()) {
            _toastMessage.value = NetworkGuard.OFFLINE_MESSAGE
            return
        }

        if (_isFetchingCloudAdventureData.value || _isFetchingCloudRooms.value) {
            return // 已经在同步中，避免重复请求
        }

        viewModelScope.launch(Dispatchers.IO) {
            _isFetchingCloudAdventureData.value = true

            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val gson = Gson()
                val jsonMediaType = "application/json".toMediaType()
                val authToken = prefs.getString("authToken", "")?.takeIf { it.isNotBlank() }

                if (authToken.isNullOrBlank()) {
                    _toastMessage.value = AppLocale.string(R.string.item_relogin_required)
                    return@launch
                }

                // 验证 token 有效性
                val availableIp = verifyTokenAndGetIp(client, gson, jsonMediaType, authToken)
                if (availableIp == null) {
                    _toastMessage.value = AppLocale.string(R.string.item_no_cloud_service)
                    return@launch
                }

                // POST 请求分页获取全量冒险数据（从第 1 页开始）
                val url = "${availableIp}room/getAllRoomInfo"
                val body = gson.toJson(
                    mapOf(
                        "userId" to currentUserId,
                        "page" to 1,
                        "pageSize" to CLOUD_PAGE_SIZE
                    )
                )
                val request = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $authToken")
                    .post(body.toRequestBody(jsonMediaType))
                    .build()

                val response = client.newCall(request).execute()
                if (!response.isSuccessful) {
                    _toastMessage.value = AppLocale.string(R.string.item_fetch_adventure_failed_code, response.code)
                    return@launch
                }

                val bodyStr = response.body?.string()
                @Suppress("UNCHECKED_CAST")
                val responseMap = gson.fromJson(bodyStr, Map::class.java) as? Map<String, Any?>
                if (responseMap == null || responseMap["code"] != 200.0) {
                    _toastMessage.value = AppLocale.string(
                        R.string.item_cloud_response_abnormal,
                        responseMap?.get("message")?.toString() ?: AppLocale.string(R.string.item_unknown_error)
                    )
                    return@launch
                }

                @Suppress("UNCHECKED_CAST")
                val dataMap = responseMap["data"] as? Map<String, Any?>
                if (dataMap == null) {
                    _toastMessage.value = AppLocale.string(R.string.item_no_cloud_adventure)
                    return@launch
                }

                // 调用同步服务将房间数据写入本地数据库
                val result = adventureSyncService.syncAllRooms(currentUserId, dataMap)
                if (result.success) {
                    val totalRooms = (dataMap["totalRooms"] as? Number)?.toInt() ?: result.roomCount
                    val totalPages = (dataMap["totalPages"] as? Number)?.toInt() ?: 1

                    // 同步云端房间分页状态，供后续 fetchMoreCloudRooms 使用
                    _cloudRoomsPage.value = 1
                    _cloudRoomsTotalPages.value = totalPages
                    _cloudRoomsHasMore.value = 1 < totalPages

                    // 后台下载所有房间头像和成员头像到本地缓存（全量同步时强制刷新）true强制更新false读取缓存
                    downloadRoomAvatars(dataMap, forceRefresh = false)

                    _toastMessage.value = AppLocale.string(
                        R.string.item_adventure_sync_success_detail,
                        totalRooms, result.totalCount, result.mapCount, result.monsterCount,
                        result.itemCount, result.equipCount, result.powerCount, result.roleInfoCount
                    ) + if (totalPages > 1) AppLocale.string(R.string.item_load_more_hint) else ""
                    // 刷新聊天室列表以显示最新数据
                    loadRoomsPaginated(1)
                } else {
                    _toastMessage.value = AppLocale.string(R.string.item_sync_failed_detail, result.error ?: "")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.item_fetch_adventure_error_detail, e.message ?: "")
            } finally {
                _isFetchingCloudAdventureData.value = false
            }
        }
    }

    /**
     * 验证 token 并返回可用的服务器 IP
     */
    private suspend fun verifyTokenAndGetIp(
        client: OkHttpClient,
        gson: Gson,
        jsonMediaType: okhttp3.MediaType,
        authToken: String
    ): String? {
        val verifyUrl = "${ServerConfig.staticServerUrl}/auth/verifyToken"
        val verifyBody = gson.toJson(mapOf("token" to authToken))
        val verifyRequest = Request.Builder()
            .url(verifyUrl)
            .post(verifyBody.toRequestBody(jsonMediaType))
            .build()
        val verifyResponse = client.newCall(verifyRequest).execute()
        if (verifyResponse.isSuccessful) {
            val verifyBodyStr = verifyResponse.body?.string()
            @Suppress("UNCHECKED_CAST")
            val verifyMap = gson.fromJson(verifyBodyStr, Map::class.java) as? Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val verifyData = verifyMap?.get("data") as? Map<String, Any?>
            if (verifyData?.get("success") == "true") {
                return "${ServerConfig.staticServerUrl}/"
            }
        }
        return null
    }

    /**
     * 遍历云端房间数据，将房间头像和成员头像下载到本地 avatars 目录。
     * 下载在后台进行，单个下载失败不阻塞其他下载。
     *
     * @param forceRefresh 为 true 时强制重新下载已缓存的图片，用于清空本地后重新加载的场景
     */
    private suspend fun downloadRoomAvatars(dataMap: Map<String, Any?>, forceRefresh: Boolean = false) {
        @Suppress("UNCHECKED_CAST")
        val rooms = dataMap["rooms"] as? List<Map<String, Any?>>
        if (rooms.isNullOrEmpty()) return

        val app = getApplication<android.app.Application>()
        for (room in rooms) {
            val roomHeadImg = room["roomHeadImg"] as? String
            if (!roomHeadImg.isNullOrBlank()) {
                ImagePathResolver.downloadToLocal(app, roomHeadImg, forceRefresh = forceRefresh)
            }
            @Suppress("UNCHECKED_CAST")
            val members = room["members"] as? List<Map<String, Any?>>
            members?.forEach { member ->
                val memberImg = member["roleHeadImg"] as? String
                if (!memberImg.isNullOrBlank()) {
                    ImagePathResolver.downloadToLocal(app, memberImg, forceRefresh = forceRefresh)
                }
            }
        }
    }
}