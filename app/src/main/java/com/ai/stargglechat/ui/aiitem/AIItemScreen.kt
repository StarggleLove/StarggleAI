@file:OptIn(ExperimentalMaterial3Api::class)

package com.ai.stargglechat.ui.aiitem

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import kotlinx.coroutines.launch

/**
 * AIItem 主界面：探索/消息/我的/个人中心等标签页
 */
@Composable
fun AIItemScreen(
    viewModel: AIItemViewModel,
    onNavigateToChat: (userId: String, roleId: String, sceneId: String?, newChat: Boolean) -> Unit,
    onNavigateToUserSettings: (userId: String) -> Unit,
    onNavigateToEditRole: (roleId: String, userId: String) -> Unit,
    onNavigateToCreateRole: () -> Unit = {},     // 新增：跳转创建角色
    onNavigateToCreateRoom: () -> Unit = {},     // 新增：跳转创建群聊
    onNavigateToRoom: (userId: String, roomId: String, newRoomChat: Boolean, sceneId: String?) -> Unit = { _, _, _, _ -> },
    onNavigateToEditRoom: (userId: String, roomId: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val colors = rememberThemeColors()
    val focusManager = LocalFocusManager.current

    val currentTab by viewModel.currentTab.collectAsState()
    val rooms by viewModel.rooms.collectAsState()
    val roles by viewModel.roles.collectAsState()
    val exploreSubTab by viewModel.exploreSubTab.collectAsState()
    val activeFilters by viewModel.activeFilters.collectAsState()
    val myItemsData by viewModel.myItemsData.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()

    val isLoggedIn by viewModel.isLoggedIn.collectAsState()
    val userId by viewModel.userId.collectAsState()
    val showAuthDialog by viewModel.showAuthDialog.collectAsState()
    val authCodeCountdown by viewModel.codeCountdown.collectAsState()
    val showLogoutDialog by viewModel.showLogoutDialog.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val registrationSuccess by viewModel.registrationSuccess.collectAsState()
    val isFetchingCloudRooms by viewModel.isFetchingCloudRooms.collectAsState() // 云端聊天室获取状态
    val isFetchingCloudRoles by viewModel.isFetchingCloudRoles.collectAsState() // 云端角色获取状态
    val isFetchingCloudAdventureData by viewModel.isFetchingCloudAdventureData.collectAsState() // 冒险全量数据同步状态
    val personalSubTab by viewModel.personalSubTab.collectAsState()
    val selectedAdventureTag by viewModel.selectedAdventureTag.collectAsState()

    // 故事冒险列表：失败状态与本地分页状态
    val roomsLoadFailed by viewModel.roomsLoadFailed.collectAsState()
    val localRoomsHasMore by viewModel.localRoomsHasMore.collectAsState()
    val isLoadingMoreLocalRooms by viewModel.isLoadingMoreLocalRooms.collectAsState()
    // 经典推荐（角色）分页状态
    val localRolesHasMore by viewModel.localRolesHasMore.collectAsState()
    val isLoadingMoreLocalRoles by viewModel.isLoadingMoreLocalRoles.collectAsState()

    val context = LocalContext.current
    val registerClosedMsg = stringResource(R.string.auth_register_closed)

    val scope = rememberCoroutineScope() // 用于异步创建场景

    val deleteSceneResult by viewModel.deleteSceneResult.collectAsState()
    LaunchedEffect(deleteSceneResult) {
        deleteSceneResult?.let {
            if (it != "success") {
                Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            } else {
                // 成功时 ViewModel 已自动重新加载数据，可以不弹 Toast 或弹一个“已删除”
                Toast.makeText(context, AppLocale.string(R.string.common_deleted), Toast.LENGTH_SHORT).show()
            }
            viewModel.clearDeleteSceneResult()
        }
    }

    // 切换标签或探索子标签时初始化数据（role 按经典推荐/故事冒险分流）
    LaunchedEffect(currentTab, exploreSubTab) {
        viewModel.initializeTabData(currentTab)
    }

    var showCreateMenu by remember { mutableStateOf(false) }
    // 控制认证对话框的登录/注册模式
    var authIsLogin by remember { mutableStateOf(true) }

    // ========= 批量删除相关状态 =========
    var isBatchMode by remember { mutableStateOf(false) }
    val selectedItems = remember { mutableStateListOf<com.ai.stargglechat.data.model.MyItemCard>() }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    // 退出登录时重置创建菜单与批量选择状态
    LaunchedEffect(isLoggedIn) {
        if (!isLoggedIn) {
            showCreateMenu = false
            isBatchMode = false
            selectedItems.clear()
        }
    }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    // 监听注册成功，自动切换到登录界面
    LaunchedEffect(registrationSuccess) {
        if (registrationSuccess) {
            authIsLogin = true
            viewModel.clearRegistrationSuccess()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            // 点击空白区域收起键盘
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) {
                focusManager.clearFocus()
            }
            .background(
                Brush.verticalGradient(
                    colors = listOf(colors.backgroundStart, colors.backgroundEnd)
                )
            )
    ) {
        // 星空光点背景
        StarryBackground(
            modifier = Modifier.fillMaxSize(),
            dotCount = 80,
            starColor = colors.onBackground
        )

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            topBar = {
                if (currentTab == "message" && isBatchMode) {
                    // 批量选择模式下的顶部栏
                    TopAppBar(
                        title = { /* 留空 */ },
                        navigationIcon = {
                            TextButton(
                                onClick = {
                                    isBatchMode = false
                                    selectedItems.clear()
                                }
                            ) {
                                Text(
                                    stringResource(R.string.common_cancel),
                                    color = colors.onBackground,
                                    fontSize = 16.sp
                                )
                            }
                        },
                        actions = {
                            TextButton(
                                onClick = {
                                    if (selectedItems.isNotEmpty()) {
                                        showBatchDeleteConfirm = true
                                    } else {
                                        Toast.makeText(context, AppLocale.string(R.string.item_select_at_least_one), Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Text(
                                    stringResource(R.string.common_delete),
                                    color = Color(0xFFFF6B6B),
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                    )
                } else {
                    // 普通顶部栏
                    TopAppBar(
                        title = {
                            if (currentTab == "role") {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(colors.surface.copy(alpha = 0.5f))
                                        .padding(2.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(
                                                if (exploreSubTab == "recommend") colors.accent
                                                else Color.Transparent
                                            )
                                            .clickable { viewModel.setExploreSubTab("recommend") }
                                            .padding(horizontal = 16.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            stringResource(R.string.item_tab_recommend),
                                            fontWeight = FontWeight.Bold,
                                            color = if (exploreSubTab == "recommend")
                                                Color.White
                                            else
                                                colors.onBackground.copy(alpha = 0.7f),
                                            fontSize = 15.sp
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(
                                                if (exploreSubTab == "adventure") colors.accent
                                                else Color.Transparent
                                            )
                                            .clickable { viewModel.setExploreSubTab("adventure") }
                                            .padding(horizontal = 16.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            stringResource(R.string.item_tab_adventure),
                                            fontWeight = FontWeight.Bold,
                                            color = if (exploreSubTab == "adventure")
                                                Color.White
                                            else
                                                colors.onBackground.copy(alpha = 0.7f),
                                            fontSize = 15.sp
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    stringResource(R.string.nav_message),
                                    fontWeight = FontWeight.Bold,
                                    color = colors.onBackground,
                                    fontSize = 20.sp
                                )
                            }
                        },
                        actions = {
                            // 探索页显示云端刷新按钮（按子标签指向角色或房间）
                            if (currentTab == "role") {
                                val isFetching = if (exploreSubTab == "adventure") {
                                    isFetchingCloudAdventureData || isFetchingCloudRooms
                                } else {
                                    isFetchingCloudRoles
                                }
                                val refresh: () -> Unit = if (exploreSubTab == "adventure") {
                                    { viewModel.clearLocalAndReloadRooms() }
                                } else {
                                    { viewModel.clearLocalAndReloadRoles() }
                                }
                                val refreshDesc = if (exploreSubTab == "adventure") {
                                    stringResource(R.string.item_refresh_rooms_desc)
                                } else {
                                    stringResource(R.string.item_refresh_roles_desc)
                                }
                                if (isFetching) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .padding(12.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            color = colors.accent,
                                            strokeWidth = 2.dp
                                        )
                                    }
                                } else {
                                    IconButton(
                                        onClick = {
                                            // 云会话：清空本地公共缓存并重新拉取；访客：只重载本地数据
                                            if (viewModel.isCloudSession()) {
                                                refresh()
                                            } else if (exploreSubTab == "adventure") {
                                                viewModel.loadRoomsPaginated(1)
                                            } else {
                                                viewModel.loadRolesPaginated(1)
                                            }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Default.Refresh,
                                            contentDescription = refreshDesc,
                                            tint = colors.onBackground
                                        )
                                    }
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            titleContentColor = colors.onBackground
                        )
                    )
                }
            },
            bottomBar = {
                Column {
                    // 导航栏顶部分割线
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.5.dp)
                            .background(colors.onSurface.copy(alpha = 0.15f))
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surface.copy(alpha = 0.85f))
                            .padding(vertical = 8.dp)
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                    BottomNavItem(
                        icon = { Icon(Icons.Default.Search, contentDescription = stringResource(R.string.nav_explore), modifier = Modifier.size(36.dp)) },
                        label = "",
                        selected = currentTab == "role",
                        colors = colors,
                        onClick = { viewModel.switchTab("role") }
                    )
                    BottomNavItem(
                        icon = { Icon(Icons.Default.ChatBubble, contentDescription = stringResource(R.string.nav_message), modifier = Modifier.size(36.dp)) },
                        label = "",
                        selected = currentTab == "message",
                        colors = colors,
                        onClick = {
                            viewModel.switchTab("message")
                        }
                    )
                    BottomNavItem(
                        icon = {
                            Icon(
                                imageVector = if (showCreateMenu) Icons.Default.Close else Icons.Default.AutoAwesome,
                                contentDescription = stringResource(R.string.nav_create)
                            )
                        },
                        label = "",
                        selected = false,
                        colors = colors,
                        onClick = {
                            showCreateMenu = !showCreateMenu
                        }
                    )
                    BottomNavItem(
                        icon = { Icon(Icons.Default.Person, contentDescription = stringResource(R.string.nav_personal), modifier = Modifier.size(36.dp)) },
                        label = "",
                        selected = currentTab == "personal",
                        colors = colors,
                        onClick = {
                            viewModel.switchTab("personal")
                        }
                    )
                    BottomNavItem(
                        icon = { Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.nav_settings), modifier = Modifier.size(36.dp)) },
                        label = "",
                        selected = false,
                        colors = colors,
                        onClick = {
                            onNavigateToUserSettings(userId)
                        }
                    )
                    }
                }
            }
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                when (currentTab) {
                    "role" -> if (exploreSubTab == "adventure") {
                        Box(modifier = Modifier.fillMaxSize()) {
                        RoomExploreScreen(
                            rooms = rooms,
                            isLoading = isLoading,
                            searchQuery = searchQuery,
                            onSearchChange = { viewModel.updateSearchQuery(it) },
                            onSearch = { viewModel.performSearch() },
                            onRoomClick = { room ->
                                scope.launch {
                                    val sceneId = viewModel.findOrCreateRoomScene(userId, room.roomId)
                                    if (sceneId != null) {
                                        onNavigateToRoom(userId, room.roomId, false, sceneId)
                                    }
                                }
                            },
                            colors = colors,
                            selectedTag = selectedAdventureTag,
                            onTagClick = { viewModel.setAdventureTag(it) },
                            showTagBar = true,
                            hasMore = localRoomsHasMore,
                            isLoadingMore = isLoadingMoreLocalRooms,
                            onLoadMore = { viewModel.loadMoreRooms() }
                        )
                        // 加载失败：可点击重试（置于列表上方，不再被主背景遮挡）
                        if (roomsLoadFailed && rooms.isEmpty() && !isLoading &&
                            !isFetchingCloudRooms && !isFetchingCloudAdventureData
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(colors.backgroundStart, colors.backgroundEnd)
                                        )
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(stringResource(R.string.item_load_failed_check_network), color = colors.onSurface)
                                Spacer(modifier = Modifier.height(8.dp))
                                TextButton(onClick = { viewModel.loadRoomsPaginated(1) }) {
                                    Text(stringResource(R.string.item_retry), color = colors.accent)
                                }
                            }
                        }
                        // 本地为空、云端同步进行中：显示同步状态
                        if (rooms.isEmpty() && !isLoading &&
                            (isFetchingCloudRooms || isFetchingCloudAdventureData)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(colors.backgroundStart, colors.backgroundEnd)
                                        )
                                    ),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                CircularProgressIndicator(color = colors.accent)
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(stringResource(R.string.item_syncing_cloud), color = colors.onSurface)
                            }
                        }
                    }
                    } else {
                        RoleExploreScreen(
                            roles = roles,
                            isLoading = isLoading,
                            searchQuery = searchQuery,
                            activeFilters = activeFilters,
                            onSearchChange = { viewModel.updateSearchQuery(it) },
                            onSearch = { viewModel.performSearch() },
                            onFilterToggle = { viewModel.toggleFilterTag(it) },
                            onRoleClick = { role ->
                                scope.launch {
                                    val sceneId = viewModel.findOrCreateScene(userId, role.roleId)
                                    if (sceneId != null) {
                                        onNavigateToChat(userId, role.roleId, sceneId, false)
                                    }
                                }
                            },
                            colors = colors,
                            hasMore = localRolesHasMore,
                            isLoadingMore = isLoadingMoreLocalRoles,
                            onLoadMore = { viewModel.loadMoreRoles() }
                        )
                    }
                    "room" -> RoomExploreScreen(
                        rooms = rooms,
                        isLoading = isLoading,
                        searchQuery = searchQuery,
                        onSearchChange = { viewModel.updateSearchQuery(it) },
                        onSearch = { viewModel.performSearch() },
                        onRoomClick = { room ->
                            scope.launch {
                                val sceneId = viewModel.findOrCreateRoomScene(userId, room.roomId)
                                if (sceneId != null) {
                                    onNavigateToRoom(userId, room.roomId, false, sceneId)
                                }
                            }
                        },
                        colors = colors,
                        hasMore = localRoomsHasMore,
                        isLoadingMore = isLoadingMoreLocalRooms,
                        onLoadMore = { viewModel.loadMoreRooms() }
                    )
                    "message" -> {
                        // 本地身份恒存在，消息页对访客同样开放
                        MyChatsScreen(
                            myItemsData = myItemsData,
                            isLoading = isLoading,
                            onItemClick = { item ->
                                if (item.type == "role" && item.roleId != null) {
                                    onNavigateToChat(userId, item.roleId, item.sceneId, false)
                                } else if (item.type == "room" && item.roomId != null) {
                                    onNavigateToRoom(userId, item.roomId, false, item.sceneId)
                                }
                            },
                            userId = userId,
                            onDeleteScene = { sceneId, roleId, userIdParam ->
                                viewModel.deleteScene(sceneId, userIdParam, roleId)
                            },
                            onDeleteRoomScene = { sceneId, roomId, userIdParam ->
                                viewModel.deleteRoomScene(sceneId, userIdParam, roomId)
                            },
                            // 批量删除参数
                            isBatchMode = isBatchMode,
                            selectedItems = selectedItems,
                            onEnterBatchMode = { isBatchMode = true },
                            onSelectionChange = { item, isSelected ->
                                if (isSelected) selectedItems.add(item) else selectedItems.remove(item)
                            },
                            colors = colors
                        )
                    }
                    "personal" -> {
                        // 本地身份恒存在，"我的"页对访客同样开放
                        PersonalItemsScreen(
                            myItemsData = myItemsData,
                            isLoading = isLoading,
                            onItemClick = { item ->
                                if (item.type == "role" && item.roleId != null) {
                                    onNavigateToEditRole(item.roleId!!, userId)
                                } else if (item.type == "room" && item.roomId != null) {
                                    scope.launch {
                                        val sceneId = viewModel.findOrCreateRoomScene(userId, item.roomId)
                                        if (sceneId != null) {
                                            onNavigateToRoom(userId, item.roomId, false, sceneId)
                                        }
                                    }
                                }
                            },
                            onNavigateToEditRole = onNavigateToEditRole,
                            onNavigateToEditRoom = onNavigateToEditRoom,
                            onNavigateToRoom = onNavigateToRoom,
                            userId = userId,
                            colors = colors,
                            onDeleteRole = { roleId, userIdParam ->
                                viewModel.deleteMyRole(roleId, userIdParam)
                            },
                            onDeleteRoom = { roomId, userIdParam ->
                                viewModel.deleteMyRoom(roomId, userIdParam)
                            },
                            personalSubTab = personalSubTab,
                            onPersonalSubTabChange = { viewModel.setPersonalSubTab(it) }
                        )
                    }
                    else -> {}
                }
            }
        }

        // 创建面板 - 贴近底部菜单
        AnimatedVisibility(
            visible = showCreateMenu,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 80.dp),
            enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it })
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 创建角色
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .shadow(
                            elevation = 16.dp,
                            shape = RoundedCornerShape(20.dp),
                            ambientColor = colors.accent.copy(alpha = 0.18f),
                            spotColor = colors.accent.copy(alpha = 0.25f)
                        )
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    colors.accent.copy(alpha = 0.20f),
                                    colors.surface.copy(alpha = 0.92f),
                                    colors.surface.copy(alpha = 0.92f)
                                )
                            )
                        )
                        .border(1.dp, colors.accent.copy(alpha = 0.40f), RoundedCornerShape(20.dp))
                        .clickable {
                            showCreateMenu = false
                            onNavigateToCreateRole()
                        }
                        .padding(vertical = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.PersonAdd,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.nav_create_role),
                            color = colors.onBackground,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                // 创建群聊
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .shadow(
                            elevation = 16.dp,
                            shape = RoundedCornerShape(20.dp),
                            ambientColor = colors.success.copy(alpha = 0.16f),
                            spotColor = colors.success.copy(alpha = 0.22f)
                        )
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    colors.success.copy(alpha = 0.18f),
                                    colors.surface.copy(alpha = 0.92f),
                                    colors.surface.copy(alpha = 0.92f)
                                )
                            )
                        )
                        .border(1.dp, colors.success.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                        .clickable {
                            showCreateMenu = false
                            onNavigateToCreateRoom()
                        }
                        .padding(vertical = 20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.GroupAdd,
                            contentDescription = null,
                            tint = colors.success,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.nav_create_story),
                            color = colors.onBackground,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // 登录/注册对话框（改为受控模式）
        if (showAuthDialog) {
            AuthDialog(
                isLogin = authIsLogin,
                codeCountdown = authCodeCountdown,
                onToggleMode = {
                    if (authIsLogin) {
                        // 注册通道关闭：不切换到注册页，仅提示
                        Toast.makeText(context, registerClosedMsg, Toast.LENGTH_SHORT).show()
                    } else {
                        authIsLogin = true
                    }
                },
                onLogin = { email, password -> viewModel.login(email, password) },
                onRegister = { email, password, nickname, confirmPassword, verificationCode ->
                    viewModel.register(email, password, nickname, confirmPassword, verificationCode)
                },
                onSendVerificationCode = { email -> viewModel.sendVerificationCode(email) },
                onDismiss = { viewModel.hideAuthDialog() },
                colors = colors
            )
        }

        // 退出登录确认框
        if (showLogoutDialog) {
            AlertDialog(
                onDismissRequest = { viewModel.dismissLogoutDialog() },
                title = { Text(stringResource(R.string.item_logout_confirm_title), color = colors.onBackground) },
                text = { Text(stringResource(R.string.item_logout_confirm_body), color = colors.onBackground) },
                confirmButton = {
                    TextButton(onClick = { viewModel.logout() }) {
                        Text(stringResource(R.string.common_confirm), color = colors.accent)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissLogoutDialog() }) {
                        Text(stringResource(R.string.common_cancel), color = colors.onBackground)
                    }
                },
                containerColor = colors.surface
            )
        }

        // 批量删除确认对话框（样式参考 MyChatsScreen 单个删除对话框）
        if (showBatchDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showBatchDeleteConfirm = false },
                containerColor = colors.surface,
                shape = RoundedCornerShape(20.dp),
                tonalElevation = 8.dp,
                title = {
                    Text(
                        stringResource(R.string.common_confirm_delete_title),
                        color = colors.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    )
                },
                text = {
                    Text(
                        stringResource(R.string.chats_batch_delete_confirm),
                        color = colors.onSurface,
                        fontSize = 15.sp
                    )
                },
                confirmButton = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = { showBatchDeleteConfirm = false },
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.3f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = colors.onBackground
                            )
                        ) {
                            Text(stringResource(R.string.common_cancel), fontSize = 16.sp)
                        }
                        Button(
                            onClick = {
                                showBatchDeleteConfirm = false
                                if (selectedItems.isNotEmpty()) {
                                    viewModel.batchDeleteScenes(selectedItems.toList(), userId)
                                    selectedItems.clear()
                                    isBatchMode = false
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.error.copy(alpha = 0.15f),
                                contentColor = colors.error
                            )
                        ) {
                            Text(stringResource(R.string.common_delete), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun BottomNavItem(
    icon: @Composable () -> Unit,
    label: String,
    selected: Boolean,
    colors: ThemeColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val iconColor = if (selected) Color.White else Color.White.copy(alpha = 0.4f) // 选中白，未选中灰白
    Column(
        modifier = modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides iconColor) {
            icon()
        }
        if (label.isNotEmpty()) {
            Text(
                text = label,
                color = if (selected) colors.accent else colors.onSurface.copy(alpha = 0.6f),
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
            )
        }
    }
}