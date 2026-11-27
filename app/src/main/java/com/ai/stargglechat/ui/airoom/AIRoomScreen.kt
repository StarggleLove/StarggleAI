package com.ai.stargglechat.ui.airoom

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Refresh

import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import com.ai.stargglechat.ui.common.OfflineBanner
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.sp
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import coil.compose.AsyncImage
import com.ai.stargglechat.data.model.MessageType
import com.ai.stargglechat.data.model.RoomMessage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.ui.aiitem.StarryBackground
import com.ai.stargglechat.ui.chat.AnimatedTypingDots
import com.ai.stargglechat.ui.chat.FastForwardButton
import kotlinx.coroutines.launch

import kotlin.math.roundToInt
/**
 * AIRoom 故事冒险
 * 默认仅支持冒险模式
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class,
    ExperimentalComposeUiApi::class
)
@Composable
fun AIRoomScreen(
    userId: String,
    roomId: String,
    newRoomChat: Boolean = false,
    sceneId: String = "",
    viewModel: AIRoomViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToRoomSettings: () -> Unit = {},
    onNavigateToSceneSettings: () -> Unit = {},
    onNavigateToUserDetail: (userId: String) -> Unit = {}
) {
    val messages by viewModel.messages.collectAsState()
    val members by viewModel.members.collectAsState()
    val isStreaming by viewModel.isStreaming.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val loadingRoleId by viewModel.loadingRoleId.collectAsState()
    val menuExpanded by viewModel.isMenuExpanded.collectAsState()
    val selectedMessageId by viewModel.selectedMessageId.collectAsState()
    val editingMessageId by viewModel.editingMessageId.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val roomName by viewModel.roomName.collectAsState()
    val roomAvatar by viewModel.roomAvatar.collectAsState()
    val userAvatar by viewModel.userAvatar.collectAsState()
    val userName by viewModel.userName.collectAsState()
    val backgroundImageUrl by viewModel.backgroundImageUrl.collectAsState()
    // 移除 isAutoScrollEnabled —— 改为本地自动管理
    val isEyeCareEnabled by viewModel.isEyeCareEnabled.collectAsState()
    val fontSize by viewModel.fontSize.collectAsState()
    val bubbleAlpha by viewModel.bubbleAlpha.collectAsState()
    val isThinkEnabled by viewModel.isThinkEnabled.collectAsState()

    // 建议相关状态
    val suggestions by viewModel.suggestions.collectAsState()
    val showSuggestions by viewModel.showSuggestions.collectAsState()
    val isLoadingSuggestions by viewModel.isLoadingSuggestions.collectAsState()

    // 场景马甲编辑状态
    val showRoleDescEditor by viewModel.showRoleDescEditor.collectAsState()
    val roleDescEditText by viewModel.roleDescEditText.collectAsState()
    val isSavingRoleDesc by viewModel.isSavingRoleDesc.collectAsState()


    // 输入草稿提升到 ViewModel，跳转到其他页面（如用户详情）返回后仍保留
    val inputText by viewModel.inputText.collectAsState()
    val listState = rememberLazyListState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()

    // ===== 对话轮数限制：仅展示最新 5 轮（不删实际数据） =====
    val MAX_DISPLAY_ROUNDS = 5
    var displayStartIndex by remember { mutableIntStateOf(0) }

    // 当前展示的消息子列表：从 displayStartIndex 截取
    val displayedMessages by remember {
        derivedStateOf {
            val start = displayStartIndex
            if (start > 0 && start < messages.size) {
                messages.subList(start, messages.size)
            } else {
                messages
            }
        }
    }

    // 背景图片选择器
    val backgroundPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { viewModel.saveBackgroundImage(it) }
    }

    var showResetConfirmDialog by remember { mutableStateOf(false) }
    var isDrawerOpen by remember { mutableStateOf(false) }
    var isRoleListCollapsed by remember { mutableStateOf(false) }
    var isUIMinimized by remember { mutableStateOf(false) }

    // 扩展菜单状态
    var showExpandMenu by remember { mutableStateOf(false) }

    // 默认冒险模式：背包和事件日志按钮始终可见

    // 输入内容不为空时自动关闭扩展菜单
    LaunchedEffect(inputText.isNotBlank()) {
        if (inputText.isNotBlank()) {
            showExpandMenu = false
        }
    }

    // 编辑状态
    var editText by remember { mutableStateOf("") }
    val selectedMessage = remember(selectedMessageId, messages) {
        messages.find { it.id == selectedMessageId }
    }
    val editingMessage = remember(editingMessageId, messages) {
        messages.find { it.id == editingMessageId }
    }
    val isEditing = editingMessageId != null

    // 长按菜单锚点位置
    var menuAnchorPx by remember { mutableStateOf(Offset.Zero) }

    // 动态测量底部栏高度（与 ChatScreen 相同逻辑）
    var bottomInputHeight by remember { mutableStateOf(0.dp) }

    // ===== 智能自动滑动机制 =====

    // 自动滑动开关：用户在底部时开启，上滑阅读历史时关闭
    var autoScrollEnabled by remember { mutableStateOf(true) }

    // 判断用户是否接近列表底部（最后一个 item 的底部在视口内或接近视口底部）
    // 修复超长气泡（如 4000 字 2 屏高）时误判为"在底部"的问题
    val isNearBottom by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            if (totalItems == 0) true
            else {
                val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()
                val viewportHeight = layoutInfo.viewportSize.height
                // 确保最后一个 item 可见，并且其底部距离视口底部不超过 600px
                lastVisibleItem != null &&
                lastVisibleItem.index >= totalItems - 1 &&
                (lastVisibleItem.offset + lastVisibleItem.size) <= viewportHeight + 600
            }
        }
    }

    // 检测用户手动拖拽 → 立即禁用自动滑动（修复长消息内部滚动不触发 index 变化的问题）
    // 通过追踪程序性滚动标记来区分用户拖拽和代码触发的滚动
    var isProgrammaticScroll by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { isScrolling ->
                if (isScrolling && !isProgrammaticScroll) {
                    autoScrollEnabled = false
                }
            }
    }

    // 用户滑回底部 → 恢复自动滑动
    LaunchedEffect(isNearBottom) {
        if (isNearBottom) {
            autoScrollEnabled = true
        }
    }

    // 滚动到底部的核心逻辑：确保始终对齐到消息底部，而非消息头部
    suspend fun scrollToBottom() {
        val lastItemIndex = displayedMessages.size - 1
        if (lastItemIndex < 0) return
        isProgrammaticScroll = true
        try {
            val layoutInfo = listState.layoutInfo
            val lastVisibleItem = layoutInfo.visibleItemsInfo.find { it.index == lastItemIndex }
            if (lastVisibleItem != null) {
                // 计算需要滚动的偏移量，将 item 底部对齐到视口底部
                val delta = (lastVisibleItem.offset + lastVisibleItem.size) - layoutInfo.viewportSize.height
                if (delta > 0) {
                    listState.scrollBy(delta.toFloat())
                }
            } else {
                // item 尚未可见，先将其顶部对齐到视口顶部
                listState.scrollToItem(lastItemIndex)
                // Yield to let layout settle before reading new positions
                kotlinx.coroutines.yield()
                // 等待布局完成后，再次计算并滚动到底部
                val newLayoutInfo = listState.layoutInfo
                val newItem = newLayoutInfo.visibleItemsInfo.find { it.index == lastItemIndex }
                if (newItem != null) {
                    val delta = (newItem.offset + newItem.size) - newLayoutInfo.viewportSize.height
                    if (delta > 0) {
                        listState.scrollBy(delta.toFloat())
                    }
                }
            }
        } finally {
            isProgrammaticScroll = false
        }
    }

    // 新消息到达时，若自动滑动开启则滚动到底部
    LaunchedEffect(displayedMessages.size) {
        if (autoScrollEnabled && displayedMessages.isNotEmpty()) {
            scrollToBottom()
        }
    }

    // AI 流式回复时，监听最后一条消息内容变化精准滚动（移除 while 轮询释放主线程）
    if (isStreaming) {
        LaunchedEffect(isStreaming, autoScrollEnabled) {
            if (autoScrollEnabled) {
                snapshotFlow { displayedMessages.lastOrNull()?.content }
                    .collect { scrollToBottom() }
            }
        }
    }
    // ===== 智能自动滑动机制结束 =====

    // ===== 流式回复完成时限制展示轮数 =====
    var wasStreaming by remember { mutableStateOf(false) }
    LaunchedEffect(isStreaming, messages.size) {
        if (wasStreaming && !isStreaming && messages.isNotEmpty()) {
            // AI 刚完成回复，统计用户消息轮数
            val userMsgCount = messages.count { it.type == MessageType.USER }
            if (userMsgCount > MAX_DISPLAY_ROUNDS) {
                var count = 0
                for (i in messages.indices.reversed()) {
                    if (messages[i].type == MessageType.USER) {
                        count++
                        if (count == MAX_DISPLAY_ROUNDS) {
                            displayStartIndex = i
                            break
                        }
                    }
                }
            }
        }
        wasStreaming = isStreaming
    }

    // 用户滚动到展示列表顶部时，展开全部历史记录
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to displayStartIndex }
            .collect { (firstVisible, startIndex) ->
                if (firstVisible <= 1 && startIndex > 0) {
                    displayStartIndex = 0
                    autoScrollEnabled = false
                }
            }
    }

    // 用户滚动到顶部时加载更早的历史（每回到顶部只触发一次）
    // 初始为 true，避免进入页面时自动加载一页；用户先向下滚动再回到顶部才触发
    var loadMoreRequestedAtTop by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(listState.firstVisibleItemIndex, isLoading, displayStartIndex)
        }.collect { (firstVisible, loading, startIndex) ->
            if (firstVisible > 2) {
                loadMoreRequestedAtTop = false
            } else if (firstVisible <= 2 && !loading && !loadMoreRequestedAtTop &&
                startIndex == 0 && messages.isNotEmpty()
            ) {
                loadMoreRequestedAtTop = true
                viewModel.loadMoreHistory()
            }
        }
    }
    // ===== 对话轮数限制逻辑结束 =====

    LaunchedEffect(Unit) {
        viewModel.exitEditMode()
        viewModel.hideMessageMenu()
        editText = ""
        viewModel.closeRoleDescEditor()
        viewModel.initialize(userId, roomId, newRoomChat, sceneId)
    }

    // 手势返回：场景马甲编辑打开时优先关闭编辑框
    BackHandler(enabled = showRoleDescEditor) {
        viewModel.closeRoleDescEditor()
    }

    // 手势返回：沉浸模式时优先退出沉浸模式
    BackHandler(enabled = isUIMinimized) {
        isUIMinimized = false
        isRoleListCollapsed = false
    }

    // 手势返回：抽屉打开时先关闭抽屉
    BackHandler(enabled = isDrawerOpen) {
        isDrawerOpen = false
    }

    // 手势返回：编辑浮层打开时先退出编辑
    BackHandler(enabled = isEditing) {
        keyboardController?.hide()
        focusManager.clearFocus()
        viewModel.exitEditMode()
        editText = ""
    }

    // 从其他页面返回时刷新成员列表
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    viewModel.refreshMembers()
                    viewModel.refreshRoomInfo()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 流式时隐藏键盘
    LaunchedEffect(isStreaming) {
        if (isStreaming) {
            keyboardController?.hide()
        }
    }

    // Toast 处理 — 使用 Android Toast 显示提示信息
    val toastContext = LocalContext.current
    LaunchedEffect(toastMessage) {
        toastMessage?.let { msg ->
            android.widget.Toast.makeText(toastContext, msg, android.widget.Toast.LENGTH_SHORT).show()
            viewModel.clearToastMessage()
        }
    }

    // 根布局：渐变背景 + Scaffold 透明
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .imePadding()
    ) {
        // 星空光点背景
        StarryBackground(modifier = Modifier.fillMaxSize())

        OfflineBanner(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .zIndex(10f)
        )

        // 背景图层
        if (!backgroundImageUrl.isNullOrBlank()) {
            AsyncImage(
                model = backgroundImageUrl,
                contentDescription = stringResource(R.string.room_scene_background_desc),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            topBar = {
                val statusBarHeight = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
                val topBarHeight = 56.dp

                AnimatedVisibility(
                    visible = !isUIMinimized,
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()
                ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(topBarHeight + statusBarHeight)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.7f),
                                    Color.Black.copy(alpha = 0.1f)
                                )
                            )
                        )
                ) {
                    TopAppBar(
                        title = {
                            AnimatedVisibility(
                                visible = !isUIMinimized,
                                enter = fadeIn(),
                                exit = fadeOut()
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50.dp))
                                        .background(Color.Black.copy(alpha = 0.5f))
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        AsyncImage(
                                            model = roomAvatar.ifBlank { null },
                                            contentDescription = stringResource(R.string.room_avatar_desc),
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .clickable(onClick = {
                                                    viewModel.exitEditMode()
                                                    editText = ""
                                                    onNavigateToSceneSettings()
                                                }),
                                            contentScale = ContentScale.Crop,
                                            placeholder = painterResource(R.drawable.default_avatar),
                                            error = painterResource(R.drawable.default_avatar),
                                            fallback = painterResource(R.drawable.default_avatar)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(roomName, color = Color.White, fontSize = 16.sp,
                                            fontWeight = FontWeight.Medium)
                                    }
                                }
                            }
                        },
                        navigationIcon = {
                            AnimatedVisibility(
                                visible = !isUIMinimized,
                                enter = fadeIn(),
                                exit = fadeOut()
                            ) {
                                IconButton(onClick = {
                                    keyboardController?.hide()
                                    focusManager.clearFocus()
                                    viewModel.exitEditMode()
                                    editText = ""
                                    onNavigateBack()
                                }) {
                                    Icon(Icons.Default.ArrowBackIosNew, stringResource(R.string.room_back_desc), tint = Color.White)
                                }
                            }
                        },
                        actions = {},
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                    )

                    // 右上角汉堡菜单按钮
                    AnimatedVisibility(
                        visible = !isUIMinimized,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.TopEnd)
                    ) {
                        Box(
                            modifier = Modifier
                                .statusBarsPadding()
                                .padding(top = 10.dp)
                                .height(35.dp)
                                .clip(RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp))
                                .background(Color.Black.copy(alpha = 0.5f))
                                .clickable(
                                    indication = null,
                                    interactionSource = remember { MutableInteractionSource() }
                                ) { isDrawerOpen = true }
                                .padding(start = 16.dp, end = 0.dp, top = 6.dp, bottom = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Outlined.Menu, contentDescription = stringResource(R.string.room_menu_desc), tint = Color.White,
                                modifier = Modifier.size(24.dp))
                        }
                    }
                }
                }
            },
            bottomBar = {
                AnimatedVisibility(
                    visible = !isEditing,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coordinates ->
                                bottomInputHeight = with(density) { coordinates.size.height.toDp() }
                            }
                    ) {
                        // 成员头像滚动条（使用 LazyRow 仅组合可见项，始终包含旁白Mark按钮）
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // 旁白Mark按钮（默认场景角色，roleId=999）
                            // 长按切换沉浸阅读模式（隐藏顶部栏、输入框、角色列表），正常点击触发旁白Mark回复
                            item(key = "narrator") {
                                RoleAvatarItem(
                                    roleId = "999",
                                    roleName = "Mark",
                                    roleHeadImg = null,
                                    isSceneRole = true,
                                    isLoading = loadingRoleId == "999",
                                    enabled = !isStreaming && loadingRoleId != "999",
                                    onClick = {
                                        autoScrollEnabled = true  // 触发回复时恢复自动滑动
                                        viewModel.triggerRoleReply("999", "Mark", null)
                                    },
                                    onLongClick = {
                                        if (!isUIMinimized) {
                                            keyboardController?.hide()
                                            focusManager.clearFocus()
                                        }
                                        isUIMinimized = !isUIMinimized
                                        isRoleListCollapsed = isUIMinimized
                                    }
                                )
                            }

                            // 角色头像组：作为单个 LazyRow item 以支持整体动画进出
                            item(key = "members_group") {
                                AnimatedVisibility(
                                    visible = !isRoleListCollapsed,
                                    enter = slideInHorizontally { -it } + fadeIn(),
                                    exit = slideOutHorizontally { -it } + fadeOut()
                                ) {
                                    if (members.isEmpty() && !isStreaming && messages.isEmpty()) {
                                        // 无房间成员、AI 未回复、无历史记录时显示单人冒险提示
                                        SoloAdventureHint()
                                    } else {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            members.forEachIndexed { index, member ->
                                                key(member.roleId, loadingRoleId == member.roleId) {
                                                    RoleAvatarItem(
                                                        roleId = member.roleId,
                                                        roleName = member.roleName,
                                                        roleHeadImg = member.roleHeadImg,
                                                        isSceneRole = false,
                                                        isLoading = loadingRoleId == member.roleId,
                                                        enabled = !isStreaming && loadingRoleId != member.roleId,
                                                        onClick = {
                                                            autoScrollEnabled = true  // 触发回复时恢复自动滑动
                                                            viewModel.triggerRoleReply(
                                                                member.roleId,
                                                                member.roleName,
                                                                member.roleHeadImg
                                                            )
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    } // end else: members.isNotEmpty()
                                }
                            }
                        }

                        // 输入区域背景板（UI最小化时隐藏）
                        AnimatedVisibility(
                            visible = !isUIMinimized,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Black.copy(alpha = 0.95f),
                                            Color.Black.copy(alpha = 0.85f)
                                        )
                                    )
                                )
                                .navigationBarsPadding()
                        ) {
                            // 输入栏（Box 包裹以叠加提示文字）
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Surface(
                                    shadowElevation = 8.dp,
                                    tonalElevation = 4.dp,
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color.Transparent
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = inputText,
                                            onValueChange = { viewModel.updateInputText(it) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .background(
                                                    Color(0xFF2A2A34),
                                                    shape = RoundedCornerShape(20.dp)
                                                )
                                                .clip(RoundedCornerShape(20.dp))
                                                .onFocusChanged { focusState ->
                                                    if (focusState.isFocused) {
                                                        viewModel.hideSuggestions()
                                                    }
                                                }
                                                .pointerInput(Unit) {
                                                    detectTapGestures {
                                                        viewModel.hideSuggestions()
                                                    }
                                                },
                                            placeholder = { Text(stringResource(R.string.room_input_hint), color = Color.White.copy(alpha = 0.45f)) },
                                            shape = RoundedCornerShape(20.dp),
                                            trailingIcon = {
                                                IconButton(
                                                    onClick = { viewModel.toggleSuggestions() },
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(0xFF818CF8).copy(alpha = 0.18f))
                                                ) {
                                                    Icon(
                                                        Icons.Default.Lightbulb,
                                                        contentDescription = stringResource(R.string.room_suggestions_desc),
                                                        tint = Color(0xFF818CF8),
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                }
                                            },
                                            colors = TextFieldDefaults.colors(
                                                focusedTextColor = Color.White,
                                                unfocusedTextColor = Color.White,
                                                focusedContainerColor = Color.Transparent,
                                                unfocusedContainerColor = Color.Transparent,
                                                focusedIndicatorColor = Color.Transparent,
                                                unfocusedIndicatorColor = Color.Transparent
                                            ),
                                            keyboardOptions = KeyboardOptions.Default.copy(imeAction = ImeAction.Send),
                                            keyboardActions = KeyboardActions(
                                                onSend = {
                                                    if (inputText.isNotBlank() && !isStreaming) {
                                                        autoScrollEnabled = true  // 发送消息时恢复自动滑动
                                                        viewModel.sendMessage(inputText)
                                                        viewModel.clearInputText()
                                                        keyboardController?.hide()
                                                    }
                                                }
                                            )
                                        )

                                        Spacer(modifier = Modifier.width(8.dp))

                                        // 发送/加号/停止按钮（暗黑主题风格）
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF3A3A44))
                                                .clickable(
                                                    indication = null,
                                                    interactionSource = remember { MutableInteractionSource() }
                                                ) {
                                                    when {
                                                        isStreaming -> {
                                                            viewModel.stopReceiving()
                                                        }
                                                        inputText.isNotBlank() -> {
                                                            autoScrollEnabled = true  // 发送消息时恢复自动滑动
                                                            viewModel.sendMessage(inputText)
                                                            viewModel.clearInputText()
                                                            keyboardController?.hide()
                                                        }
                                                        else -> {
                                                            showExpandMenu = !showExpandMenu
                                                        }
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            when {
                                                isStreaming -> {
                                                    // 停止方形
                                                    Box(
                                                        modifier = Modifier
                                                            .size(20.dp)
                                                            .clip(RoundedCornerShape(4.dp))
                                                            .background(Color.White)
                                                    )
                                                }
                                                inputText.isNotBlank() -> {
                                                    Icon(
                                                        Icons.Default.ArrowUpward,
                                                        contentDescription = stringResource(R.string.room_send_desc),
                                                        tint = Color.White,
                                                        modifier = Modifier.size(24.dp)
                                                    )
                                                }
                                                else -> {
                                                    if (showExpandMenu) {
                                                        Icon(
                                                            Icons.Default.Close,
                                                            contentDescription = stringResource(R.string.room_close_desc),
                                                            tint = Color.White,
                                                            modifier = Modifier.size(24.dp)
                                                        )
                                                    } else {
                                                        Icon(
                                                            Icons.Default.Add,
                                                            contentDescription = stringResource(R.string.room_more_desc),
                                                            tint = Color.White,
                                                            modifier = Modifier.size(24.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // "内容由AI生成" 提示文字（叠加，不占布局高度）
                                Text(
                                    text = stringResource(R.string.room_ai_generated_notice),
                                    color = Color.White.copy(alpha = 0.4f),
                                    fontSize = 11.sp,
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .offset(y = 13.dp)
                                )
                            }

                            // 建议面板
                            AnimatedVisibility(
                                visible = showSuggestions,
                                enter = expandVertically(
                                    expandFrom = Alignment.Top,
                                    animationSpec = tween(300)
                                ) + fadeIn(),
                                exit = shrinkVertically(
                                    shrinkTowards = Alignment.Top,
                                    animationSpec = tween(250)
                                ) + fadeOut()
                            ) {
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 0.dp, vertical = 0.dp),
                                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                                    shape = RoundedCornerShape(0.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
                                    )
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        if (isLoadingSuggestions) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(80.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(28.dp),
                                                    strokeWidth = 3.dp
                                                )
                                            }
                                        } else {
                                            if (suggestions.isEmpty()) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(60.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        stringResource(R.string.room_no_suggestions),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        fontSize = 14.sp
                                                    )
                                                }
                                            } else {
                                                Column(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                                ) {
                                                    suggestions.forEach { suggestion ->
                                                        RoomSuggestionItem(
                                                            text = suggestion,
                                                            onClick = {
                                                                if (!isStreaming) {
                                                                    autoScrollEnabled = true  // 使用建议时恢复自动滑动
                                                                    viewModel.sendMessage(suggestion)
                                                                    viewModel.clearInputText()
                                                                    viewModel.hideSuggestions()
                                                                }
                                                            }
                                                        )
                                                    }
                                                }
                                            }

                                            // 换一批按钮
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(top = 4.dp),
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                TextButton(
                                                    onClick = { viewModel.refreshSuggestions() },
                                                    enabled = !isLoadingSuggestions,
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Default.Refresh,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(stringResource(R.string.room_refresh_suggestions), fontSize = 13.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                        } // 输入区域背景板结束
                        } // AnimatedVisibility 结束

                        // 扩展菜单面板（加号按钮弹出，覆盖导航栏）
                        AnimatedVisibility(
                            visible = showExpandMenu && !isUIMinimized,
                            enter = expandVertically(
                                expandFrom = Alignment.Top,
                                animationSpec = tween(250)
                            ) + fadeIn(),
                            exit = shrinkVertically(
                                shrinkTowards = Alignment.Top,
                                animationSpec = tween(200)
                            ) + fadeOut()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Black.copy(alpha = 0.95f),
                                                Color.Black.copy(alpha = 0.85f)
                                            )
                                        )
                                    )
                                    .navigationBarsPadding()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // 背包按钮（冒险模式始终显示）
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color(0xFF2A2A34))
                                                .clickable(
                                                    indication = null,
                                                    interactionSource = remember { MutableInteractionSource() }
                                                ) {
                                                    showExpandMenu = false
                                                    focusManager.clearFocus()
                                                    viewModel.queryBackpack()
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            BackpackIcon(
                                                modifier = Modifier.size(22.dp),
                                                tint = Color(0xFFB0B0C0)
                                            )
                                        }
                                        Text(
                                            text = stringResource(R.string.room_backpack),
                                            color = Color(0xFFB0B0C0),
                                            fontSize = 11.sp
                                        )
                                    }

                                    // 角色信息按钮
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color(0xFF2A2A34))
                                                .clickable(
                                                    indication = null,
                                                    interactionSource = remember { MutableInteractionSource() }
                                                ) {
                                                    showExpandMenu = false
                                                    focusManager.clearFocus()
                                                    viewModel.queryCharacterInfo()
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "👤",
                                                fontSize = 18.sp
                                            )
                                        }
                                        Text(
                                            text = stringResource(R.string.room_character_label),
                                            color = Color(0xFFB0B0C0),
                                            fontSize = 11.sp
                                        )
                                    }

                                    // 事件日志按钮（冒险模式始终显示）
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(Color(0xFF2A2A34))
                                                .clickable(
                                                    indication = null,
                                                    interactionSource = remember { MutableInteractionSource() }
                                                ) {
                                                    showExpandMenu = false
                                                    focusManager.clearFocus()
                                                    viewModel.queryEventLogs()
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "📋",
                                                fontSize = 18.sp
                                            )
                                        }
                                        Text(
                                            text = stringResource(R.string.room_event_label),
                                            color = Color(0xFFB0B0C0),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
            }
        ) { _ ->
            // 内容区域（模仿 ChatScreen 的 LazyColumn 布局）
            val statusBarHeight = if (isUIMinimized) 0.dp else with(density) { WindowInsets.statusBars.getTop(density).toDp() }
            val navigationBarHeight = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
            val topBarHeight = if (isUIMinimized) 0.dp else 56.dp
            val finalBottomHeight = if (bottomInputHeight > 0.dp) bottomInputHeight else 80.dp

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) {
                        focusManager.clearFocus()
                    }
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 0.dp,
                        end = 0.dp,
                        top = statusBarHeight + topBarHeight + 8.dp,
                        bottom = finalBottomHeight + navigationBarHeight + 8.dp
                    )
                ) {
                    items(
                        count = displayedMessages.size,
                        key = { displayedMessages[it].id }
                    ) { index ->
                        val message = displayedMessages[index]
                        key(message.id) {
                            val shouldShowTimeSeparator = remember(message.id, index) {
                                if (message.type == MessageType.USER && index > 0) {
                                    val previousMessage = displayedMessages[index - 1]
                                    val currentTime = parseTimeString(message.timestamp)
                                    val previousTime = parseTimeString(previousMessage.timestamp)
                                    if (currentTime != null && previousTime != null) {
                                        val diff = currentTime.time - previousTime.time
                                        diff > 5 * 60 * 1000
                                    } else false
                                } else false
                            }

                            if (shouldShowTimeSeparator) {
                                TimeSeparator(time = formatTimeForDisplay(message.timestamp))
                            }

                            RoomMessageItem(
                                message = message,
                                fontSize = fontSize,
                                bubbleAlpha = bubbleAlpha,
                                eyeCareEnabled = isEyeCareEnabled,
                                onLongPress = { offset ->
                                    menuAnchorPx = offset
                                    viewModel.showMessageMenu(message.id)
                                },
                                onFastForward = if (message.id == displayedMessages.lastOrNull {
                                        it.type == MessageType.AI && !it.isStreaming && it.roleId != null && !it.isError
                                    }?.id) {
                                    {
                                        autoScrollEnabled = true  // 快进时恢复自动滑动
                                        viewModel.fastForwardMessage(message)
                                    }
                                } else null,
                                onDismissSystemMessage = if (message.type == MessageType.SYSTEM) {
                                    { viewModel.dismissSystemMessage(message.id) }
                                } else null
                            )
                        }
                    }
                }

                // ===== 初始加载指示器（消息为空且正在加载时显示） =====
                if (isLoading && messages.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(36.dp),
                                color = Color(0xFF818CF8),
                                strokeWidth = 3.dp
                            )
                            Text(
                                text = stringResource(R.string.room_building_world),
                                color = Color.White.copy(alpha = 0.6f),
                                fontSize = 14.sp
                            )
                        }
                    }
                }

                // ===== 滚动到底部悬浮按钮 =====
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(
                            end = 16.dp,
                            bottom = finalBottomHeight + navigationBarHeight + 16.dp
                        )
                ) {
                    AnimatedVisibility(
                        visible = !isNearBottom && displayedMessages.isNotEmpty(),
                        enter = fadeIn() + scaleIn(initialScale = 0.6f),
                        exit = fadeOut() + scaleOut(targetScale = 0.6f)
                    ) {
                        FloatingActionButton(
                            onClick = {
                                autoScrollEnabled = true
                                coroutineScope.launch { scrollToBottom() }
                            },
                            modifier = Modifier.size(40.dp),
                            containerColor = Color(0xFF818CF8).copy(alpha = 0.92f),
                            contentColor = Color.White,
                            elevation = FloatingActionButtonDefaults.elevation(
                                defaultElevation = 6.dp,
                                pressedElevation = 8.dp
                            )
                        ) {
                            Icon(
                                Icons.Default.ArrowDownward,
                                contentDescription = stringResource(R.string.room_scroll_to_bottom_desc),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // 长按菜单（ChatScreen 风格：横向布局，编辑在左，撤回在右）
                RoomMessageMenu(
                    expanded = menuExpanded,
                    onDismiss = { viewModel.hideMessageMenu() },
                    anchorPx = menuAnchorPx,
                    selectedMessage = selectedMessage,
                    onEdit = {
                        editText = selectedMessage?.content ?: ""
                        selectedMessageId?.let { viewModel.enterEditMode(it) }
                    },
                    onRecall = {
                        selectedMessage?.roomHistoryId?.let { historyId ->
                            viewModel.revokeMessage(
                                historyId,
                                if (selectedMessage?.type == MessageType.USER) "user" else "ai"
                            )
                        }
                    },
                    density = density
                )

                // 编辑浮层
                AnimatedVisibility(
                    visible = isEditing,
                    enter = slideInVertically(
                        initialOffsetY = { it },
                        animationSpec = tween(300)
                    ) + fadeIn(),
                    exit = slideOutVertically(
                        targetOffsetY = { it },
                        animationSpec = tween(250)
                    ) + fadeOut(),
                    modifier = Modifier.fillMaxSize().align(Alignment.BottomCenter)
                ) {
                    editingMessage?.let { msg ->
                        EditRoomMessageOverlay(
                            message = msg,
                            originalContent = editText,
                            onContentChange = { editText = it },
                            onSave = { newContent ->
                                if (msg.roomHistoryId != null) {
                                    viewModel.editMessage(msg.id, newContent, msg.roomHistoryId)
                                    viewModel.exitEditMode()
                                }
                            },
                            onCancel = {
                                viewModel.exitEditMode()
                                editText = ""
                            }
                        )
                    }
                }

                // 重置确认对话框（ChatScreen 风格）
                if (showResetConfirmDialog) {
                    AlertDialog(
                        onDismissRequest = { showResetConfirmDialog = false },
                        containerColor = Color(0xFF1A1A1A),
                        modifier = Modifier.padding(horizontal = 16.dp),
                        title = {
                            Text(stringResource(R.string.room_reset_dialog_title), color = Color.White, fontSize = 18.sp,
                                fontWeight = FontWeight.Medium)
                        },
                        text = {
                            Text(stringResource(R.string.room_reset_dialog_body),
                                color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                        },
                        dismissButton = null,
                        confirmButton = {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                TextButton(onClick = { showResetConfirmDialog = false }) {
                                    Text(stringResource(R.string.common_cancel), color = Color.White.copy(alpha = 0.8f), fontSize = 24.sp)
                                }
                                TextButton(onClick = {
                                    showResetConfirmDialog = false
                                    viewModel.resetRoom()
                                }) {
                                    Text(stringResource(R.string.room_reset_action), color = Color(0xFF818CF8), fontSize = 24.sp,
                                        fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    )
                }
            }

        }
    }

    // 右侧抽屉菜单（最顶层，在 Scaffold 之外）
    AnimatedVisibility(
        visible = isDrawerOpen,
        enter = slideInHorizontally(
            initialOffsetX = { it },
            animationSpec = tween(300)
        ) + fadeIn(),
        exit = slideOutHorizontally(
            targetOffsetX = { it },
            animationSpec = tween(300)
        ) + fadeOut()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 半透明遮罩
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) {
                        isDrawerOpen = false
                    }
            )

            // 抽屉面板
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.8f)
                    .clip(
                        RoundedCornerShape(
                            topStart = 30.dp,
                            bottomStart = 30.dp
                        )
                    )
            ) {
                // 星空背景
                StarryBackground(
                    modifier = Modifier.fillMaxSize(),
                    dotCount = 50,
                    starColor = Color.White
                )

                // 半透明遮罩层
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF0D0D14).copy(alpha = 0.85f))
                        .padding(horizontal = 16.dp, vertical = 16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .verticalScroll(rememberScrollState())
                    ) {
                        // 用户信息区域
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White.copy(alpha = 0.06f)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        isDrawerOpen = false
                                        viewModel.exitEditMode()
                                          editText = ""
                                          onNavigateToUserDetail(userId)
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AsyncImage(
                                    model = userAvatar.ifBlank { null },
                                    contentDescription = stringResource(R.string.room_user_avatar_desc),
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape),
                                    contentScale = ContentScale.Crop,
                                    placeholder = painterResource(R.drawable.default_avatar),
                                    error = painterResource(R.drawable.default_avatar),
                                    fallback = painterResource(R.drawable.default_avatar)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = userName.ifEmpty { userId },
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color.White,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.Default.ChevronRight,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.6f)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // 功能与开关组
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White.copy(alpha = 0.06f)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                // 聊天室编辑
                                DrawerMenuItemCompact(
                                    text = stringResource(R.string.room_edit_room),
                                    onClick = {
                                        isDrawerOpen = false
                                        viewModel.exitEditMode()
                                          editText = ""
                                          onNavigateToRoomSettings()
                                    },
                                    showDivider = true
                                )
                                // 上传背景图片
                                DrawerMenuItemCompact(
                                    text = stringResource(R.string.room_upload_background),
                                    onClick = {
                                        isDrawerOpen = false
                                        backgroundPickerLauncher.launch("image/*")
                                    },
                                    showDivider = true
                                )
                                // 移除"自动滑动到底部"开关 —— 已改为智能自动管理
                                // 护眼模式开关（原「允许被场景控制」按钮改用途）：打开后 AI 气泡黄底黑字
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.updateEyeCare(!isEyeCareEnabled) }
                                        .padding(horizontal = 14.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.room_eye_care_mode),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White
                                    )
                                    Switch(
                                        checked = isEyeCareEnabled,
                                        onCheckedChange = { viewModel.updateEyeCare(it) },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.White,
                                            checkedTrackColor = Color(0xFF818CF8),
                                            uncheckedThumbColor = Color.White,
                                            uncheckedTrackColor = Color.Gray
                                        )
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp)
                                        .height(1.dp)
                                        .background(Color.White.copy(alpha = 0.08f))
                                )
                                // 深度思考开关
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.toggleThinkMode() }
                                        .padding(horizontal = 14.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.room_deep_thinking),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White
                                    )
                                    Switch(
                                        checked = isThinkEnabled,
                                        onCheckedChange = { viewModel.toggleThinkMode() },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Color.White,
                                            checkedTrackColor = Color(0xFF818CF8),
                                            uncheckedThumbColor = Color.White,
                                            uncheckedTrackColor = Color.Gray
                                        )
                                    )
                                }
                            }
                        }


                        Spacer(modifier = Modifier.height(12.dp))

                        // 显示样式
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White.copy(alpha = 0.06f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 14.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.room_display_style),
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(modifier = Modifier.height(10.dp))

                                // 字体大小
                                Text(
                                    text = stringResource(R.string.room_font_size),
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontSize = 13.sp
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Slider(
                                    value = fontSize.toFloat(),
                                    onValueChange = { viewModel.updateFontSize(it.roundToInt()) },
                                    valueRange = 12f..32f,
                                    steps = 19,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(32.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFF818CF8),
                                        activeTrackColor = Color(0xFF818CF8),
                                        inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                                    ),
                                    thumb = {
                                        Box(
                                            modifier = Modifier
                                                .width(24.dp)
                                                .height(14.dp)
                                                .clip(RoundedCornerShape(7.dp))
                                                .background(Color(0xFF818CF8))
                                        )
                                    },
                                    track = { sliderState ->
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(Color.White.copy(alpha = 0.15f))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxHeight()
                                                    .fillMaxWidth(
                                                        fraction = (sliderState.value - sliderState.valueRange.start) /
                                                                (sliderState.valueRange.endInclusive - sliderState.valueRange.start)
                                                    )
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(Color(0xFF818CF8))
                                            )
                                        }
                                    }
                                )
                                Text(
                                    text = "${fontSize}sp",
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontSize = 13.sp,
                                    modifier = Modifier.align(Alignment.End)
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                // 气泡透明度
                                Text(
                                    text = stringResource(R.string.room_bubble_opacity),
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontSize = 13.sp
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Slider(
                                    value = bubbleAlpha.toFloat(),
                                    onValueChange = { viewModel.updateBubbleAlpha(it.roundToInt()) },
                                    valueRange = 20f..100f,
                                    steps = 15,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(32.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color(0xFF818CF8),
                                        activeTrackColor = Color(0xFF818CF8),
                                        inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                                    ),
                                    thumb = {
                                        Box(
                                            modifier = Modifier
                                                .width(24.dp)
                                                .height(14.dp)
                                                .clip(RoundedCornerShape(7.dp))
                                                .background(Color(0xFF818CF8))
                                        )
                                    },
                                    track = { sliderState ->
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(Color.White.copy(alpha = 0.15f))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxHeight()
                                                    .fillMaxWidth(
                                                        fraction = (sliderState.value - sliderState.valueRange.start) /
                                                                (sliderState.valueRange.endInclusive - sliderState.valueRange.start)
                                                    )
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(Color(0xFF818CF8))
                                            )
                                        }
                                    }
                                )
                                Text(
                                    text = "${bubbleAlpha}%",
                                    color = Color.White.copy(alpha = 0.7f),
                                    fontSize = 13.sp,
                                    modifier = Modifier.align(Alignment.End)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // 底部操作组
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White.copy(alpha = 0.06f)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                DrawerMenuItemCompact(
                                    text = stringResource(R.string.room_set_scene_persona),
                                    onClick = {
                                        isDrawerOpen = false
                                        viewModel.openRoleDescEditor()
                                    },
                                    showDivider = true
                                )
                                DrawerMenuItemCompact(
                                    text = stringResource(R.string.room_reset_dialog_title),
                                    onClick = {
                                        isDrawerOpen = false
                                        showResetConfirmDialog = true
                                    },
                                    showDivider = false,
                                    textColor = Color(0xFF818CF8)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 场景马甲编辑全屏浮层
    if (showRoleDescEditor) {
        RoleDescEditOverlay(
            initialText = roleDescEditText,
            isSaving = isSavingRoleDesc,
            onTextChange = { viewModel.updateRoleDescEditText(it) },
            onSave = { viewModel.saveRoleDesc() },
            onCancel = { viewModel.closeRoleDescEditor() }
        )
    }
}

// ========== 角色头像项（优化版：隔离重组范围） ==========
@Composable
fun RoleAvatarItem(
    roleId: String,
    roleName: String?,
    roleHeadImg: String?,
    isSceneRole: Boolean,
    isLoading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    // 使用 rememberUpdatedState 避免 pointerInput 因只观察 roleId 而捕获到旧的 enabled/回调
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    Box(contentAlignment = Alignment.Center) {
        val avatarModifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .then(
                if (onLongClick != null) {
                    Modifier.pointerInput(roleId) {
                        detectTapGestures(
                            onTap = { if (currentEnabled) currentOnClick() },
                            onLongPress = { if (currentEnabled) currentOnLongClick?.invoke() }
                        )
                    }
                } else {
                    Modifier.clickable(
                        enabled = enabled,
                        indication = null,
                        interactionSource = interactionSource
                    ) { onClick() }
                }
            )

        if (isSceneRole) {
            Image(
                painter = painterResource(R.drawable.scene_role),
                contentDescription = roleName,
                modifier = avatarModifier,
                contentScale = ContentScale.Crop
            )
        } else {
            AsyncImage(
                model = roleHeadImg?.ifBlank { null },
                contentDescription = roleName,
                modifier = avatarModifier,
                contentScale = ContentScale.Crop,
                placeholder = painterResource(R.drawable.default_avatar),
                error = painterResource(R.drawable.default_avatar),
                fallback = painterResource(R.drawable.default_avatar)
            )
        }
        if (isLoading) {
            LightweightLoadingIndicator()
        }
    }
}

// ========== 轻量化加载指示符（Canvas 替代 CircularProgressIndicator） ==========
@Composable
fun LightweightLoadingIndicator() {
    var rotation by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        while (true) {
            rotation = (rotation + 6f) % 360f
            delay(16L)
        }
    }

    Canvas(
        modifier = Modifier
            .size(40.dp)
            .padding(2.dp)
    ) {
        val strokeWidth = 2.dp.toPx()
        val radius = size.minDimension / 2 - strokeWidth

        drawCircle(
            color = Color.White.copy(alpha = 0.3f),
            radius = radius,
            style = androidx.compose.ui.graphics.drawscope.Stroke(strokeWidth)
        )

        drawArc(
            color = Color(0xFF818CF8),
            startAngle = rotation,
            sweepAngle = 90f,
            useCenter = false,
            size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
            topLeft = androidx.compose.ui.geometry.Offset(
                (size.width - radius * 2) / 2,
                (size.height - radius * 2) / 2
            ),
            style = androidx.compose.ui.graphics.drawscope.Stroke(strokeWidth)
        )
    }
}

// ========== 抽屉菜单项（紧凑版，用于分组卡片内部） ==========
@Composable
fun DrawerMenuItemCompact(
    text: String,
    onClick: () -> Unit,
    textColor: Color = Color.White,
    showDivider: Boolean = true,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = text,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = textColor
        )
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.08f))
            )
        }
    }
}

// ========== 简洁线条风格背包图标 ==========
@Composable
fun BackpackIcon(
    modifier: Modifier = Modifier,
    tint: Color = Color.White
) {
    Canvas(modifier = modifier) {
        val strokeWidth = 1.8.dp.toPx()
        val w = size.width
        val h = size.height
        val cr = 3.dp.toPx()  // corner radius

        // 主体包身
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.14f, h * 0.32f),
            size = Size(w * 0.72f, h * 0.6f),
            cornerRadius = CornerRadius(cr, cr),
            style = Stroke(strokeWidth)
        )

        // 包盖
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.2f, h * 0.08f),
            size = Size(w * 0.6f, h * 0.26f),
            cornerRadius = CornerRadius(cr, cr),
            style = Stroke(strokeWidth)
        )

        // 顶部提手（半圆弧）
        drawArc(
            color = tint,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.32f, h * 0.02f),
            size = Size(w * 0.36f, h * 0.14f),
            style = Stroke(strokeWidth)
        )

        // 左背带
        drawLine(
            color = tint,
            start = Offset(w * 0.32f, h * 0.1f),
            end = Offset(w * 0.32f, h * 0.88f),
            strokeWidth = strokeWidth
        )

        // 右背带
        drawLine(
            color = tint,
            start = Offset(w * 0.68f, h * 0.1f),
            end = Offset(w * 0.68f, h * 0.88f),
            strokeWidth = strokeWidth
        )

        // 前袋
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.24f, h * 0.44f),
            size = Size(w * 0.52f, h * 0.34f),
            cornerRadius = CornerRadius(cr, cr),
            style = Stroke(strokeWidth)
        )

        // 前袋拉链横线
        drawLine(
            color = tint,
            start = Offset(w * 0.35f, h * 0.44f),
            end = Offset(w * 0.65f, h * 0.44f),
            strokeWidth = strokeWidth * 0.8f
        )

        // 拉链小坠头
        drawCircle(
            color = tint,
            radius = 1.5.dp.toPx(),
            center = Offset(w * 0.65f, h * 0.44f)
        )
    }
}

// ========== 单人冒险提示 ==========
/**
 * 当房间没有成员时显示，引导用户通过 Mark 旁白开始单人冒险。
 */
@Composable
fun SoloAdventureHint(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xFF818CF8).copy(alpha = 0.12f))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("✨", fontSize = 16.sp)
        Text(
            text = stringResource(R.string.room_solo_adventure_hint),
            color = Color(0xFF818CF8).copy(alpha = 0.85f),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

// ========== 消息项 ==========
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RoomMessageItem(
    message: RoomMessage,
    fontSize: Int = 20,
    bubbleAlpha: Int = 88,
    eyeCareEnabled: Boolean = false,
    onLongPress: (Offset) -> Unit,
    onFastForward: (() -> Unit)? = null,
    onDismissSystemMessage: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val isUser = message.type == MessageType.USER
    val isNarrator = message.roleId == "999" || (message.roleId == null && message.type != MessageType.USER)
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    var componentPositionInWindow by remember { mutableStateOf(Offset.Zero) }
    val keyboardController = LocalSoftwareKeyboardController.current
    // pointerInput 只以 message.id 为 key，因此用 rememberUpdatedState 避免闭包捕获旧 message/回调
    val currentMessage by rememberUpdatedState(message)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentKeyboardController by rememberUpdatedState(keyboardController)

    // 错误消息：居中展示半透明黑色气泡+白色小字
    if (message.isError) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.5f),
                modifier = Modifier.widthIn(max = screenWidth * 0.8f)
            ) {
                Text(
                    text = message.content,
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
        return
    }

    // 系统消息（背包/角色/事件等）：优化卡片，支持长按删除
    if (message.type == MessageType.SYSTEM) {
        SystemMessageCard(
            message = message,
            onDismiss = { onDismissSystemMessage?.invoke() },
            modifier = modifier
        )
        return
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            // 非旁白消息 13dp = 原 LazyColumn 横向 contentPadding 5dp + 行内 8dp，保证与去掉 LazyColumn padding 前视觉一致
            .then(if (isNarrator) Modifier else Modifier.padding(horizontal = 13.dp)),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            val displayContent = remember(message.content, message.roleName) {
                var text = message.content
                // 清洗角色名前缀：去除模型回复中可能残留的 "旁白：" / "角色名：" 等前缀
                // 对齐 RoomAIService.dealOutMsg 和 AdventureAgentService.cleanAdventureReply 的清洗逻辑
                text = text.trimStart()
                for (prefix in listOf("Mark：", "Mark:")) {
                    if (text.startsWith(prefix)) {
                        text = text.removePrefix(prefix).trimStart()
                        break
                    }
                }
                // 如果消息有角色名，也尝试去除角色名前缀
                if (message.roleName != null && message.roleName.isNotBlank()) {
                    val rn = message.roleName
                    val rnTrimmed = rn.replace(" ", "")
                    for (prefix in listOf("$rn：", "$rn:", "${rnTrimmed}：", "${rnTrimmed}:")) {
                        if (text.startsWith(prefix)) {
                            text = text.removePrefix(prefix).trimStart()
                            break
                        }
                    }
                }
                // 引号内容换行（同时处理中文引号 "" 和英文引号 ""），旁白和普通角色均生效
                // 『』换行规则与「」保持一致
                val PUNCT_BEFORE_QUOTE = Regex("。\\s*([「」『』])")
                val CONSECUTIVE_QUOTES = Regex("([」』])\\s*([「『])")

                text = text
                    // 1. 移除所有换行符（包括 \r 和 \n）
                    .replace("\r\n", "\n")
                    .replace("\r", "\n")
                    .replace("\n", "")
//                    // 2. 英文引号标准化为日文引号
//                    .replace("\u201C", "「")
//                    .replace("\u201D", "」")
//                    // 3. 去掉紧跟在句号后的引号前面的句号（及可能的空格/回车）
//                    .replace(PUNCT_BEFORE_QUOTE, "$1")
//                    // 4. 在句号后插入换行（引号内的句号不换行）
//                    .replace("」。", "」")
//                    .replace("』。", "』")
//                    .replace("。『", "『")
//                    .replace("。「", "「")
//                    // 5.其他符号替换
//                    .replace("【", "『")
//                    .replace("】", "』")
//                    .replace("‘", "『")
//                    .replace("’", "』")
                    .replace(Regex("「[^」]*」|『[^』]*』|。")) { match ->   // 引号内的句号不换行
                        if (match.value == "。") "。\n\n" else match.value
                    }
//                    // 5. 清理连续引号间的空白，确保它们也换行
                    .replace(CONSECUTIVE_QUOTES, "$1\n$2")
                    .replace("」、「", "」\n\n「")
                    .replace("』、『", "』\n\n『")
                    .replace("』『", "』\n\n『")
//                    // 6. 引号边界换行（逗号邻近时或已有换行时不重复加）
//                    .replace(Regex("(?<![，,\n])[「『]"), { "\n${it.value}" })   // 「『前有逗号时不换行
                    //.replace(Regex("」(?![，,\n])"), "」\n")    // 」后跟逗号时不换行
                    .trimStart('\n')   // 去除开头多余的换行
                    .trimEnd()     // 去除结尾多余符号
                text
            }
            Column(horizontalAlignment = Alignment.Start) {
                // 角色名称（旁白Mark不显示）
                if (message.roleId != null && message.roleName != null && !isNarrator) {
                    Text(message.roleName, color = Color.Gray, fontSize = 12.sp,
                        modifier = Modifier.padding(start = 44.dp, bottom = 2.dp))
                }
                Row(verticalAlignment = Alignment.Top) {
                    if (!isNarrator) {
                        AsyncImage(
                            model = message.roleHeadImg?.ifBlank { null },
                            contentDescription = null,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape),
                            contentScale = ContentScale.Crop,
                            placeholder = painterResource(R.drawable.default_avatar),
                            error = painterResource(R.drawable.default_avatar),
                            fallback = painterResource(R.drawable.default_avatar)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 16.dp, topEnd = 16.dp,
                            bottomStart = 4.dp, bottomEnd = 16.dp
                        ),
                        color = if (eyeCareEnabled) Color(0xFFF9CC7E) else Color.Black.copy(alpha = bubbleAlpha / 100f),
                        modifier = if (isNarrator) {
                            Modifier.fillMaxWidth()
                        } else {
                            Modifier.widthIn(max = screenWidth * 0.88f)
                        }
                            .onGloballyPositioned { coordinates ->
                                componentPositionInWindow = coordinates.positionInWindow()
                            }
                            .pointerInput(message.id) {
                                detectTapGestures(
                                    onTap = { currentKeyboardController?.hide() },
                                    onLongPress = { localOffset ->
                                        val absoluteOffset = Offset(
                                            componentPositionInWindow.x + localOffset.x,
                                            componentPositionInWindow.y + localOffset.y
                                        )
                                        // 没有 roomHistoryId 的消息（如流式占位/未落库）不弹编辑/撤回菜单
                                        if (!currentMessage.roomHistoryId.isNullOrBlank()) {
                                            currentOnLongPress(absoluteOffset)
                                        }
                                    }
                                )
                            }
                    ) {
                        Column {
                            Column(modifier = Modifier.padding(12.dp)) {
                                // 已移除富文本样式（引号白色、括号斜体），正文统一灰白色，流式过程与最终视觉一致
                                // 护眼模式下黄底黑字，与用户气泡一致
                                if (message.isStreaming) {
                                    if (displayContent.isBlank()) {
                                        AnimatedTypingDots(dotColor = if (eyeCareEnabled) Color.Black else Color.White)
                                    } else {
                                        Text(
                                            text = displayContent,
                                            color = if (eyeCareEnabled) Color.Black else MessageTextColor,
                                            fontSize = fontSize.sp,
                                            lineHeight = (fontSize * 1.6).sp
                                        )
                                    }
                                } else {
                                    Text(
                                        text = if (displayContent.isBlank()) stringResource(R.string.room_message_load_failed) else displayContent,
                                        color = if (eyeCareEnabled) Color.Black else MessageTextColor,
                                        fontSize = fontSize.sp,
                                        lineHeight = (fontSize * 1.6).sp
                                    )
                                }
                            }
                            // 底部白色分割线，紧贴气泡底部边缘，区分黑色气泡与黑色背景（护眼模式黄底无需分割线）
                            if (!eyeCareEnabled) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(1.dp)
                                        .background(Color.White.copy(alpha = 0.25f))
                                )
                            }
                        }
                    }
                }
                // 快进按钮（仅最后一条非流式AI消息，有roleId时显示）
                if (onFastForward != null && message.roleId != null && !message.isStreaming && !message.isError) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 44.dp)
                    ) {
                        FastForwardButton(onClick = onFastForward)
                    }
                }
            }
        } else {
            // 用户消息（绿色调，圆角优化）
            Surface(
                shape = RoundedCornerShape(
                    topStart = 16.dp, topEnd = 16.dp,
                    bottomStart = 16.dp, bottomEnd = 4.dp
                ),
                color = Color(0xFFF9CC7E),
                modifier = Modifier
                    .widthIn(max = screenWidth * 0.7f)
                    .onGloballyPositioned { coordinates ->
                        componentPositionInWindow = coordinates.positionInWindow()
                    }
                    .pointerInput(message.id) {
                        detectTapGestures(
                            onTap = { currentKeyboardController?.hide() },
                            onLongPress = { localOffset ->
                                val absoluteOffset = Offset(
                                    componentPositionInWindow.x + localOffset.x,
                                    componentPositionInWindow.y + localOffset.y
                                )
                                if (!currentMessage.roomHistoryId.isNullOrBlank()) {
                                    currentOnLongPress(absoluteOffset)
                                }
                            }
                        )
                    }
            ) {
                Text(
                    text = message.content,
                    modifier = Modifier.padding(12.dp),
                    color = Color.Black,
                    fontSize = 18.sp
                )
            }
        }
    }
}

// ========== 系统消息卡片（背包/角色/事件） ==========
/**
 * 优化后的系统消息卡片，用于展示背包、角色信息、事件日志等。
 * 带彩色头部标识和分段内容渲染，支持长按/点击关闭按钮删除（仅 UI 移除，不删实际数据）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SystemMessageCard(
    message: RoomMessage,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val maxCardHeight = screenHeight * 0.45f  // 卡片最高不超过屏幕 45%
    val scrollState = rememberScrollState()
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    // 根据 roleId 确定卡片风格
    val cardStyle = remember(message.roleId) {
        when (message.roleId) {
            "system_backpack" -> SystemCardStyle(
                icon = "🎒", title = AppLocale.string(R.string.room_backpack),
                accentColor = Color(0xFF6BCF7A),
                bgColor = Color(0xFF16281A)
            )
            "system_character" -> SystemCardStyle(
                icon = "👤", title = AppLocale.string(R.string.room_character_label),
                accentColor = Color(0xFF818CF8),
                bgColor = Color(0xFF14162E)
            )
            "system_event_log" -> SystemCardStyle(
                icon = "📋", title = AppLocale.string(R.string.room_event_label),
                accentColor = Color(0xFFD4A574),
                bgColor = Color(0xFF281E14)
            )
            else -> SystemCardStyle(
                icon = "📄", title = AppLocale.string(R.string.room_system_label),
                accentColor = Color(0xFF888888),
                bgColor = Color(0xFF1A1A2E)
            )
        }
    }

    // 解析内容：跳过标题行和分隔线，提取正文
    val bodyLines = remember(message.content) {
        val lines = message.content.lines()
        if (lines.size >= 3 && lines.getOrNull(1)?.all { it in setOf('━', '─', '—') } == true) {
            // 标准格式：第1行标题、第2行分隔线、后续正文
            lines.drop(2).filter { it.isNotBlank() }
        } else {
            // 非标准格式或短内容：整体作为正文
            lines.filter { it.isNotBlank() }
        }
    }

    // 事件卡片：解析每条记录，按类型分组用于分页展示
    val isEventCard = message.roleId == "system_event_log"
    val eventSections = remember(bodyLines, isEventCard) {
        if (!isEventCard) emptyMap()
        else parseEventSections(bodyLines)
    }
    // 按预定义顺序排列分页标签
    val eventSectionKeys = remember(eventSections) {
        val predefinedOrder = EVENT_TYPE_LABELS.keys.toList()
        eventSections.keys.sortedBy { key ->
            val idx = predefinedOrder.indexOf(key)
            if (idx >= 0) idx else Int.MAX_VALUE
        }
    }
    var selectedEventTab by remember(isEventCard, eventSectionKeys) {
        mutableIntStateOf(if (eventSectionKeys.isNotEmpty()) 0 else -1)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = cardStyle.bgColor.copy(alpha = 0.94f)),
            elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
            modifier = Modifier
                .widthIn(max = screenWidth * 0.94f)
                .heightIn(max = maxCardHeight)
                .pointerInput(message.id) {
                    detectTapGestures(
                        onLongPress = { currentOnDismiss() }
                    )
                }
        ) {
            Column {
                // ── 头部栏（固定） ──
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cardStyle.accentColor.copy(alpha = 0.12f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(cardStyle.icon, fontSize = 16.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            cardStyle.title,
                            color = cardStyle.accentColor,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                    }
                    // 关闭按钮
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() }
                            ) { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = stringResource(R.string.room_close_desc),
                            tint = Color.White.copy(alpha = 0.5f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                // ── 事件分页标签栏（固定，不随内容滚动） ──
                if (isEventCard && eventSectionKeys.isNotEmpty()) {
                    EventTabRow(
                        tabs = eventSectionKeys,
                        selectedIndex = selectedEventTab,
                        accentColor = cardStyle.accentColor,
                        onTabSelected = { selectedEventTab = it }
                    )
                }

                // ── 内容区域（溢出时滚动，内容少时自然收缩） ──
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isEventCard && eventSectionKeys.isNotEmpty() && selectedEventTab >= 0) {
                        val sectionKey = eventSectionKeys[selectedEventTab]
                        val filteredLines = eventSections[sectionKey] ?: emptyList()
                        if (filteredLines.isEmpty()) {
                            SystemContentLine(line = stringResource(R.string.room_no_records))
                        } else {
                            filteredLines.forEach { line ->
                                SystemContentLine(line = line)
                            }
                        }
                    } else {
                        bodyLines.forEach { line ->
                            SystemContentLine(line = line)
                        }
                    }
                }

                // ── 底部关闭提示（固定） ──
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White.copy(alpha = 0.03f))
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(R.string.room_close_hint),
                        color = Color.White.copy(alpha = 0.25f),
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}

/**
 * 系统消息卡片的内容行渲染：自动识别 emoji 前缀和缩进层级。
 */
@Composable
private fun SystemContentLine(
    line: String
) {
    val trimmed = line.trimStart()
    val indentLevel = line.length - trimmed.length

    // 提取行首 emoji 图标（如有）
    val displayLine = remember(trimmed) {
        // 保留原始文本，格式由 AnnotatedString 处理
        trimmed
    }

    Row(
        modifier = Modifier.padding(start = (indentLevel * 2).dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = displayLine,
            color = Color(0xFFCCCCDD),
            fontSize = 14.sp,
            lineHeight = 21.sp
        )
    }
}

/** 系统消息卡片的风格配置 */
private data class SystemCardStyle(
    val icon: String,
    val title: String,
    val accentColor: Color,
    val bgColor: Color
)

// ========== 事件分页解析 & 标签栏 ==========

/**
 * 事件类型 → 中文标签映射（解析用协议表，非文案表）。
 * 生产侧 queryEventLogs 已按 locale 走 roomvm_task_label_* 资源，本表只保留中文——
 * parseEventSections 靠它把 DB 里落库的标签文本反查回 typeKey。中文标签行匹配失败时
 * 走 `?: label` 兜底（产线与解析同会话同 locale，分组仍正确）。
 * 勿把本表本地化：改掉中文即断 DB 正文反查；新增事件类型须两侧同步。
 */
private val EVENT_TYPE_LABELS = mapOf(
    "npc_interaction" to "🤝 NPC交互",
    "event" to "⚡ 事件",
    "location_change" to "📍 位置变化",
    "item_change" to "🎒 物品变动",
    "revelation" to "💡 信息揭示"
)

/**
 * 将事件日志的内容行按类型分组。
 * 行格式: "1. [🤝 NPC交互] xxx ——角色名"
 */
private fun parseEventSections(lines: List<String>): Map<String, List<String>> {
    val sections = linkedMapOf<String, MutableList<String>>()
    val typePattern = Regex("""^\d+\.\s*\[([^]]+)]\s*(.*)$""")
    for (line in lines) {
        val match = typePattern.find(line)
        if (match != null) {
            val label = match.groupValues[1].trim()
            // 反向查找 typeKey
            val typeKey = EVENT_TYPE_LABELS.entries.firstOrNull { it.value == label }?.key ?: label
            sections.getOrPut(typeKey) { mutableListOf() }.add(line)
        } else {
            // 无类型标记的行归入"其他"
            sections.getOrPut("other") { mutableListOf() }.add(line)
        }
    }
    return sections.mapValues { (_, lines) -> lines.toList() }
}

/**
 * 事件分页标签栏。
 * 横向排列所有类型标签，选中项高亮为 accentColor。
 */
@Composable
private fun EventTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    accentColor: Color,
    onTabSelected: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        tabs.forEachIndexed { index, tabKey ->
            val label = EVENT_TYPE_LABELS[tabKey] ?: tabKey
            val isSelected = index == selectedIndex
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (isSelected) accentColor.copy(alpha = 0.2f)
                        else Color.White.copy(alpha = 0.05f)
                    )
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { onTabSelected(index) }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = label,
                    color = if (isSelected) accentColor else Color.White.copy(alpha = 0.55f),
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
    }
}

// ========== 编辑浮层（ChatScreen 风格） ==========
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun EditRoomMessageOverlay(
    message: RoomMessage,
    originalContent: String,
    onContentChange: (String) -> Unit,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        delay(350)
        try {
            focusRequester.requestFocus()
            keyboardController?.show()
        } catch (_: Exception) {}
    }

    // 仅在浮层打开（或切换到另一条消息编辑）时滚动到底部一次，便于编辑长消息末尾。
    // 关键：不要监听 originalContent.length —— 每次增删字符都会把视口强制滚到底部，
    // 导致"删减/增加内容时光标突然跳到编辑框底部"的问题。
    LaunchedEffect(message.id) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) {
                focusManager.clearFocus()
                onCancel()
            }
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.8f)
                .imePadding()
                .navigationBarsPadding()
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) {},
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            shadowElevation = 16.dp,
            tonalElevation = 8.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
            ) {
                // 拖动条
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f))
                    )
                }

                // 标题栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(stringResource(R.string.common_cancel), fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(stringResource(R.string.room_edit_message), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface)
                    TextButton(onClick = { onSave(originalContent) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(stringResource(R.string.room_save), fontSize = 16.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary)
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                // 输入区域
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    BasicTextField(
                        value = originalContent,
                        onValueChange = onContentChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester),
                        textStyle = TextStyle(
                            fontSize = 16.sp,
                            lineHeight = 24.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { innerTextField -> innerTextField() }
                    )
                }

                // 字数统计
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Text(
                        text = stringResource(R.string.common_char_count, originalContent.length),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

// ========== 时间分隔符 ==========
@Composable
fun TimeSeparator(
    time: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.padding(horizontal = 16.dp)
        ) {
            Text(
                text = time,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )
        }
    }
}

// ========== 辅助函数 ==========
private fun parseTimeString(timeString: String?): Date? {
    if (timeString.isNullOrBlank()) return null
    return try {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).parse(timeString)
    } catch (e: Exception) {
        null
    }
}

private fun formatTimeForDisplay(timeString: String?): String {
    if (timeString.isNullOrBlank()) return ""
    return try {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).parse(timeString)
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(date ?: Date())
    } catch (e: Exception) {
        ""
    }
}

// 消息正文默认文字颜色（灰白色），流式与最终一致
private val MessageTextColor = Color(0xFFCCCCCC)

// ========== 消息长按菜单（ChatScreen 横向风格） ==========
@Composable
fun RoomMessageMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    anchorPx: Offset,
    selectedMessage: RoomMessage?,
    onEdit: () -> Unit,
    onRecall: () -> Unit,
    density: Density
) {
    if (!expanded || selectedMessage == null) return

    val offsetX = (anchorPx.x + with(density) { 10.dp.toPx() }).roundToInt()
    val offsetY = (anchorPx.y + with(density) { 10.dp.toPx() }).roundToInt()

    Popup(
        alignment = Alignment.TopStart,
        offset = IntOffset(offsetX, offsetY),
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        Surface(
            modifier = Modifier
                .width(160.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black.copy(alpha = 0.95f)),
            color = Color.Transparent,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = {
                        onEdit()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.common_edit),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                VerticalDivider(
                    color = Color.White.copy(alpha = 0.3f),
                    thickness = 1.dp,
                    modifier = Modifier.height(24.dp)
                )

                TextButton(
                    onClick = {
                        onRecall()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.room_recall),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
fun VerticalDivider(
    color: Color,
    thickness: Dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(thickness)
            .background(color)
    )
}

/**
 * 房间建议项组件
 */
@Composable
fun RoomSuggestionItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface,
        onClick = onClick
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp
        )
    }
}

// ========== 场景马甲全屏编辑浮层 ==========
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun RoleDescEditOverlay(
    initialText: String,
    isSaving: Boolean,
    onTextChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var text by remember(initialText) { mutableStateOf(initialText) }

    LaunchedEffect(Unit) {
        delay(350)
        try {
            focusRequester.requestFocus()
            keyboardController?.show()
        } catch (_: Exception) {}
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) {
                focusManager.clearFocus()
            }
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .imePadding()
                .navigationBarsPadding()
        ) {
            // 顶部栏（状态栏下方）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onCancel,
                    enabled = !isSaving
                ) {
                    Text(stringResource(R.string.common_cancel), color = Color.White.copy(alpha = 0.8f), fontSize = 16.sp)
                }
                Text(
                    stringResource(R.string.room_set_scene_persona),
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = {
                        onTextChange(text)
                        onSave()
                    },
                    enabled = !isSaving
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color(0xFF818CF8),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(stringResource(R.string.room_save), color = Color(0xFF818CF8), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.15f))

            // 提示文字
            Text(
                text = stringResource(R.string.room_persona_editor_hint),
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
            )

            // 编辑区
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 20.dp)
                    .focusRequester(focusRequester),
                textStyle = TextStyle(
                    fontSize = 16.sp,
                    lineHeight = 26.sp,
                    color = Color.White
                ),
                cursorBrush = SolidColor(Color(0xFF818CF8)),
                decorationBox = { innerTextField ->
                    Box {
                        if (text.isEmpty()) {
                            Text(
                                text = stringResource(R.string.room_persona_placeholder),
                                color = Color.White.copy(alpha = 0.3f),
                                fontSize = 16.sp
                            )
                        }
                        innerTextField()
                    }
                }
            )

            // 底部字数统计
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = stringResource(R.string.common_char_count, text.length),
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.4f)
                )
            }
        }
    }
}