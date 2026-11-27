package com.ai.stargglechat.ui.airoom

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.ui.aiitem.ThemeColors
import com.ai.stargglechat.ui.aiitem.rememberThemeColors
import com.ai.stargglechat.ui.common.FullscreenEditOverlay
import com.ai.stargglechat.ui.util.findActivity
import com.yalantis.ucrop.UCrop
import java.io.File

@Composable
fun fieldColors(colors: ThemeColors) =
    OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
        focusedContainerColor = Color.White.copy(alpha = 0.06f),
        unfocusedContainerColor = Color.White.copy(alpha = 0.04f),
        disabledBorderColor = Color.White.copy(alpha = 0.06f),
        disabledContainerColor = Color.White.copy(alpha = 0.03f),
        disabledTextColor = Color.White.copy(alpha = 0.5f),
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        cursorColor = colors.accent
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIRoomItemScreen(
    viewModel: AIRoomItemViewModel,
    roomId: String,
    sceneId: String? = null,
    userId: String,
    editRoom: Boolean = false,
    onNavigateBack: () -> Unit,
    onNavigateToRoleSetting: (String, String) -> Unit,
    onStartChat: (String, String?) -> Unit = { _, _ -> },
    onRoomDeleted: () -> Unit = {}
) {
    val colors = rememberThemeColors()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val roomName by viewModel.roomName.collectAsState()
    val roomHeadImg by viewModel.roomHeadImg.collectAsState()
    val roomContent by viewModel.roomContent.collectAsState()
    val roomOpeningLine by viewModel.roomOpeningLine.collectAsState()
    val specialContentSupplement by viewModel.specialContentSupplement.collectAsState()
    val userMainSettings by viewModel.userMainSettings.collectAsState()
    val tagList by viewModel.tagList.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val isOwner by viewModel.isOwner.collectAsState()
    val members by viewModel.members.collectAsState()
    val isSceneEdit by viewModel.isSceneEdit.collectAsState()
    val currentRoomId by viewModel.currentRoomId.collectAsState()

    var avatarUrl by remember { mutableStateOf(roomHeadImg) }
    var editRoomName by remember { mutableStateOf(roomName) }
    var editRoomContent by remember { mutableStateOf(roomContent) }
    var editRoomOpeningLine by remember { mutableStateOf(roomOpeningLine) }
    var editSpecialContent by remember { mutableStateOf(specialContentSupplement) }
    var editUserMainSettings by remember { mutableStateOf(userMainSettings) }
    var editTagList by remember { mutableStateOf(tagList) }

    var showDeleteDialog by remember { mutableStateOf(false) }
    var showUnsavedDialog by remember { mutableStateOf(false) }
    var editFlag by remember { mutableStateOf(false) }
    // 开始对话请求去重：保存期间重复点击不会重复跳转/重复建房间
    var startChatRequested by remember { mutableStateOf(false) }
    LaunchedEffect(isLoading) {
        if (!isLoading) startChatRequested = false
    }

    // 必填项缺失清单（房间名、故事基础设定、初始场景）
    fun missingRequiredFields(): List<String> = buildList {
        if (editRoomName.isBlank()) add(AppLocale.string(R.string.room_field_room_name))
        if (editRoomContent.isBlank()) add(AppLocale.string(R.string.room_field_room_content))
        if (editRoomOpeningLine.isBlank()) add(AppLocale.string(R.string.room_field_opening_line))
    }

    fun hasEmptyRequiredFields(): Boolean = missingRequiredFields().isNotEmpty()

    // Fullscreen edit overlay
    var editingField by remember { mutableStateOf<String?>(null) }
    var editText by remember { mutableStateOf("") }
    val canEditRoomFields = isOwner && !isSceneEdit
    val canEditSceneFields = isSceneEdit || isOwner

    BackHandler(enabled = editingField != null) {
        editingField = null
    }

    fun getFieldInfo(field: String): Pair<String, String> {
        return when (field) {
            "roomName" -> AppLocale.string(R.string.room_field_room_name) to editRoomName
            "roomContent" -> AppLocale.string(R.string.room_field_room_content) to editRoomContent
            "roomOpeningLine" -> AppLocale.string(R.string.room_field_opening_line) to editRoomOpeningLine
            "specialContent" -> AppLocale.string(R.string.room_field_special_content) to editSpecialContent
            "userMainSettings" -> AppLocale.string(R.string.room_field_main_settings) to editUserMainSettings
            else -> "" to ""
        }
    }

    // Load data
    LaunchedEffect(roomId, sceneId, editRoom) {
        if (editRoom) {
            viewModel.loadRoomData(roomId, userId)
        } else if (sceneId != null) {
            viewModel.loadSceneData(sceneId, userId, roomId)
        } else {
            viewModel.loadRoomData(roomId, userId)
        }
    }

    // Sync state from ViewModel
    LaunchedEffect(roomName, roomHeadImg, roomContent, roomOpeningLine, specialContentSupplement, userMainSettings, tagList) {
        avatarUrl = roomHeadImg
        editRoomName = roomName
        editRoomContent = roomContent
        editRoomOpeningLine = roomOpeningLine
        editSpecialContent = specialContentSupplement
        editUserMainSettings = userMainSettings
        editTagList = tagList
    }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    // Crop launcher
    val cropLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // result.data 可能为 null，避免 !! 空指针崩溃
            val resultUri = result.data?.let { UCrop.getOutput(it) ?: it.data }
            resultUri?.let { croppedUri ->
                viewModel.uploadAvatar(croppedUri)
            } ?: run {
                Toast.makeText(context, AppLocale.string(R.string.settings_crop_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Avatar picker launcher
    val avatarLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { originalUri ->
            val activity = context.findActivity()
            val application = activity?.application

            // 注册生命周期回调以修复 UCrop 在全面屏被状态栏遮挡的问题
            // 使用 onActivityResumed 确保在 UCrop 自己的 onCreate 完成后再应用，避免被覆盖
            val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(act: Activity, savedInstanceState: Bundle?) {}
                override fun onActivityStarted(act: Activity) {}
                override fun onActivityResumed(act: Activity) {
                    if (act.javaClass.name.contains("ucrop", ignoreCase = true)) {
                        // 让系统不要将内容延伸到状态栏下方
                        WindowCompat.setDecorFitsSystemWindows(act.window, true)
                        // 设置窗口背景为黑色，防止内边距区域显示白色
                        act.window.decorView.setBackgroundColor(android.graphics.Color.BLACK)
                        // 确保状态栏图标在深色背景下可见（白色图标 + 黑色背景）
                        WindowInsetsControllerCompat(act.window, act.window.decorView).apply {
                            show(WindowInsetsCompat.Type.statusBars())
                            isAppearanceLightStatusBars = false
                        }
                        // 为内容根视图设置顶部内边距，彻底解决状态栏遮挡裁剪工具栏的问题
                        act.findViewById<android.view.View>(android.R.id.content)?.let { rootView ->
                            ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, insets ->
                                val statusBarTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
                                view.setPadding(
                                    view.paddingLeft,
                                    statusBarTop,
                                    view.paddingRight,
                                    view.paddingBottom
                                )
                                // 不消费 insets，继续传递给子视图
                                insets
                            }
                        }
                    }
                }
                override fun onActivityPaused(act: Activity) {}
                override fun onActivityStopped(act: Activity) {}
                override fun onActivitySaveInstanceState(act: Activity, outState: Bundle) {}
                override fun onActivityDestroyed(act: Activity) {
                    if (act.javaClass.name.contains("ucrop", ignoreCase = true)) {
                        // UCrop 销毁时注销回调，避免内存泄漏
                        application?.unregisterActivityLifecycleCallbacks(this)
                    }
                }
            }
            application?.registerActivityLifecycleCallbacks(lifecycleCallbacks)

            val croppedFile = File(context.cacheDir, "room_avatar_cropped_${System.currentTimeMillis()}.jpg")
            val destinationUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                croppedFile
            )
            val uCropIntent = UCrop.of(originalUri, destinationUri)
                .withAspectRatio(1f, 1f)
                .withMaxResultSize(800, 800)
                .withOptions(UCrop.Options().apply {
                    setCompressionFormat(Bitmap.CompressFormat.JPEG)
                    setCompressionQuality(90)
                    setHideBottomControls(true)
                    setFreeStyleCropEnabled(false)
                    setToolbarTitle(AppLocale.string(R.string.settings_crop_avatar))
                    setStatusBarColor(android.graphics.Color.BLACK)
                    setToolbarColor(android.graphics.Color.BLACK)
                    setToolbarWidgetColor(android.graphics.Color.WHITE)
                })
                .getIntent(context)
            cropLauncher.launch(uCropIntent)
        }
    }

    // Delete confirmation dialog
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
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
                    stringResource(R.string.personal_delete_room_confirm),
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
                        onClick = { showDeleteDialog = false },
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
                            showDeleteDialog = false
                            viewModel.deleteRoom()
                            onRoomDeleted()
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

    // 未保存内容提示对话框（样式参考退出登录对话框）
    if (showUnsavedDialog) {
        AlertDialog(
            onDismissRequest = { showUnsavedDialog = false },
            containerColor = colors.surface,
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 8.dp,
            title = {
                Text(
                    stringResource(R.string.room_dialog_notice),
                    color = colors.onBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp
                )
            },
            text = {
                Text(
                    stringResource(R.string.room_unsaved_body),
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
                        onClick = { showUnsavedDialog = false },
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
                            showUnsavedDialog = false
                            onNavigateBack()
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
                        Text(stringResource(R.string.room_exit_action), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        )
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colorStops = arrayOf(
                        0f to colors.backgroundStart,
                        0.7f to Color(0xFF23092E),
                        1f to colors.backgroundEnd
                    ),
                    radius = Float.POSITIVE_INFINITY
                )
            )
            .imePadding()
            .navigationBarsPadding(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (isSceneEdit) stringResource(R.string.room_scene_edit_title) else stringResource(R.string.room_chat_settings_title),
                        color = colors.onBackground,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (editFlag && hasEmptyRequiredFields()) {
                            showUnsavedDialog = true
                        } else {
                            onNavigateBack()
                        }
                    }) {
                        Icon(Icons.Default.ArrowBackIosNew, contentDescription = stringResource(R.string.room_back_desc), tint = colors.onBackground)
                    }
                },
                actions = {
                    if (isOwner && !isSceneEdit && roomId.isNotBlank()) {
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = stringResource(R.string.room_delete_room_desc),
                                tint = Color(0xFFFF6B6B)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                Button(
                    onClick = {
                        if (startChatRequested) return@Button
                        val missing = missingRequiredFields()
                        if (missing.isNotEmpty()) {
                            Toast.makeText(
                                context,
                                AppLocale.string(R.string.room_missing_required_fields, missing.joinToString("、")),
                                Toast.LENGTH_SHORT
                            ).show()
                            return@Button
                        }
                        startChatRequested = true
                        editingField = null
                        when {
                            isSceneEdit -> {
                                // 先保存场景，再按当前 sceneId 进入聊天
                                viewModel.saveSceneData(
                                    dialogueScene = editRoomContent,
                                    openingLine = editRoomOpeningLine,
                                    specialContent = editSpecialContent,
                                    userMainSettings = editUserMainSettings,
                                    onSaved = { onStartChat(roomId, sceneId) }
                                )
                            }
                            !isOwner -> {
                                onStartChat(currentRoomId.ifBlank { roomId }, null)
                            }
                            else -> {
                                // 新建聊天室会在这里真正落库，拿到 roomId 后再进入聊天
                                viewModel.saveRoomData(
                                    roomName = editRoomName,
                                    roomContent = editRoomContent,
                                    roomOpeningLine = editRoomOpeningLine,
                                    specialContentSupplement = editSpecialContent,
                                    tagList = editTagList,
                                    userMainSettings = editUserMainSettings,
                                    onSaved = { savedRoomId -> onStartChat(savedRoomId, null) }
                                )
                            }
                        }
                    },
                    enabled = !isLoading,
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF6C63FF),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(stringResource(R.string.room_start_chat), fontWeight = FontWeight.Bold)
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    focusManager.clearFocus()
                }
        ) {
            // Avatar and name + public toggle
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.BottomEnd,
                    modifier = Modifier.size(100.dp)
                ) {
                    AsyncImage(
                        model = avatarUrl.ifBlank { null },
                        contentDescription = stringResource(R.string.room_avatar_desc),
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .clickable(enabled = canEditRoomFields) { avatarLauncher.launch("image/*") },
                        contentScale = ContentScale.Crop,
                        placeholder = painterResource(R.drawable.default_avatar),
                        error = painterResource(R.drawable.default_avatar),
                        fallback = painterResource(R.drawable.default_avatar)
                    )
                    if (canEditRoomFields) {
                        Icon(
                            imageVector = Icons.Default.Camera,
                            contentDescription = stringResource(R.string.settings_change_avatar),
                            modifier = Modifier
                                .size(28.dp)
                                .background(Color(0xFF1A1A1A), CircleShape)
                                .padding(4.dp)
                                .clickable { avatarLauncher.launch("image/*") },
                            tint = Color.White
                        )
                    }
                }

                Spacer(modifier = Modifier.width(20.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                    ) {
                        OutlinedTextField(
                            value = editRoomName,
                            onValueChange = {},
                            readOnly = true,
                            modifier = Modifier.fillMaxSize(),
                            placeholder = { Text(stringResource(R.string.room_field_room_name), color = colors.onSurface.copy(alpha = 0.5f)) },
                            singleLine = true,
                            enabled = canEditRoomFields,
                            colors = fieldColors(colors),
                            shape = RoundedCornerShape(12.dp),
                            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp)
                        )
                        if (canEditRoomFields) {
                            Spacer(
                                modifier = Modifier
                                    .matchParentSize()
                                    .clickable {
                                        editingField = "roomName"
                                        editText = editRoomName
                                    }
                            )
                        }
                    }

                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 成员展示与管理（仅聊天室模式，不含场景副本模式）
            if (!isSceneEdit) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = Color.White.copy(alpha = 0.06f)
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                stringResource(R.string.room_members_label),
                                color = colors.onSurface.copy(alpha = 0.7f),
                                fontSize = 13.sp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            if (members.isNotEmpty()) {
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    items(members, key = { it.roleId }) { member ->
                                        AsyncImage(
                                            model = member.roleHeadImg.ifBlank { null },
                                            contentDescription = member.roleName,
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .border(2.dp, Color.White.copy(alpha = 0.3f), CircleShape),
                                            contentScale = ContentScale.Crop,
                                            placeholder = painterResource(R.drawable.default_avatar),
                                            error = painterResource(R.drawable.default_avatar),
                                            fallback = painterResource(R.drawable.default_avatar)
                                        )
                                    }
                                }
                            } else {
                                Box(modifier = Modifier.weight(1f)) {
                                    Text(
                                        stringResource(R.string.room_no_members),
                                        color = colors.onSurface.copy(alpha = 0.4f),
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            val effectiveRoomId = currentRoomId.ifBlank { roomId }
                            Button(
                                onClick = {
                                    if (effectiveRoomId.isNotBlank()) {
                                        onNavigateToRoleSetting(effectiveRoomId, userId)
                                    } else {
                                        Toast.makeText(context, AppLocale.string(R.string.room_save_room_before_members), Toast.LENGTH_SHORT).show()
                                    }
                                },
                                enabled = effectiveRoomId.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF10B981),
                                    contentColor = Color.White,
                                    disabledContainerColor = Color(0xFF10B981).copy(alpha = 0.3f),
                                    disabledContentColor = Color.White.copy(alpha = 0.3f)
                                ),
                                shape = RoundedCornerShape(20.dp),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                Text(stringResource(R.string.room_manage_members), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // 场景基础设定
            SectionWithEditButton(
                title = stringResource(R.string.room_section_story_settings),
                content = editRoomContent,
                enabled = canEditSceneFields,
                required = true,
                colors = colors,
                onClick = {
                    editingField = "roomContent"
                    editText = editRoomContent
                }
            )

            Spacer(modifier = Modifier.height(20.dp))

            // 场景介绍
            SectionWithEditButton(
                title = stringResource(R.string.room_section_opening_scene),
                content = editRoomOpeningLine,
                enabled = canEditSceneFields,
                required = true,
                colors = colors,
                onClick = {
                    editingField = "roomOpeningLine"
                    editText = editRoomOpeningLine
                }
            )

            Spacer(modifier = Modifier.height(20.dp))

            // 标签选择
            if (!isSceneEdit) {
                val allTags = listOf("都市", "言情", "科幻", "奇幻", "玄幻", "仙侠", "末世", "游戏", "其他")
                val selectedTags = remember(editTagList) {
                    editTagList.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                }

                Text(
                    stringResource(R.string.room_tags_label),
                    color = colors.onBackground,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    allTags.chunked(3).forEach { rowTags ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowTags.forEach { tag ->
                                val isSelected = tag in selectedTags
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(
                                            if (isSelected) colors.accent
                                            else Color.White.copy(alpha = 0.08f)
                                        )
                                        .clickable(enabled = canEditRoomFields) {
                                            val newSelected = if (isSelected) {
                                                selectedTags - tag
                                            } else {
                                                selectedTags + tag
                                            }
                                            val newTagList = newSelected.joinToString(",")
                                            editTagList = newTagList
                                            viewModel.saveTagList(newTagList)
                                        }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    // 显示名映射：DB 哨兵值（中文）→ 当前 locale 文案，落库仍用原值
                                    val tagLabel = when (tag) {
                                        "都市" -> stringResource(R.string.tag_urban)
                                        "言情" -> stringResource(R.string.tag_romance)
                                        "科幻" -> stringResource(R.string.tag_scifi)
                                        "奇幻" -> stringResource(R.string.tag_fantasy)
                                        "玄幻" -> stringResource(R.string.tag_xuanhuan)
                                        "仙侠" -> stringResource(R.string.tag_xianxia)
                                        "末世" -> stringResource(R.string.tag_apocalypse)
                                        "游戏" -> stringResource(R.string.tag_game)
                                        "其他" -> stringResource(R.string.tag_other)
                                        else -> tag
                                    }
                                    Text(
                                        tagLabel,
                                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.7f),
                                        fontSize = 14.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                            // Fill empty slots if row has fewer than 3 tags
                            repeat(3 - rowTags.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }

            // 特殊要求补充
            SectionWithEditButton(
                title = stringResource(R.string.room_field_special_content),
                content = editSpecialContent,
                enabled = canEditSceneFields,
                colors = colors,
                onClick = {
                    editingField = "specialContent"
                    editText = editSpecialContent
                }
            )

            Spacer(modifier = Modifier.height(20.dp))

            // 主线设定
            SectionWithEditButton(
                title = stringResource(R.string.room_field_main_settings),
                content = editUserMainSettings,
                enabled = canEditSceneFields,
                colors = colors,
                onClick = {
                    editingField = "userMainSettings"
                    editText = editUserMainSettings
                }
            )

            Spacer(modifier = Modifier.height(80.dp))
        }
    }

    // Fullscreen edit overlay
    if (editingField != null) {
        val (title, currentContent) = getFieldInfo(editingField!!)
        FullscreenEditOverlay(
            title = title,
            initialContent = currentContent,
            onContentChange = { editText = it },
            onCancel = { editingField = null },
            onSave = { newText ->
                when (editingField) {
                    "roomName" -> {
                        editRoomName = newText
                        viewModel.saveRoomData(newText, editRoomContent, editRoomOpeningLine, editSpecialContent)
                    }
                    "roomContent" -> {
                        editRoomContent = newText
                        if (isSceneEdit) {
                            viewModel.saveSceneData(newText, editRoomOpeningLine, editSpecialContent)
                        } else {
                            viewModel.saveRoomData(editRoomName, newText, editRoomOpeningLine, editSpecialContent)
                        }
                    }
                    "roomOpeningLine" -> {
                        editRoomOpeningLine = newText
                        if (isSceneEdit) {
                            viewModel.saveSceneData(editRoomContent, newText, editSpecialContent)
                        } else {
                            viewModel.saveRoomData(editRoomName, editRoomContent, newText, editSpecialContent)
                        }
                    }
                    "specialContent" -> {
                        editSpecialContent = newText
                        if (isSceneEdit) {
                            viewModel.saveSceneData(editRoomContent, editRoomOpeningLine, newText)
                        } else {
                            viewModel.saveRoomData(editRoomName, editRoomContent, editRoomOpeningLine, newText)
                        }
                    }
                    "userMainSettings" -> {
                        editUserMainSettings = newText
                        if (isSceneEdit) {
                            viewModel.saveSceneData(editRoomContent, editRoomOpeningLine, editSpecialContent, userMainSettings = newText)
                        } else {
                            viewModel.saveRoomData(editRoomName, editRoomContent, editRoomOpeningLine, editSpecialContent, userMainSettings = newText)
                        }
                    }
                }
                editFlag = true
                editingField = null
            }
        )
    }

    // Loading indicator
    if (isLoading) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = colors.accent)
        }
    }
}

@Composable
private fun SectionWithEditButton(
    title: String,
    content: String,
    enabled: Boolean,
    required: Boolean = false,
    colors: ThemeColors,
    onClick: () -> Unit
) {
    Column {
        Row {
            Text(
                title,
                color = colors.onBackground,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            if (required) {
                Text(
                    text = " *",
                    color = Color.Red,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Box {
            OutlinedTextField(
                value = content,
                onValueChange = {},
                readOnly = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp),
                enabled = enabled,
                colors = fieldColors(colors),
                shape = RoundedCornerShape(12.dp),
                textStyle = LocalTextStyle.current.copy(fontSize = 14.sp, lineHeight = 22.sp)
            )
            if (enabled) {
                Spacer(
                    modifier = Modifier
                        .matchParentSize()
                        .clickable { onClick() }
                )
            }
        }
    }
}
