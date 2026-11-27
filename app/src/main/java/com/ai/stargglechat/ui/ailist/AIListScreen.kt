package com.ai.stargglechat.ui.ailist

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*

import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.compose.BackHandler
import coil.compose.AsyncImage

import com.ai.stargglechat.ui.aiitem.rememberThemeColors
import com.ai.stargglechat.ui.common.FullscreenEditOverlay
import com.ai.stargglechat.data.model.ModelInfo
import com.ai.stargglechat.ui.util.findActivity
import com.yalantis.ucrop.UCrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.config.AppLocaleConfig
import java.io.File

// 声音类型显示名映射（key 为数据值，勿本地化；显示名随语言取串）
@Composable
private fun voiceTypeDisplayMap(): Map<String, String> = mapOf(
    "female-warm" to stringResource(R.string.list_voice_female_warm),
    "female-clear" to stringResource(R.string.list_voice_female_clear),
    "male-deep" to stringResource(R.string.list_voice_male_deep),
    "male-bright" to stringResource(R.string.list_voice_male_bright),
    "child" to stringResource(R.string.list_voice_child),
    "elderly" to stringResource(R.string.list_voice_elderly)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIListScreen(
    viewModel: AIListViewModel,
    roleId: String?,
    sceneId: String? = null, // 场景编辑模式标志
    userId: String,
    onNavigateBack: () -> Unit,
    onStartChat: ((String?, String, String) -> Unit)? = null,  // 开始对话回调(场景ID, 角色ID, 用户ID)
    onSaveComplete: (String) -> Unit = {},
    onDeleteComplete: () -> Unit = {}
) {
    val colors = rememberThemeColors()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val roleInfo by viewModel.roleInfo.collectAsState()
    val importedCard by viewModel.importedCard.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val isOwner by viewModel.isOwner.collectAsState()
    val deleteSuccess by viewModel.deleteSuccess.collectAsState()
    val voiceModels by viewModel.voiceModels.collectAsState()
    val previewPlaying by viewModel.previewPlaying.collectAsState()
    val previewStatus by viewModel.previewStatus.collectAsState()

    // 是否为场景编辑模式
    val isSceneEdit = sceneId != null

    var avatarUrl by remember { mutableStateOf(roleInfo?.roleHeadImg ?: "") }
    // 导入角色卡后待上传的头像；保存角色拿到 roleId 后再上传
    var pendingAvatarUri by remember { mutableStateOf<Uri?>(null) }
    var roleName by remember { mutableStateOf(roleInfo?.roleName ?: "") }
    var roleSex by remember { mutableStateOf(roleInfo?.roleSex ?: "保密") }
    var roleAge by remember { mutableStateOf(roleInfo?.roleAge ?: "18") }
    var voiceType by remember { mutableStateOf(roleInfo?.voiceType ?: "female-warm") }
    var customContent by remember { mutableStateOf(roleInfo?.customContent ?: "") }
    var dialogueScene by remember { mutableStateOf(roleInfo?.dialogueScene ?: "") }
    var openingLine by remember { mutableStateOf(roleInfo?.openingLine ?: "") }
    var specialContent by remember { mutableStateOf(roleInfo?.specialContentSupplement ?: "") }
    var personality by remember { mutableStateOf(roleInfo?.personality ?: "") }
    var mesExample by remember { mutableStateOf(roleInfo?.mesExample ?: "") }
    var postHistoryInstructions by remember { mutableStateOf(roleInfo?.postHistoryInstructions ?: "") }

    var genderExpanded by remember { mutableStateOf(false) }
    var showVoicePicker by remember { mutableStateOf(false) }
    var showWorldBookEditor by remember { mutableStateOf(false) }
    var editFlag by remember { mutableStateOf(false) }
    // 开始对话请求去重：保存/上传期间重复点击不会重复跳转
    var startChatRequested by remember { mutableStateOf(false) }
    LaunchedEffect(isLoading) {
        if (!isLoading) startChatRequested = false
    }

    // ========== 编辑浮层相关状态 ==========
    var editingField by remember { mutableStateOf<String?>(null) } // "roleName", "customContent", "dialogueScene", "openingLine", "specialContent"
    var editText by remember { mutableStateOf("") }
    val canEditSceneFields = isSceneEdit || isOwner
    val canEditRoleFields = isOwner && !isSceneEdit
    // 处理返回键：优先关闭编辑浮层
    BackHandler(enabled = editingField != null) {
        editingField = null
    }

    // 辅助函数：根据字段名获取标题资源和当前内容
    fun getFieldInfo(field: String): Pair<Int, String> {
        return when (field) {
            "roleName" -> R.string.list_field_role_name to roleName
            "customContent" -> R.string.list_field_agent_setting to customContent
            "dialogueScene" -> R.string.list_field_current_scene to dialogueScene
            "openingLine" -> R.string.list_field_opening_line to openingLine
            "specialContent" -> R.string.list_field_custom_rules to specialContent
            "personality" -> R.string.list_field_personality to personality
            "mesExample" -> R.string.list_field_mes_example to mesExample
            "postHistoryInstructions" -> R.string.list_field_post_history to postHistoryInstructions
            else -> 0 to ""
        }
    }

    // 自动保存函数
    fun autoSave() {
        viewModel.saveData(
            roleName, roleSex, roleAge, voiceType,
            customContent, dialogueScene, openingLine, specialContent,
            personality, mesExample, postHistoryInstructions
        )
    }

    // 根据模式加载数据
    LaunchedEffect(roleId, sceneId) {
        if (!roleId.isNullOrBlank()) {
            if (sceneId != null) {
                viewModel.loadRoleWithScene(roleId, sceneId, userId)
            } else {
                viewModel.loadRoleData(roleId, userId)
            }
        } else {
            viewModel.resetForm()
        }
    }

    // 同步 roleInfo 到本地状态
    LaunchedEffect(roleInfo) {
        avatarUrl = roleInfo?.roleHeadImg ?: ""
        roleName = roleInfo?.roleName ?: ""
        roleSex = roleInfo?.roleSex ?: "保密"
        roleAge = roleInfo?.roleAge ?: "18"
        voiceType = roleInfo?.voiceType ?: "female-warm"
        customContent = roleInfo?.customContent ?: ""
        dialogueScene = roleInfo?.dialogueScene ?: ""
        openingLine = roleInfo?.openingLine ?: ""
        specialContent = roleInfo?.specialContentSupplement ?: ""
        personality = roleInfo?.personality ?: ""
        mesExample = roleInfo?.mesExample ?: ""
        postHistoryInstructions = roleInfo?.postHistoryInstructions ?: ""
    }

    // 导入角色卡：回填表单，等用户确认后点「开始对话」再落库
    LaunchedEffect(importedCard) {
        importedCard?.let { card ->
            roleName = card.roleName
            roleSex = when {
                card.roleSex.contains("男") || card.roleSex.equals("male", ignoreCase = true) -> "男"
                card.roleSex.contains("女") || card.roleSex.equals("female", ignoreCase = true) -> "女"
                else -> "保密"
            }
            roleAge = card.roleAge.ifBlank { "18" }
            customContent = card.customContent
            dialogueScene = card.dialogueScene
            openingLine = card.openingLine
            specialContent = card.specialContentSupplement
            personality = card.personality.orEmpty()
            mesExample = card.mesExample.orEmpty()
            postHistoryInstructions = card.postHistoryInstructions.orEmpty()
            voiceType = roleInfo?.voiceType ?: "female-warm"
            pendingAvatarUri = null
            card.avatarPngBytes?.let { bytes ->
                val file = withContext(Dispatchers.IO) {
                    File(context.cacheDir, "imported_avatar_${System.currentTimeMillis()}.png").apply {
                        writeBytes(bytes)
                    }
                }
                val uri = Uri.fromFile(file)
                pendingAvatarUri = uri
                avatarUrl = uri.toString()
            }
            editFlag = true
            viewModel.clearImportedCard()
        }
    }

    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    // 删除成功后跳转到"我的角色"
    LaunchedEffect(deleteSuccess) {
        if (deleteSuccess) {
            onDeleteComplete()
        }
    }

    // 裁剪结果 Launcher
    val cropLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // result.data 可能为 null，避免 !! 空指针崩溃
            val resultUri = result.data?.let { UCrop.getOutput(it) ?: it.data }
            resultUri?.let { croppedUri ->
                // 手动选了头像，取消导入卡自带的待上传头像
                pendingAvatarUri = null
                viewModel.uploadAvatar(croppedUri, context)
            } ?: run {
                Toast.makeText(context, AppLocale.string(R.string.settings_crop_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 头像选择 launcher，只负责选择图片，然后启动裁剪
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
                        application?.unregisterActivityLifecycleCallbacks(this)
                    }
                }
            }
            application?.registerActivityLifecycleCallbacks(lifecycleCallbacks)

            val croppedFile = File(context.cacheDir, "avatar_cropped_${System.currentTimeMillis()}.jpg")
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
                    setStatusBarColor(ContextCompat.getColor(context, android.R.color.black))
                    setToolbarColor(ContextCompat.getColor(context, android.R.color.black))
                    setToolbarWidgetColor(android.graphics.Color.WHITE)
                })
                .getIntent(context)

            cropLauncher.launch(uCropIntent)
        }
    }

    // 导入角色卡：支持 PNG 角色卡与 JSON 角色卡
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { viewModel.importCharacterCard(it, context) }
    }

    var showDeleteDialog by remember { mutableStateOf(false) }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    // 必填项缺失清单（角色名称 + 智能体设定 + 场景/开场白）
    fun missingRequiredFields(): List<String> = buildList {
        if (roleName.isBlank()) add(AppLocale.string(R.string.list_field_role_name))
        if (!isSceneEdit && customContent.isBlank()) add(AppLocale.string(R.string.list_field_agent_setting))
        if (dialogueScene.isBlank()) add(AppLocale.string(R.string.list_field_current_scene))
        if (openingLine.isBlank()) add(AppLocale.string(R.string.list_field_opening_line))
    }

    fun hasEmptyRequiredFields(): Boolean = missingRequiredFields().isNotEmpty()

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
                    stringResource(R.string.personal_delete_role_confirm),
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
                            viewModel.deleteRole()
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
                    stringResource(R.string.list_notice_title),
                    color = colors.onBackground,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp
                )
            },
            text = {
                Text(
                    stringResource(R.string.list_unsaved_body),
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
                        Text(stringResource(R.string.list_exit), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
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
                        if (isSceneEdit) stringResource(R.string.list_title_scene_settings)
                        else stringResource(R.string.list_title_agent_settings),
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
                        Icon(Icons.Default.ArrowBackIosNew, contentDescription = stringResource(R.string.settings_back), tint = colors.onBackground)
                    }
                },
                actions = {
                    if (isOwner && !isSceneEdit) {
                        IconButton(onClick = { importLauncher.launch("*/*") }) {
                            Icon(
                                Icons.Default.FileUpload,
                                contentDescription = stringResource(R.string.settings_import_character_card),
                                tint = colors.onBackground
                            )
                        }
                    }
                    if (isOwner && !isSceneEdit && !roleId.isNullOrBlank()) {
                        IconButton(onClick = { showDeleteDialog = true }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = stringResource(R.string.list_content_desc_delete_character),
                                tint = Color(0xFFFF6B6B)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        bottomBar = {
            if (isOwner) {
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
                                val separator = if (AppLocale.resolveCurrentTag() == AppLocaleConfig.LANG_ZH) "、" else ", "
                                Toast.makeText(
                                    context,
                                    AppLocale.string(R.string.list_missing_required, missing.joinToString(separator)),
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@Button
                            }
                            startChatRequested = true
                            editingField = null
                            val targetSceneId = if (isSceneEdit) sceneId else null
                            // 先保存（新建角色会在这里真正落库），拿到 roleId 后再进入聊天
                            viewModel.saveData(
                                roleName, roleSex, roleAge, voiceType,
                                customContent, dialogueScene, openingLine, specialContent,
                                personality, mesExample, postHistoryInstructions
                            ) { savedRoleId ->
                                val pendingAvatar = pendingAvatarUri
                                if (!isSceneEdit && pendingAvatar != null) {
                                    // 导入的角色卡头像需要 roleId 才能上传，上传完成再进聊天
                                    viewModel.uploadAvatar(pendingAvatar, context) {
                                        pendingAvatarUri = null
                                        onStartChat?.invoke(targetSceneId, savedRoleId, viewModel.userId)
                                    }
                                } else {
                                    onStartChat?.invoke(targetSceneId, savedRoleId, viewModel.userId)
                                }
                            }
                        },
                        enabled = !isLoading,
                        modifier = Modifier.fillMaxWidth(0.7f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF6C63FF),
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(stringResource(R.string.list_start_chat), fontWeight = FontWeight.Bold)
                    }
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
            // 头像与名称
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
                        contentDescription = stringResource(R.string.list_content_desc_role_avatar),
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .clickable(enabled = isOwner && !isSceneEdit) { avatarLauncher.launch("image/*") },
                        contentScale = ContentScale.Crop,
                        placeholder = painterResource(R.drawable.default_avatar),
                        error = painterResource(R.drawable.default_avatar)
                    )
                    if (isOwner && !isSceneEdit) {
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
                            value = roleName,
                            onValueChange = {},
                            readOnly = true,
                            modifier = Modifier.fillMaxSize(),
                            placeholder = { Text(stringResource(R.string.list_field_role_name), color = colors.onSurface.copy(alpha = 0.5f)) },
                            singleLine = true,
                            enabled = isOwner && !isSceneEdit,
                            colors = fieldColors(colors),
                            shape = RoundedCornerShape(12.dp),
                            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp)
                        )
                        if (isOwner && !isSceneEdit) {
                            Spacer(
                                modifier = Modifier
                                    .matchParentSize()
                                    .clickable {
                                        editingField = "roleName"
                                        editText = roleName
                                    }
                            )
                        }
                    }

                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 性别选项：first=DB 存储数据值（中文哨兵，勿本地化），second=本地化显示名
            val genderOptions = listOf(
                "男" to stringResource(R.string.list_gender_male),
                "女" to stringResource(R.string.list_gender_female),
                "保密" to stringResource(R.string.list_gender_private)
            )

            // 性别、声音选择器
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.list_gender_label), color = colors.onBackground, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(4.dp))
                    ExposedDropdownMenuBox(
                        expanded = genderExpanded,
                        onExpandedChange = { if (isOwner && !isSceneEdit) genderExpanded = it }
                    ) {
                        OutlinedTextField(
                            value = genderOptions.firstOrNull { it.first == roleSex }?.second
                                ?: stringResource(R.string.list_gender_private),
                            onValueChange = {},
                            readOnly = true,
                            modifier = Modifier
                                .menuAnchor()
                                .fillMaxWidth(),
                            enabled = isOwner && !isSceneEdit,
                            trailingIcon = {
                                if (isOwner && !isSceneEdit) {
                                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = genderExpanded)
                                }
                            },
                            colors = fieldColors(colors),
                            shape = RoundedCornerShape(8.dp),
                            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp)
                        )
                        ExposedDropdownMenu(
                            expanded = genderExpanded,
                            onDismissRequest = { genderExpanded = false }
                        ) {
                            genderOptions.forEach { (value, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        roleSex = value
                                        genderExpanded = false
                                        autoSave()
                                    }
                                )
                            }
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.list_voice_label), color = colors.onBackground, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(modifier = Modifier.fillMaxWidth().height(56.dp)) {
                        OutlinedTextField(
                            value = voiceTypeDisplayMap()[voiceType] ?: voiceType,
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            modifier = Modifier.fillMaxSize(),
                            enabled = isOwner && !isSceneEdit,
                            trailingIcon = {
                                if (isOwner && !isSceneEdit) {
                                    Icon(
                                        Icons.Default.ArrowDropDown,
                                        contentDescription = null,
                                        tint = colors.onBackground.copy(alpha = 0.6f)
                                    )
                                }
                            },
                            colors = fieldColors(colors),
                            shape = RoundedCornerShape(8.dp),
                            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp)
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clickable(enabled = isOwner && !isSceneEdit) {
                                    val activeList = viewModel.activeVoiceModels
                                    if (activeList.isEmpty()) {
                                        Toast.makeText(context, AppLocale.string(R.string.list_voice_model_missing), Toast.LENGTH_SHORT).show()
                                    } else {
                                        showVoicePicker = true
                                    }
                                }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // ========== 可编辑的多行区域（使用全屏编辑浮层） ==========

            // 智能体设定（仅在非场景编辑模式下显示）
            if (!isSceneEdit) {
                EditableField(
                    title = stringResource(R.string.list_field_agent_setting),
                    value = customContent,
                    onValueChange = { customContent = it },
                    enabled = canEditRoleFields,
                    required = true,
                    onEditClick = {
                        editingField = "customContent"
                        editText = customContent
                    },
                    colors = colors
                )
                // 角色性格（ST V2 personality）
                EditableField(
                    title = stringResource(R.string.list_field_personality),
                    value = personality,
                    onValueChange = { personality = it },
                    enabled = canEditRoleFields,
                    onEditClick = {
                        editingField = "personality"
                        editText = personality
                    },
                    colors = colors
                )
                // 对话示例（ST V2 mes_example）
                EditableField(
                    title = stringResource(R.string.list_field_mes_example),
                    value = mesExample,
                    onValueChange = { mesExample = it },
                    enabled = canEditRoleFields,
                    onEditClick = {
                        editingField = "mesExample"
                        editText = mesExample
                    },
                    colors = colors
                )
                // 末尾指令（ST V2 post_history_instructions）
                EditableField(
                    title = stringResource(R.string.list_field_post_history),
                    value = postHistoryInstructions,
                    onValueChange = { postHistoryInstructions = it },
                    enabled = canEditRoleFields,
                    onEditClick = {
                        editingField = "postHistoryInstructions"
                        editText = postHistoryInstructions
                    },
                    colors = colors
                )
                // 世界书入口
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.list_worldbook_field_title),
                            color = colors.onBackground,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(
                                R.string.list_worldbook_entry_count,
                                roleInfo?.lorebookEntryCount ?: 0
                            ),
                            color = colors.onSurface.copy(alpha = 0.6f),
                            fontSize = 12.sp
                        )
                    }
                    TextButton(
                        onClick = {
                            viewModel.loadLorebookEntries()
                            showWorldBookEditor = true
                        },
                        enabled = canEditRoleFields
                    ) {
                        Text(stringResource(R.string.list_worldbook_open_editor), color = colors.accent)
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // 当前场景（必填）
            EditableField(
                title = stringResource(R.string.list_field_current_scene),
                value = dialogueScene,
                onValueChange = { dialogueScene = it },
                enabled = canEditSceneFields,
                required = true,
                onEditClick = {
                    editingField = "dialogueScene"
                    editText = dialogueScene
                },
                colors = colors
            )

            // 开场白设置（必填）
            EditableField(
                title = stringResource(R.string.list_field_opening_line),
                value = openingLine,
                onValueChange = { openingLine = it },
                enabled = canEditSceneFields,
                required = true,
                onEditClick = {
                    editingField = "openingLine"
                    editText = openingLine
                },
                colors = colors
            )

            // 其他自定义规则
            EditableField(
                title = stringResource(R.string.list_field_custom_rules),
                value = specialContent,
                onValueChange = { specialContent = it },
                enabled = canEditSceneFields,
                onEditClick = {
                    editingField = "specialContent"
                    editText = specialContent
                },
                colors = colors
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    // 世界书编辑对话框
    if (showWorldBookEditor) {
        val lorebookEntries by viewModel.lorebookEntries.collectAsState()
        WorldBookEditorDialog(
            entries = lorebookEntries,
            onSave = { viewModel.saveLorebookEntries(it) },
            onDismiss = { showWorldBookEditor = false },
            colors = colors
        )
    }

    // 声音选择对话框
    if (showVoicePicker) {
        VoicePickerDialog(
            models = viewModel.activeVoiceModels,
            previewPlaying = previewPlaying,
            // 空串=VM 初始 idle 态：组合期按当前 locale 渲染，规避构造期取串跨 recreate 过期
            previewStatus = previewStatus.ifEmpty { stringResource(R.string.list_preview_tap_to_listen) },
            onSelect = { tone ->
                voiceType = tone
                showVoicePicker = false
                autoSave()
            },
            onPreview = { model -> viewModel.startPreview(model) },
            onStopPreview = { viewModel.stopPreview() },
            onDismiss = {
                viewModel.stopPreview()
                showVoicePicker = false
            },
            colors = colors
        )
    }

    // ========== 全屏编辑浮层 ==========
    AnimatedVisibility(
        visible = editingField != null,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier = Modifier.fillMaxSize()
    ) {
        val field = editingField ?: return@AnimatedVisibility
        val (titleRes, currentContent) = getFieldInfo(field)
        FullscreenEditOverlay(
            title = if (titleRes != 0) stringResource(titleRes) else "",
            initialContent = currentContent,
            onContentChange = { editText = it },
            onSave = { newContent ->
                when (field) {
                    "roleName" -> roleName = newContent
                    "customContent" -> customContent = newContent
                    "dialogueScene" -> dialogueScene = newContent
                    "openingLine" -> openingLine = newContent
                    "specialContent" -> specialContent = newContent
                    "personality" -> personality = newContent
                    "mesExample" -> mesExample = newContent
                    "postHistoryInstructions" -> postHistoryInstructions = newContent
                }
                editFlag = true
                editingField = null
                autoSave()
            },
            onCancel = { editingField = null }
        )
    }
}

// ========== 辅助组件 ==========

@Composable
private fun VoicePickerDialog(
    models: List<ModelInfo>,
    previewPlaying: Boolean,
    previewStatus: String,
    onSelect: (voiceTone: String) -> Unit,
    onPreview: (ModelInfo) -> Unit,
    onStopPreview: () -> Unit,
    onDismiss: () -> Unit,
    colors: com.ai.stargglechat.ui.aiitem.ThemeColors
) {
    AlertDialog(
        onDismissRequest = { onDismiss() },
        containerColor = Color(0xFF1A0A1E),
        title = {
            Text(stringResource(R.string.list_voice_picker_title), color = Color.White, fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                Text(
                    previewStatus,
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                LazyColumn {
                    items(models) { model ->
                        val extra = remember(model) {
                            try {
                                JSONObject(model.extraConfig ?: "{}")
                            } catch (e: Exception) {
                                JSONObject()
                            }
                        }
                        val tone = extra.optString("voiceTone", "female-warm")
                        val speed = extra.optDouble("speed", 1.0)
                        val toneDisplay = voiceTypeDisplayMap()[tone] ?: tone

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = Color.White.copy(alpha = 0.1f)
                            ),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        model.aiModelName ?: stringResource(R.string.list_unknown_model),
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        "$toneDisplay · ${speed}x",
                                        color = Color.White.copy(alpha = 0.6f),
                                        fontSize = 12.sp
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        if (previewPlaying) {
                                            onStopPreview()
                                        } else {
                                            onPreview(model)
                                        }
                                    },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = if (previewPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                                        contentDescription = stringResource(R.string.list_content_desc_preview),
                                        tint = colors.accent
                                    )
                                }
                                TextButton(
                                    onClick = { onSelect(tone) },
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) {
                                    Text(stringResource(R.string.list_select), color = colors.accent, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.list_close), color = Color.White.copy(alpha = 0.7f))
            }
        }
    )
}

/**
 * 世界书编辑对话框：列表视图（增删/进编辑）+ 条目编辑视图。
 * 保存走整书替换（saveLorebookEntries）。
 * 条目编辑表单的状态托管在对话框作用域（confirmButton 需要读取）。
 */
@Composable
private fun WorldBookEditorDialog(
    entries: List<com.ai.stargglechat.data.local.entity.LorebookEntryEntity>,
    onSave: (List<com.ai.stargglechat.data.local.entity.LorebookEntryEntity>) -> Unit,
    onDismiss: () -> Unit,
    colors: com.ai.stargglechat.ui.aiitem.ThemeColors
) {
    var local by remember { mutableStateOf(entries) }
    var editingIndex by remember { mutableStateOf(-1) }

    // ===== 条目编辑表单（托管状态）=====
    var editKeys by remember { mutableStateOf("") }
    var editSecondaryKeys by remember { mutableStateOf("") }
    var editContent by remember { mutableStateOf("") }
    var editConstant by remember { mutableStateOf(false) }
    var editSelective by remember { mutableStateOf(false) }
    var editCaseSensitive by remember { mutableStateOf(false) }
    var editEnabled by remember { mutableStateOf(true) }
    var editOrder by remember { mutableStateOf("100") }
    var editPriority by remember { mutableStateOf("10") }
    var editAfterChar by remember { mutableStateOf(false) }

    fun startEdit(idx: Int) {
        val entry = local[idx]
        editKeys = entry.keys
        editSecondaryKeys = entry.secondaryKeys.orEmpty()
        editContent = entry.content
        editConstant = entry.constant
        editSelective = entry.selective
        editCaseSensitive = entry.caseSensitive
        editEnabled = entry.enabled
        editOrder = entry.insertionOrder.toString()
        editPriority = entry.priority.toString()
        editAfterChar = entry.position == "after_char"
        editingIndex = idx
    }

    fun confirmEdit() {
        if (editingIndex < 0) return
        local = local.toMutableList().apply {
            set(
                editingIndex,
                get(editingIndex).copy(
                    keys = editKeys.trim(),
                    secondaryKeys = editSecondaryKeys.trim().takeIf { it.isNotBlank() },
                    content = editContent,
                    constant = editConstant,
                    selective = editSelective,
                    caseSensitive = editCaseSensitive,
                    enabled = editEnabled,
                    insertionOrder = editOrder.toIntOrNull() ?: 100,
                    priority = editPriority.toIntOrNull() ?: 10,
                    position = if (editAfterChar) "after_char" else "before_char"
                )
            )
        }
        editingIndex = -1
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A0A1E),
        title = {
            Text(
                stringResource(R.string.list_worldbook_editor_title),
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            if (editingIndex < 0) {
                // ===== 列表视图 =====
                Column {
                    if (local.isEmpty()) {
                        Text(
                            stringResource(R.string.list_worldbook_empty_hint),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(local.size) { idx ->
                            val entry = local[idx]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        entry.comment?.takeIf { it.isNotBlank() } ?: entry.keys,
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                    Text(
                                        entry.content,
                                        color = Color.White.copy(alpha = 0.6f),
                                        fontSize = 12.sp,
                                        maxLines = 1
                                    )
                                }
                                TextButton(onClick = { startEdit(idx) }) {
                                    Text(stringResource(R.string.list_worldbook_entry_edit), color = colors.accent)
                                }
                                TextButton(onClick = {
                                    local = local.filterIndexed { i, _ -> i != idx }
                                }) {
                                    Text(
                                        stringResource(R.string.list_worldbook_entry_delete),
                                        color = Color(0xFFE57373)
                                    )
                                }
                            }
                        }
                    }
                    TextButton(onClick = {
                        local = local + com.ai.stargglechat.data.local.entity.LorebookEntryEntity(
                            entryId = "", lorebookId = "", userId = "", keys = "", content = ""
                        )
                        startEdit(local.size - 1)
                    }) {
                        Text(stringResource(R.string.list_worldbook_add_entry), color = colors.accent)
                    }
                }
            } else {
                // ===== 条目编辑视图 =====
                Column {
                    OutlinedTextField(
                        value = editKeys,
                        onValueChange = { editKeys = it },
                        label = { Text(stringResource(R.string.list_worldbook_entry_keys), color = Color.White.copy(alpha = 0.7f)) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors(colors),
                        shape = RoundedCornerShape(8.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = editSecondaryKeys,
                        onValueChange = { editSecondaryKeys = it },
                        label = { Text(stringResource(R.string.list_worldbook_entry_secondary_keys), color = Color.White.copy(alpha = 0.7f)) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = fieldColors(colors),
                        shape = RoundedCornerShape(8.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = editContent,
                        onValueChange = { editContent = it },
                        label = { Text(stringResource(R.string.list_worldbook_entry_content), color = Color.White.copy(alpha = 0.7f)) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp),
                        colors = fieldColors(colors),
                        shape = RoundedCornerShape(8.dp),
                        maxLines = 4
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = editEnabled, onCheckedChange = { editEnabled = it })
                        Text(stringResource(R.string.list_worldbook_entry_enabled), color = Color.White, fontSize = 12.sp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Checkbox(checked = editConstant, onCheckedChange = { editConstant = it })
                        Text(stringResource(R.string.list_worldbook_entry_constant), color = Color.White, fontSize = 12.sp)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = editSelective, onCheckedChange = { editSelective = it })
                        Text(stringResource(R.string.list_worldbook_entry_selective), color = Color.White, fontSize = 12.sp)
                        Spacer(modifier = Modifier.width(12.dp))
                        Checkbox(checked = editCaseSensitive, onCheckedChange = { editCaseSensitive = it })
                        Text(stringResource(R.string.list_worldbook_entry_case_sensitive), color = Color.White, fontSize = 12.sp)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = editOrder,
                            onValueChange = { editOrder = it.filter { ch -> ch.isDigit() } },
                            label = { Text(stringResource(R.string.list_worldbook_entry_order), color = Color.White.copy(alpha = 0.7f)) },
                            modifier = Modifier.weight(1f),
                            colors = fieldColors(colors),
                            shape = RoundedCornerShape(8.dp)
                        )
                        OutlinedTextField(
                            value = editPriority,
                            onValueChange = { editPriority = it.filter { ch -> ch.isDigit() } },
                            label = { Text(stringResource(R.string.list_worldbook_entry_priority), color = Color.White.copy(alpha = 0.7f)) },
                            modifier = Modifier.weight(1f),
                            colors = fieldColors(colors),
                            shape = RoundedCornerShape(8.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Row {
                        TextButton(onClick = { editAfterChar = false }) {
                            Text(
                                (if (!editAfterChar) "✓ " else "") + stringResource(R.string.list_worldbook_position_before),
                                color = if (!editAfterChar) colors.accent else Color.White.copy(alpha = 0.6f)
                            )
                        }
                        TextButton(onClick = { editAfterChar = true }) {
                            Text(
                                (if (editAfterChar) "✓ " else "") + stringResource(R.string.list_worldbook_position_after),
                                color = if (editAfterChar) colors.accent else Color.White.copy(alpha = 0.6f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (editingIndex >= 0) {
                TextButton(onClick = { confirmEdit() }) {
                    Text(
                        stringResource(R.string.list_worldbook_confirm_entry),
                        color = colors.accent,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                TextButton(onClick = { onSave(local); onDismiss() }) {
                    Text(stringResource(R.string.list_worldbook_save), color = colors.accent, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            if (editingIndex >= 0) {
                TextButton(onClick = { editingIndex = -1 }) {
                    Text(stringResource(R.string.list_worldbook_cancel), color = Color.White.copy(alpha = 0.7f))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.list_worldbook_cancel), color = Color.White.copy(alpha = 0.7f))
                }
            }
        }
    )
}

@Composable
private fun EditableField(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    required: Boolean = false,
    onEditClick: () -> Unit,
    colors: com.ai.stargglechat.ui.aiitem.ThemeColors
) {
    // 标题显示（带红星）
    Row {
        Text(
            text = title,
            color = colors.onBackground,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold
        )
        if (required) {
            Text(
                text = " *",
                color = Color.Red,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
    Spacer(modifier = Modifier.height(8.dp))

    if (enabled) {
        // 可编辑模式：使用只读文本框 + 透明遮罩，点击打开全屏编辑
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp)
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = { /* 只读，不处理更改 */ },
                readOnly = true,
                modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                placeholder = { Text(stringResource(R.string.list_input_placeholder), color = colors.onSurface.copy(alpha = 0.5f)) },
                colors = fieldColors(colors),
                shape = RoundedCornerShape(12.dp),
                maxLines = Int.MAX_VALUE
            )
            // 透明遮罩层，拦截点击并打开全屏编辑
            Spacer(
                modifier = Modifier
                    .matchParentSize()
                    .clickable { onEditClick() }
            )
        }
    } else {
        // 不可编辑模式：直接显示禁用的文本框
        OutlinedTextField(
            value = value,
            onValueChange = {},
            enabled = false,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp),
            colors = fieldColors(colors),
            shape = RoundedCornerShape(12.dp),
            maxLines = Int.MAX_VALUE
        )
    }
    Spacer(modifier = Modifier.height(16.dp))
}

@Composable
private fun fieldColors(colors: com.ai.stargglechat.ui.aiitem.ThemeColors) =
    OutlinedTextFieldDefaults.colors(
        focusedTextColor = colors.onBackground,
        unfocusedTextColor = colors.onBackground,
        disabledTextColor = colors.onBackground.copy(alpha = 0.6f),
        cursorColor = colors.accent,
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f),
        disabledBorderColor = colors.onSurface.copy(alpha = 0.15f),
        focusedContainerColor = colors.surface.copy(alpha = 0.4f),
        unfocusedContainerColor = colors.surface.copy(alpha = 0.4f),
        disabledContainerColor = colors.surface.copy(alpha = 0.2f)
    )