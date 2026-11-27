// ChatScreen.kt 单人角色聊天
package com.ai.stargglechat.ui.chat

import android.util.Log
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.zIndex
import com.ai.stargglechat.ui.common.OfflineBanner
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import coil.compose.AsyncImage
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.model.ChatMessage
import com.ai.stargglechat.ui.aiitem.StarryBackground
import com.ai.stargglechat.data.model.MessageType
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import kotlin.time.Duration.Companion.milliseconds
import java.util.Locale
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import formatAIResponseText
import kotlinx.coroutines.flow.debounce
import androidx.compose.ui.window.Popup
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer

private fun stepToWordCount(step: Float): Float {
    return if (step <= 50f) {
        step * 10f
    } else {
        500f + (step - 50f) * 50f
    }
}

private fun wordCountToStep(words: Int): Float {
    return if (words <= 500) {
        words / 10f
    } else {
        50f + (words - 500) / 50f
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    userId: String,
    roleId: String,
    serverIp: String,
    viewModel: ChatViewModel, // 外部传入的 ViewModel，由 MainActivity 创建并设置回调
    initialSceneId: String? = null,
    newChat: Boolean = false,
    onNavigateToWeb: () -> Unit = {},
    onNavigateToAIList: (userId: String, roleId: String, sceneId: String?) -> Unit,
    onNavigateToUserDetail: (userId: String, roleId: String) -> Unit = { _, _ -> },
    onNavigateBack: () -> Unit = {},
    onNavigateToEditRole: (roleId: String, userId: String) -> Unit = { _, _ -> }, // 新增
    onNavigateToCreateScene: (roleId: String, sceneId: String, userId: String) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    // 直接使用传入的 viewModel，不再重新创建
    val messages by viewModel.messages.collectAsState()
    val roleName by viewModel.roleName.collectAsState()
    val userAvatar by viewModel.userAvatar.collectAsState()
    val userName by viewModel.userName.collectAsState()   // 新增
    val aiAvatar by viewModel.aiAvatar.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isStreaming by viewModel.isStreaming.collectAsState()
    val isThinkEnabled by viewModel.isThinkEnabled.collectAsState()
    val backgroundImageUrl by viewModel.backgroundImageUrl.collectAsState() // 背景图 URL
    val roleReplyLength by viewModel.roleReplyLength.collectAsState() // 角色回复长度建议

    val menuExpanded by viewModel.isMenuExpanded.collectAsState()
    val selectedMessageId by viewModel.selectedMessageId.collectAsState()
    val editingMessageId by viewModel.editingMessageId.collectAsState()

    // 建议相关状态
    val suggestions by viewModel.suggestions.collectAsState()
    val showSuggestions by viewModel.showSuggestions.collectAsState()
    val isLoadingSuggestions by viewModel.isLoadingSuggestions.collectAsState()

    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val coroutineScope = rememberCoroutineScope()  // 用于启动协程
    val context = LocalContext.current  // 用于 TTS

    var editText by remember { mutableStateOf("") }
    val selectedMessage = remember(selectedMessageId, messages) {
        messages.find { it.id == selectedMessageId }
    }

    // 右侧抽屉菜单状态
    var isDrawerOpen by remember { mutableStateOf(false) }

    // 重置记忆确认对话框
    var showResetConfirmDialog by remember { mutableStateOf(false) }

    // 编辑面板是否正在显示（用于动画联动）
    val isEditing = editingMessageId != null

    // 当前编辑的消息对象
    val editingMessage = remember(editingMessageId, messages) {
        messages.find { it.id == editingMessageId }
    }

    // 用于动态测量底部输入栏高度的状态
    val density = LocalDensity.current
    var bottomInputHeight by remember { mutableStateOf(0.dp) }

    // 标记是否正在加载历史（用于控制位置恢复）
    var isLoadingHistory by remember { mutableStateOf(false) }

    // 场景ID
    val sceneId by viewModel.sceneId.collectAsState()

    // ===== 智能自动滑动机制（参考 AIRoomScreen） =====

    // 自动滑动开关：用户在底部时开启，上滑阅读历史时关闭
    var autoScrollEnabled by remember { mutableStateOf(true) }

    // 判断用户是否接近列表底部（reverseLayout 下底部为索引 0，最后 2 条消息内可见即视为"在底部"）
    val isNearBottom by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            if (totalItems == 0) true
            else {
                val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()
                lastVisibleItem != null && lastVisibleItem.index <= 1
            }
        }
    }

    // 检测用户上滑手势 → 禁用自动滑动
    // reverseLayout 下 firstVisibleItemIndex 增大 = 向上滚动查看历史
    LaunchedEffect(listState) {
        var prevFirstIndex = listState.firstVisibleItemIndex
        snapshotFlow { listState.firstVisibleItemIndex }
            .collect { currentFirstIndex ->
                if (currentFirstIndex > prevFirstIndex) {
                    autoScrollEnabled = false
                }
                prevFirstIndex = currentFirstIndex
            }
    }

    // 用户滑回底部 → 恢复自动滑动
    LaunchedEffect(isNearBottom) {
        if (isNearBottom) {
            autoScrollEnabled = true
        }
    }

    // 新消息到达时，若自动滑动开启则滚动到底部
    LaunchedEffect(messages.size) {
        if (autoScrollEnabled && messages.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    // AI 流式回复时持续滚动到底部（节流 100ms）
    if (isStreaming) {
        LaunchedEffect(autoScrollEnabled) {
            if (autoScrollEnabled) {
                while (true) {
                    if (messages.isNotEmpty()) {
                        listState.scrollToItem(0)
                    }
                    delay(100)
                }
            }
        }
    }
    // ===== 智能自动滑动机制结束 =====

    // ==================== 修改点1：初始化时隐藏编辑框 ====================
    LaunchedEffect(Unit) {
        viewModel.exitEditMode()  // 确保进入界面时编辑框一定隐藏
        viewModel.initialize(
            userId = userId,
            roleId = roleId,
            serverIp = serverIp,
            sceneId = initialSceneId,
            newChat = newChat
        )
        // 确保历史加载后滚动到底部（开场白在最下方）
        delay(300)
        if (messages.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    // ==================== 修改点2：包装所有导航回调，跳转前隐藏编辑框 ====================
    val safeNavigateToWeb = {
        viewModel.exitEditMode()
        onNavigateToWeb()
    }
    val safeNavigateToAIList = { uid: String, rid: String, sid: String? ->
        viewModel.exitEditMode()
        onNavigateToAIList(uid, rid, sid)
    }
    val safeNavigateToUserDetail = { uid: String, rid: String ->
        viewModel.exitEditMode()
        onNavigateToUserDetail(uid, rid)
    }
    val safeNavigateBack = {
        viewModel.exitEditMode()
        onNavigateBack()
    }

    val safeNavigateToEditRole = {
        viewModel.exitEditMode()
        onNavigateToEditRole(roleId, userId)
    }
    val safeNavigateToCreateScene = { rid: String, sid: String, uid: String ->
        viewModel.exitEditMode()
        onNavigateToCreateScene(rid, sid, uid)
    }
    //检查是否停留在应用界面
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    // 从其他页面返回时，刷新角色信息（解决头像更新后不显示的问题）
                    viewModel.refreshRoleInfo()
                }
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    viewModel.stopTTS()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopTTS()
            // 离开界面时停掉在途回复，避免旧流继续写库/污染下一个会话
            viewModel.stopReceiving()
            // 收回编辑框
            viewModel.exitEditMode()
        }
    }

    // 监听流式状态：重回/发送开始时主动隐藏键盘
    LaunchedEffect(isStreaming) {
        if (isStreaming) {
            keyboardController?.hide()
        }
        // 注意：isStreaming 变为 false 时不做任何事，避免键盘意外弹出
    }

    // 加载更多历史（反向布局：向上滑动到顶部触发加载，即 firstVisibleItemIndex 接近最后一项）
    LaunchedEffect(Unit) {
        snapshotFlow {
            val firstVisible = listState.firstVisibleItemIndex
            val firstOffset = listState.firstVisibleItemScrollOffset
            val totalSize = messages.size
            val loading = isLoading
            // 反向布局下，顶部是最大索引
            val atTop = firstVisible + (if (firstOffset > 0) 1 else 0) >= totalSize - 1
            Log.d("ChatScroll", "firstVisible=$firstVisible, firstOffset=$firstOffset, total=$totalSize, atTop=$atTop, loading=$loading")
            Triple(atTop, totalSize, loading)
        }
            .distinctUntilChanged()
            .debounce(300.milliseconds)
            .collect { (atTop, _, loading) ->
                if (atTop && !loading) {
                    // 记录当前第一个可见项的信息，用于加载完成后恢复位置
                    val index = listState.firstVisibleItemIndex
                    val offset = listState.firstVisibleItemScrollOffset
                    isLoadingHistory = true  // 标记开始加载历史
                    viewModel.loadMoreHistory()
                }
            }
    }

    // 历史加载后保持滚动位置
    var previousMessageCount by remember { mutableStateOf(messages.size) }
    var previousFirstVisibleIndex by remember { mutableStateOf(0) }
    var previousFirstVisibleOffset by remember { mutableStateOf(0) }

    LaunchedEffect(messages.size) {
        val newCount = messages.size
        if (isLoadingHistory && previousMessageCount > 0 && newCount > previousMessageCount) {
            // 消息数量增加，且是加载历史所致
            val added = newCount - previousMessageCount
            // 恢复位置：之前看到的第一个item索引应该增加added，因为前面插入了历史
            val targetIndex = previousFirstVisibleIndex + added
            listState.scrollToItem(targetIndex, previousFirstVisibleOffset)
            isLoadingHistory = false  // 恢复完成，清除标记
        }
        // 更新记录（无论是否加载历史）
        previousMessageCount = newCount
        previousFirstVisibleIndex = listState.firstVisibleItemIndex
        previousFirstVisibleOffset = listState.firstVisibleItemScrollOffset
    }

    // 停止TTS播放
    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopTTS()
        }
    }



    // ---------- 长按菜单锚点坐标（像素）----------
    var menuAnchorPx by remember { mutableStateOf(Offset.Zero) }

    // 根布局：背景图 + Scaffold 内容
    Box(
        modifier = modifier.fillMaxSize().background(
            Brush.verticalGradient(
                colors = listOf(Color(0xFF1C1C22), Color(0xFF0A0A10))
            )
        )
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

        // 背景图层：如果有背景图 URL 则显示，否则保持透明（Scaffold 默认背景色）
        if (!backgroundImageUrl.isNullOrBlank()) {
            AsyncImage(
                model = backgroundImageUrl,
                contentDescription = stringResource(R.string.chat_cd_role_background),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
                // placeholder = painterResource(R.drawable.default_avatar), // 可选占位图
                // error = painterResource(R.drawable.default_avatar)
            )
        }

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent, // 关键：让 Scaffold 背景透明，露出背景图
            topBar = {
                val density = LocalDensity.current
                val statusBarHeight = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
                val topBarHeight = 56.dp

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
                            // 原有标题内容（头像 + 角色名）
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50.dp))
                                    .background(Color.Black.copy(alpha = 0.5f))
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    // 收集场景ID状态
                                    val sceneId by viewModel.sceneId.collectAsState()
                                    AsyncImage(
                                        model = aiAvatar,
                                        contentDescription = stringResource(R.string.chat_cd_role_avatar),
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .clickable(
                                                enabled = sceneId != null,              // 只有 sceneId 就绪才允许点击
                                                onClick = {
                                                    safeNavigateToAIList(userId, roleId, sceneId!!)  // 使用安全版回调
                                                }
                                            ),
                                        placeholder = painterResource(R.drawable.default_avatar),
                                        error = painterResource(R.drawable.default_avatar),
                                        fallback = painterResource(R.drawable.default_avatar)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = roleName.ifEmpty { stringResource(R.string.chat_title_fallback) },
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = safeNavigateBack) {  // 使用安全版返回
                                Icon(
                                    Icons.Default.ArrowBackIosNew,
                                    contentDescription = stringResource(R.string.chat_cd_back),
                                    tint = Color.White
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                    )

                    // 右上角菜单按钮
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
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
                        Icon(Icons.Outlined.Menu, contentDescription = stringResource(R.string.chat_cd_menu), tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
            },
            bottomBar = {
                // 编辑模式时隐藏底部输入栏，否则显示正常输入区域
                AnimatedVisibility(
                    visible = !isEditing,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    // 底部整体列布局：输入区域 + 建议面板，增加磨砂背景
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = 0.7f),
                                        Color.Black.copy(alpha = 0.1f)
                                    )
                                )
                            )
                            .navigationBarsPadding()
                            .onGloballyPositioned { coordinates ->
                                bottomInputHeight = with(density) { coordinates.size.height.toDp() }
                            }

                    ) {
                        // 输入区域：输入框 + 发送按钮（Box 包裹以叠加提示文字）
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
                                // 输入框，灯泡按钮作为trailingIcon嵌入内部右侧
                                OutlinedTextField(
                                    value = inputText,
                                    onValueChange = { inputText = it },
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
                                        }.pointerInput(Unit) {
                                            detectTapGestures {
                                                viewModel.hideSuggestions()
                                            }
                                        },
                                    placeholder = { Text(stringResource(R.string.chat_input_hint), color = Color.White.copy(alpha = 0.45f)) },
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
                                                contentDescription = stringResource(R.string.chat_cd_suggestions),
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
                                        focusedIndicatorColor = MaterialTheme.colorScheme.primary,
                                        unfocusedIndicatorColor = Color.Gray
                                    ),
                                    keyboardOptions = KeyboardOptions.Default.copy(
                                        imeAction = ImeAction.Send
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onSend = {
                                            if (inputText.isNotBlank() && !isStreaming) {
                                                viewModel.sendMessage(inputText)
                                                inputText = ""
                                                keyboardController?.hide()
                                                autoScrollEnabled = true
                                            }
                                        }
                                    )
                                )

                                Spacer(modifier = Modifier.width(8.dp))

                                // 发送/停止按钮
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF3A3A44))
                                        .clickable(
                                            indication = null,
                                            interactionSource = remember { MutableInteractionSource() }
                                        ) {
                                            if (isStreaming) {
                                                viewModel.stopReceiving()
                                            } else {
                                                if (inputText.isNotBlank()) {
                                                    viewModel.sendMessage(inputText)
                                                    inputText = ""
                                                    keyboardController?.hide()
                                                    autoScrollEnabled = true
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isStreaming) {
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color.White)
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.ArrowUpward,
                                            contentDescription = stringResource(R.string.chat_cd_send),
                                            tint = Color.White,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // "内容由AI生成" 提示文字（叠加，不占布局高度）
                        Text(
                            text = stringResource(R.string.chat_ai_generated_notice),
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
                                                    stringResource(R.string.chat_no_suggestions),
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
                                                    SuggestionItem(
                                                        text = suggestion,
                                                        onClick = {
                                                            if (!isStreaming) {
                                                                viewModel.sendMessage(suggestion)
                                                                inputText = ""
                                                                viewModel.hideSuggestions()
                                                                autoScrollEnabled = true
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
                                                Text(stringResource(R.string.chat_suggestions_refresh), fontSize = 13.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
            }
        ) { _ ->
            val statusBarHeight = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
            val navigationBarHeight = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
            val topBarHeight = 56.dp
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
                // ==================== 修改点3：点击列表非编辑区域隐藏编辑框 ====================
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (isEditing) Modifier.clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() }
                            ) {
                                viewModel.exitEditMode()
                            }
                            else Modifier
                        ),
                    reverseLayout = true,
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        end = 8.dp,
                        top = statusBarHeight + topBarHeight + 8.dp,
                        bottom = bottomInputHeight + navigationBarHeight + 8.dp
                    )
                ) {
                    // 预计算最后一条 AI 消息 ID，避免每条消息都遍历列表
                    val lastAiMessageId = messages.lastOrNull { it.type == MessageType.AI }?.id
                    items(
                        count = messages.size,
                        key = { messages[messages.size - 1 - it].id },
                        contentType = { "message" }
                    ) { index ->
                        val originalIndex = messages.size - 1 - index
                        val message = messages[originalIndex]

                        val shouldShowTimeSeparator = remember(message.id, originalIndex) {
                            if (message.type == MessageType.USER && originalIndex > 0) {
                                val previousMessage = messages[originalIndex - 1]
                                val currentTime = parseTimeString(message.timestamp)
                                val previousTime = parseTimeString(previousMessage.timestamp)

                                if (currentTime != null && previousTime != null) {
                                    val diff = currentTime.time - previousTime.time
                                    diff > 5 * 60 * 1000
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        }

                        if (shouldShowTimeSeparator) {
                            TimeSeparator(time = formatTimeForDisplay(message.timestamp))
                        }

                        MessageItem(
                            message = message,
                            userAvatar = userAvatar,
                            aiAvatar = aiAvatar,
                            isLastAiMessage = message.id == lastAiMessageId,
                            onLongPress = { msgId, offset ->
                                menuAnchorPx = offset
                                viewModel.showMessageMenu(msgId)
                            },
                            onEnterEdit = { msg ->
                                editText = msg.content
                                viewModel.enterEditMode(msg.id)
                            },
                            onPlayTTS = { msgId, content ->
                                if (TTSPlayer.getCurrentPlayingMessageId() == msgId) {
                                    viewModel.stopTTS()
                                } else {
                                    viewModel.synthesizeAndPlay(context, msgId, content)
                                }
                            },
                            onRegenerate = { msg ->
                                viewModel.regenerateMessage(msg.historyId ?: "")
                            },
                            onSwitchVariant = { msg, newIndex ->
                                viewModel.switchVariant(msg, newIndex)
                            }
                        )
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
                        visible = !isNearBottom && messages.isNotEmpty(),
                        enter = fadeIn() + scaleIn(initialScale = 0.6f),
                        exit = fadeOut() + scaleOut(targetScale = 0.6f)
                    ) {
                        FloatingActionButton(
                            onClick = {
                                autoScrollEnabled = true
                                coroutineScope.launch {
                                    if (messages.isNotEmpty()) {
                                        listState.scrollToItem(0)
                                    }
                                }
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
                                contentDescription = stringResource(R.string.chat_cd_scroll_to_bottom),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // 消息长按菜单 - 优化位置和样式
                ChatScreenMenu(
                    expanded = menuExpanded,
                    onDismiss = { viewModel.hideMessageMenu() },
                    anchorPx = menuAnchorPx,
                    selectedMessage = selectedMessage,
                    onEdit = {
                        editText = selectedMessage?.content ?: ""
                        viewModel.enterEditMode(selectedMessageId!!)
                    },
                    onRecall = {
                        viewModel.recallMessage(
                            selectedMessage!!.id,
                            selectedMessage.historyId,
                            if (selectedMessage.type == MessageType.USER) "user" else "system"
                        )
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
                    modifier = Modifier
                        .fillMaxSize()
                        .align(Alignment.BottomCenter)
                ) {
                    EditMessageOverlay(
                        message = editingMessage,
                        originalContent = editText,
                        onContentChange = { editText = it },
                        onSave = { msg, newContent ->
                            if (msg.historyId.isNullOrBlank() && msg.type == MessageType.USER) {
                                viewModel.showToast(AppLocale.string(R.string.chat_edit_missing_history_id))
                                return@EditMessageOverlay
                            }
                            viewModel.editMessage(
                                msg.id,
                                newContent,
                                msg.historyId,
                                if (msg.type == MessageType.USER) "user" else "system"
                            )
                            viewModel.exitEditMode()
                            editText = ""
                        },
                        onCancel = {
                            viewModel.exitEditMode()
                            editText = ""
                        }
                    )
                }

                // 建议面板遮罩层
                if (showSuggestions) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Transparent)
                            .clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() }
                            ) {
                                viewModel.hideSuggestions()
                                focusManager.clearFocus()
                            }
                    )
                }
            }
        }
        // 重置对话确认对话框
        if (showResetConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showResetConfirmDialog = false },
                containerColor = Color(0xFF1A1A1A),
                modifier = Modifier.padding(horizontal = 16.dp),
                title = {
                    Text(
                        stringResource(R.string.chat_reset_conversation),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                },
                text = {
                    Text(
                        stringResource(R.string.chat_reset_conversation_confirm),
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 14.sp
                    )
                },
                dismissButton = null,
                confirmButton = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(
                            onClick = { showResetConfirmDialog = false },
                            modifier = Modifier,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                stringResource(R.string.common_cancel),
                                color = Color.White.copy(alpha = 0.8f),
                                fontSize = 24.sp
                            )
                        }

                        TextButton(
                            onClick = {
                                showResetConfirmDialog = false
                                viewModel.clearMemory()
                            },
                            modifier = Modifier,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(
                                stringResource(R.string.chat_reset),
                                color = Color(0xFF818CF8),
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            )
        }
        // 右侧抽屉覆盖层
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

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .fillMaxHeight()
                        .fillMaxWidth(0.8f)
                        .clip(
                            RoundedCornerShape(
                                topStart = 30.dp,
                                bottomStart = 30.dp,
                                topEnd = 0.dp,
                                bottomEnd = 0.dp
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
                                            safeNavigateToUserDetail(userId, roleId)
                                        }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AsyncImage(
                                        model = userAvatar,
                                        contentDescription = stringResource(R.string.chat_cd_user_avatar),
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape),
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
                                        contentDescription = stringResource(R.string.chat_cd_view_details),
                                        tint = Color.White.copy(alpha = 0.6f)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // 开关设置组：深度思考
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.06f)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { viewModel.toggleThinkMode() }
                                            .padding(horizontal = 14.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = stringResource(R.string.chat_deep_thinking),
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

                            // 功能操作组
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.06f)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    if (viewModel.isCurrentUserRoleOwner.collectAsState().value) {
                                        DrawerMenuItemCompact(
                                            text = stringResource(R.string.chat_role_edit),
                                            onClick = {
                                                isDrawerOpen = false
                                                safeNavigateToEditRole()
                                            },
                                            showDivider = true
                                        )
                                    }
                                    DrawerMenuItemCompact(
                                        text = stringResource(R.string.chat_clone_scene),
                                        onClick = {
                                            isDrawerOpen = false
                                            coroutineScope.launch {
                                                val newSceneId = viewModel.initNewScene(userId, roleId)
                                                if (newSceneId != null) {
                                                    safeNavigateToCreateScene(roleId, newSceneId, userId)
                                                }
                                            }
                                        },
                                        showDivider = true
                                    )
                                    DrawerMenuItemCompact(
                                        text = stringResource(R.string.chat_upload_background),
                                        onClick = {
                                            isDrawerOpen = false
                                            viewModel.selectBackgroundImage()
                                        },
                                        showDivider = true
                                    )
                                    DrawerMenuItemCompact(
                                        text = stringResource(R.string.chat_export_character_card),
                                        onClick = {
                                            isDrawerOpen = false
                                            viewModel.exportCharacterCard()
                                        },
                                        showDivider = true
                                    )
                                    DrawerMenuItemCompact(
                                        text = stringResource(R.string.chat_export_history),
                                        onClick = {
                                            isDrawerOpen = false
                                            viewModel.exportHistory()
                                        },
                                        showDivider = true
                                    )
                                    DrawerMenuItemCompact(
                                        text = stringResource(R.string.chat_import_history),
                                        onClick = {
                                            isDrawerOpen = false
                                            viewModel.importHistory()
                                        },
                                        showDivider = false
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // 回复长度设置组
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
                                        text = stringResource(R.string.chat_reply_length_suggestion),
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    var roleSliderValue by remember(roleReplyLength) {
                                        mutableFloatStateOf(wordCountToStep(roleReplyLength.coerceIn(0, 3000)))
                                    }
                                    Slider(
                                        value = roleSliderValue,
                                        onValueChange = { roleSliderValue = it },
                                        onValueChangeFinished = {
                                            viewModel.updateRoleReplyLength(stepToWordCount(roleSliderValue).toInt())
                                        },
                                        valueRange = 0f..100f,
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
                                        text = stringResource(R.string.common_char_count, stepToWordCount(roleSliderValue).toInt()),
                                        color = Color.White.copy(alpha = 0.7f),
                                        fontSize = 13.sp,
                                        modifier = Modifier.align(Alignment.End)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // 重置对话按钮
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.06f)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = stringResource(R.string.chat_reset_conversation),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                isDrawerOpen = false
                                                showResetConfirmDialog = true
                                            }
                                            .padding(horizontal = 14.dp, vertical = 14.dp),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFF818CF8)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 时间分隔符组件
 */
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

/**
 * 解析时间字符串为Date对象
 */
private fun parseTimeString(timeString: String): Date? {
    return try {
        if (timeString.isBlank()) null
        else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).parse(timeString)
    } catch (e: Exception) {
        null
    }
}

/**
 * 格式化时间为显示格式（时分）
 */
private fun formatTimeForDisplay(timeString: String): String {
    return try {
        if (timeString.isBlank()) ""
        else {
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).parse(timeString)
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(date ?: Date())
        }
    } catch (e: Exception) {
        ""
    }
}

/**
 * 全屏编辑消息浮层
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun EditMessageOverlay(
    message: ChatMessage?,
    originalContent: String,
    onContentChange: (String) -> Unit,
    onSave: (ChatMessage, String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scrollState = rememberScrollState()
    val density = LocalDensity.current

    val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()

    LaunchedEffect(Unit) {
        delay(350)
        try {
            focusRequester.requestFocus()
            keyboardController?.show()
            scrollState.animateScrollTo(scrollState.maxValue)
        } catch (_: Exception) {
        }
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
                            .background(
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            )
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onCancel,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            stringResource(R.string.common_cancel),
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Text(
                        stringResource(R.string.chat_edit_message),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    TextButton(
                        onClick = {
                            message?.let { onSave(it, originalContent) }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            stringResource(R.string.chat_save),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Divider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )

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

/**
 * 抽屉菜单项组件（紧凑版，用于分组卡片内部，支持控制分割线显示）
 */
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

/**
 * 消息项组件
 */
@Composable
fun MessageItem(
    message: ChatMessage,
    userAvatar: String,
    aiAvatar: String,
    isLastAiMessage: Boolean,
    onLongPress: (String, Offset) -> Unit,
    onEnterEdit: (ChatMessage) -> Unit,
    onPlayTTS: (String, String) -> Unit,
    onRegenerate: (ChatMessage) -> Unit,
    onSwitchVariant: (ChatMessage, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    MessageBubble(
        message = message,
        userAvatar = userAvatar,
        aiAvatar = aiAvatar,
        onLongPress = onLongPress,
        onPlayTTS = onPlayTTS,
        onRegenerate = onRegenerate,
        onSwitchVariant = onSwitchVariant,
        isLastAiMessage = isLastAiMessage,
        modifier = modifier
    )
}

/**
 * 商业级 AI 等待动画：三个圆点依次弹跳 + 淡入淡出
 */
@Composable
fun AnimatedTypingDots(modifier: Modifier = Modifier, dotColor: Color = Color.White) {
    val infiniteTransition = rememberInfiniteTransition()
    Row(
        modifier = modifier.width(60.dp).height(25.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(3) { index ->
            // 缩放动画：0.8 → 1.2 → 0.8
            val scale by infiniteTransition.animateFloat(
                initialValue = 0.8f,
                targetValue = 1.2f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 600,
                        delayMillis = index * 200,     // 每个点延迟 200ms
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse    // 往返循环
                )
            )
            // 透明度动画：0.5 → 1.0 → 0.5
            val alpha by infiniteTransition.animateFloat(
                initialValue = 0.5f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 600,
                        delayMillis = index * 200,
                        easing = FastOutSlowInEasing
                    ),
                    repeatMode = RepeatMode.Reverse
                )
            )
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        this.alpha = alpha
                        this.scaleX = scale
                        this.scaleY = scale
                    }
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            if (index < 2) Spacer(modifier = Modifier.width(4.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: ChatMessage,
    userAvatar: String,
    aiAvatar: String,
    onLongPress: (String, Offset) -> Unit,
    onPlayTTS: (String, String) -> Unit,
    onRegenerate: (ChatMessage) -> Unit,
    onSwitchVariant: (ChatMessage, Int) -> Unit,
    isLastAiMessage: Boolean,
    modifier: Modifier = Modifier
) {
    val isUser = message.type == MessageType.USER
    val isDarkMode = true
    val playState by TTSPlayer.getPlayStateFlow(message.id).collectAsState()
    var componentPositionInWindow by remember { mutableStateOf(Offset.Zero) }
    // 横滑/箭头切换候选变体（pointerInput 闭包内取最新值，防止捕获旧回调）
    val currentMessage by rememberUpdatedState(message)
    val currentOnSwitchVariant by rememberUpdatedState(onSwitchVariant)
    val swipeThresholdPx = with(LocalDensity.current) { VariantSwipeThreshold.toPx() }

    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            Column(horizontalAlignment = Alignment.Start) {
                Surface(
                    shape = RoundedCornerShape(
                        topStart = 16.dp,
                        topEnd = 16.dp,
                        bottomStart = 4.dp,
                        bottomEnd = 16.dp
                    ),
                    color = Color.Black.copy(alpha = 0.7f),
                    modifier = Modifier
                        .wrapContentWidth()
                        .widthIn(max = LocalConfiguration.current.screenWidthDp.dp * 0.9f)
                        .onGloballyPositioned { coordinates ->
                            componentPositionInWindow = coordinates.positionInWindow()
                        }
                        .pointerInput(message.id) {
                            detectTapGestures(
                                onLongPress = { offset ->
                                    val absoluteOffset = Offset(
                                        componentPositionInWindow.x + offset.x,
                                        componentPositionInWindow.y + offset.y
                                    )
                                    onLongPress(message.id, absoluteOffset)
                                }
                            )
                        }
                        .pointerInput(message.variantCount) {
                            // 候选变体横滑：左滑下一版、右滑上一版（仅多候选时响应）
                            if (message.variantCount > 1) {
                                var totalDragX = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { totalDragX = 0f },
                                    onHorizontalDrag = { _, dragAmount -> totalDragX += dragAmount },
                                    onDragEnd = {
                                        val msg = currentMessage
                                        val callback = currentOnSwitchVariant
                                        when {
                                            totalDragX < -swipeThresholdPx &&
                                                msg.variantIndex < msg.variantCount - 1 ->
                                                callback(msg, msg.variantIndex + 1)
                                            totalDragX > swipeThresholdPx && msg.variantIndex > 0 ->
                                                callback(msg, msg.variantIndex - 1)
                                        }
                                    }
                                )
                            }
                        }
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        if (message.isStreaming && message.content.isBlank()) {
                            AnimatedTypingDots()
                        } else {
                            val displayContent = if (!message.isStreaming && message.content.isBlank()) {
                                stringResource(R.string.chat_message_load_failed)
                            } else {
                                message.content
                            }
                            val formattedText = remember(displayContent) {
                                formatAIResponseText(displayContent, isDarkMode)
                            }
                            Text(
                                text = formattedText,
                                color = Color.White,
                                fontSize = 16.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                // 按钮行：TTS 播放按钮 + 快进按钮（仅最后一条 AI 且非流式中显示）
                Row(
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 4.dp)
                ) {
                    TTSPlayButton(
                        playState = playState,
                        onClick = { onPlayTTS(message.id, message.content) }
                    )

                    // 快进按钮：仅当是最后一条 AI 消息且未处于流式状态时显示
                    if (isLastAiMessage && !message.isStreaming) {
                        Spacer(modifier = Modifier.width(12.dp))
                        FastForwardButton(
                            onClick = { onRegenerate(message) }
                        )
                    }

                    // 候选变体切换器：多候选且非流式时显示（箭头点击 + 气泡横滑）
                    if (message.variantCount > 1 && !message.isStreaming) {
                        Spacer(modifier = Modifier.width(12.dp))
                        VariantSwitcher(
                            index = message.variantIndex,
                            count = message.variantCount,
                            onPrev = {
                                if (message.variantIndex > 0) onSwitchVariant(message, message.variantIndex - 1)
                            },
                            onNext = {
                                if (message.variantIndex < message.variantCount - 1) {
                                    onSwitchVariant(message, message.variantIndex + 1)
                                }
                            }
                        )
                    }
                }
            }
        }

        if (isUser) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 16.dp,
                    topEnd = 16.dp,
                    bottomStart = 16.dp,
                    bottomEnd = 4.dp
                ),
                color = Color(0xFFF9CC7E),
                modifier = Modifier
                    .wrapContentWidth()
                    .widthIn(max = LocalConfiguration.current.screenWidthDp.dp * 0.7f)
                    .onGloballyPositioned { coordinates ->
                        componentPositionInWindow = coordinates.positionInWindow()
                    }
                    .pointerInput(message.id) {
                        detectTapGestures(
                            onLongPress = { offset ->
                                val absoluteOffset = Offset(
                                    componentPositionInWindow.x + offset.x,
                                    componentPositionInWindow.y + offset.y
                                )
                                onLongPress(message.id, absoluteOffset)
                            }
                        )
                    }
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = message.content.ifEmpty { "..." },
                        color = Color.Black,
                        fontSize = 16.sp
                    )
                    if (message.isStreaming) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

/**
 * TTS 播放按钮组件
 */
@Composable
fun TTSPlayButton(
    playState: TTSPlayer.PlayState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.6f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        AnimatedVisibility(
            visible = playState == TTSPlayer.PlayState.LOADING,
            enter = fadeIn(animationSpec = tween(200)),
            exit = fadeOut(animationSpec = tween(200))
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = Color.DarkGray
            )
        }

        AnimatedVisibility(
            visible = playState != TTSPlayer.PlayState.LOADING,
            enter = fadeIn(animationSpec = tween(200)),
            exit = fadeOut(animationSpec = tween(200))
        ) {
            val icon = when (playState) {
                TTSPlayer.PlayState.IDLE -> Icons.Default.PlayArrow
                TTSPlayer.PlayState.PLAYING -> Icons.Default.Stop
                TTSPlayer.PlayState.ERROR -> Icons.Default.Error
                else -> Icons.Default.PlayArrow
            }
            val iconTint = if (playState == TTSPlayer.PlayState.ERROR) Color.Red else Color.DarkGray
            Icon(
                imageVector = icon,
                contentDescription = "TTS",
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * 快进按钮（重回功能）
 */
@Composable
fun FastForwardButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.6f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.FastForward,
            contentDescription = stringResource(R.string.chat_cd_rewind),
            tint = Color.DarkGray,
            modifier = Modifier.size(20.dp)
        )
    }
}

/** 候选变体横滑触发阈值 */
private val VariantSwipeThreshold = 80.dp

/**
 * 回复候选变体切换器：‹ n/n ›，两端越界时对应箭头置灰
 */
@Composable
fun VariantSwitcher(
    index: Int,
    count: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val indicatorDesc = stringResource(R.string.chat_variant_indicator, index + 1, count)
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onPrev,
            enabled = index > 0,
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ChevronLeft,
                contentDescription = stringResource(R.string.chat_variant_prev),
                tint = Color.White.copy(alpha = if (index > 0) 0.8f else 0.3f),
                modifier = Modifier.size(18.dp)
            )
        }
        Text(
            text = "${index + 1}/$count",
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 12.sp,
            modifier = Modifier.semantics { contentDescription = indicatorDesc }
        )
        IconButton(
            onClick = onNext,
            enabled = index < count - 1,
            modifier = Modifier.size(28.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = stringResource(R.string.chat_variant_next),
                tint = Color.White.copy(alpha = if (index < count - 1) 0.8f else 0.3f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/**
 * 建议项组件
 */
@Composable
fun SuggestionItem(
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

/**
 * 横向长按菜单：编辑在左，撤回在右，中间垂直分割线
 */
@Composable
fun ChatScreenMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    anchorPx: Offset,
    selectedMessage: ChatMessage?,
    onEdit: () -> Unit,
    onRecall: () -> Unit,
    density: Density
) {
    if (!expanded || selectedMessage == null) return

    // 计算像素偏移，并四舍五入为整数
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
                .width(160.dp)          // 横向宽度稍宽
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
                // 编辑按钮
                TextButton(
                    onClick = {
                        onDismiss()
                        onEdit()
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

                // 垂直分割线
                VerticalDivider(
                    color = Color.White.copy(alpha = 0.3f),
                    thickness = 1.dp,
                    modifier = Modifier.height(24.dp)
                )

                // 撤回按钮
                TextButton(
                    onClick = {
                        onDismiss()
                        onRecall()
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.chat_recall),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

/**
 * 垂直分割线组件（用于横向布局）
 */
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