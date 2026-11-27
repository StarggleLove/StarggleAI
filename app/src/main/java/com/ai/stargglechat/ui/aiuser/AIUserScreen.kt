@file:OptIn(ExperimentalMaterial3Api::class)

package com.ai.stargglechat.ui.aiuser

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import com.ai.stargglechat.R
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.config.AppLocaleConfig
import com.ai.stargglechat.ui.aiitem.StarryBackground
import com.ai.stargglechat.ui.aiitem.rememberThemeColors
import com.ai.stargglechat.ui.common.FullscreenEditOverlay
import com.ai.stargglechat.ui.common.OfflineBanner
import com.ai.stargglechat.ui.user.AIUserViewModel
import com.ai.stargglechat.ui.util.findActivity
import com.yalantis.ucrop.UCrop
import java.io.File

@Composable
fun AIUserScreen(
    viewModel: AIUserViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToModels: () -> Unit,
    onNavigateToProviders: () -> Unit,
    onLogout: () -> Unit,
    onNavigateToBackupRestore: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    isCloudAccount: Boolean = false,
    onLogin: () -> Unit = {},
    onLanguageSelected: (String) -> Unit = {}
) {
    val colors = rememberThemeColors()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val userInfo by viewModel.userInfo.collectAsState()

    var userName by remember { mutableStateOf(userInfo?.userName ?: "") }
    var basicSetting by remember { mutableStateOf(userInfo?.userBasicInfo ?: "") }
    var systemSettings by remember { mutableStateOf(userInfo?.systemSettings ?: "") }
    var compulsorySettings by remember { mutableStateOf(userInfo?.compulsorySettings ?: "") }
    var replyLengthEnd by remember { mutableStateOf(userInfo?.replyLengthEnd ?: "") }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }

    // 编辑浮层相关状态
    var editingField by remember { mutableStateOf<String?>(null) } // "name", "basic", "system", "compulsory"
    var editText by remember { mutableStateOf("") }

    // 仅保存，不携带回调；传入编辑后的新值。
    // 本地字段只在 userInfo 变化（保存成功）后由 LaunchedEffect 同步，保存失败不会污染界面
    fun saveProfile(name: String, basic: String, system: String, compulsory: String) {
        viewModel.updateProfile(
            name, basic, system, compulsory, replyLengthEnd
        ) { }
    }
    // 处理返回键：优先关闭编辑浮层
    BackHandler(enabled = editingField != null) {
        editingField = null
    }
    // 记录当前注册的 UCrop 生命周期回调，组合销毁时兜底注销，避免泄漏
    var cropLifecycleApp by remember { mutableStateOf<Application?>(null) }
    var cropLifecycleCallback by remember { mutableStateOf<Application.ActivityLifecycleCallbacks?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            cropLifecycleCallback?.let { cb -> cropLifecycleApp?.unregisterActivityLifecycleCallbacks(cb) }
            cropLifecycleApp = null
            cropLifecycleCallback = null
        }
    }

    // 裁剪结果接收器（必须定义在 avatarLauncher 之前，因为后者会引用它）
    val cropLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            // result.data 可能为 null，避免 !! 空指针崩溃
            val resultUri = result.data?.let { UCrop.getOutput(it) ?: it.data }
            resultUri?.let { croppedUri ->
                viewModel.uploadAvatar(croppedUri, context)
            } ?: run {
                Toast.makeText(context, AppLocale.string(R.string.settings_crop_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // 头像文件选择（选择后进入裁剪界面）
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
            cropLifecycleApp = application
            cropLifecycleCallback = lifecycleCallbacks

            // 清理上次裁剪遗留的临时文件，避免缓存目录无限增长
            context.cacheDir.listFiles()
                ?.filter { it.name.startsWith("avatar_cropped_") }
                ?.forEach { it.delete() }

            // 创建裁剪后的临时文件
            val croppedFile = File(context.cacheDir, "avatar_cropped_${System.currentTimeMillis()}.jpg")
            val destinationUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                croppedFile
            )

            // 配置并启动 UCrop 裁剪
            val uCropIntent = UCrop.of(originalUri, destinationUri)
                .withAspectRatio(1f, 1f)     // 正方形头像
                .withMaxResultSize(800, 800) // 限制最大尺寸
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

    // 角色卡导入
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { viewModel.importCharacterCard(it, context) }
    }

    // 同步数据变化回 userInfo
    LaunchedEffect(userInfo) {
        userInfo?.let { info ->
            userName = info.userName ?: ""
            basicSetting = info.userBasicInfo ?: ""
            systemSettings = info.systemSettings ?: ""
            compulsorySettings = info.compulsorySettings ?: ""
            replyLengthEnd = info.replyLengthEnd ?: ""
        }
    }

    // 强制登出信号：loadUserInfo 发现用户不存在/解密失败时，本地登录态已被清除，
    // 此处必须消费信号并跳转登录页，否则用户停留在空数据页面无法自救
    LaunchedEffect(viewModel) {
        viewModel.forceLogout.collect { forced ->
            if (forced) {
                viewModel.resetForceLogout()
                onLogout()
            }
        }
    }

    // Toast 统一由 MainActivity 层处理，避免与这里的 LaunchedEffect 双重弹出

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0F0817))) {
        // 星空光点背景
        StarryBackground(
            modifier = Modifier.fillMaxSize(),
            dotCount = 80,
            starColor = colors.onBackground
        )
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),           // 避免系统导航栏遮挡底部按钮
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.settings_title), color = colors.onBackground, fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(onClick = {
                            // 仅返回，不自动保存
                            onNavigateBack()
                        }) {
                            Icon(Icons.Default.ArrowBackIosNew, contentDescription = stringResource(R.string.settings_back), tint = colors.onBackground)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        titleContentColor = colors.onBackground
                    ),
                    modifier = Modifier.statusBarsPadding(),
                    actions = {
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(
                                    Icons.Default.MoreVert,
                                    contentDescription = stringResource(R.string.settings_more_options),
                                    tint = colors.onBackground
                                )
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false },
                                containerColor = colors.surface,
                                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.3f)),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                Icons.Default.FileUpload,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Text(
                                                stringResource(R.string.settings_import_character_card),
                                                color = colors.onBackground,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    },
                                    onClick = {
                                        showMenu = false
                                        importLauncher.launch("*/*")
                                    }
                                )
                                HorizontalDivider(
                                    color = colors.onSurface.copy(alpha = 0.15f),
                                    modifier = Modifier.padding(horizontal = 8.dp)
                                )
                                if (isCloudAccount) {
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    Icons.Default.ExitToApp,
                                                    contentDescription = null,
                                                    tint = colors.error.copy(alpha = 0.85f),
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Text(
                                                    stringResource(R.string.settings_logout_cloud),
                                                    color = colors.error.copy(alpha = 0.85f),
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        },
                                        onClick = {
                                            showMenu = false
                                            showLogoutDialog = true
                                        }
                                    )
                                } else {
                                    DropdownMenuItem(
                                        text = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    Icons.Default.Login,
                                                    contentDescription = null,
                                                    tint = colors.accent,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                Spacer(modifier = Modifier.width(10.dp))
                                                Text(
                                                    stringResource(R.string.settings_login_cloud),
                                                    color = colors.onBackground,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        },
                                        onClick = {
                                            showMenu = false
                                            onLogin()
                                        }
                                    )
                                }
                            }
                        }
                    }
                )
            }
        ) { innerPadding ->
            // 外层容器：点击空白区域只收起键盘，不保存
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)          // 处理 topBar 和 bottomBar 占用的空间
                    .pointerInput(Unit) {
                        detectTapGestures {
                            focusManager.clearFocus()       // 仅收起键盘
                        }
                    }
            ) {
                if (showLogoutDialog) {
                    AlertDialog(
                        onDismissRequest = { showLogoutDialog = false },
                        containerColor = colors.surface,
                        shape = RoundedCornerShape(20.dp),
                        tonalElevation = 8.dp,
                        title = {
                            Text(
                                stringResource(R.string.settings_logout_cloud),
                                color = colors.onBackground,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp
                            )
                        },
                        text = {
                            Text(
                                stringResource(R.string.settings_logout_dialog_body),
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
                                    onClick = { showLogoutDialog = false },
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
                                        showLogoutDialog = false
                                        onLogout()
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
                                    Text(stringResource(R.string.settings_logout_cloud), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    )
                }
                // 语言切换弹窗：跟随系统 / 中文 / English
                if (showLanguageDialog) {
                    val currentTag = AppLocaleConfig.currentTag
                    val options = listOf(
                        AppLocaleConfig.LANG_SYSTEM to R.string.settings_language_system,
                        AppLocaleConfig.LANG_ZH to R.string.settings_language_zh,
                        AppLocaleConfig.LANG_EN to R.string.settings_language_en
                    )
                    AlertDialog(
                        onDismissRequest = { showLanguageDialog = false },
                        containerColor = colors.surface,
                        shape = RoundedCornerShape(20.dp),
                        tonalElevation = 8.dp,
                        title = {
                            Text(
                                stringResource(R.string.settings_language),
                                color = colors.onBackground,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp
                            )
                        },
                        text = {
                            Column {
                                options.forEach { (tag, labelRes) ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                showLanguageDialog = false
                                                if (tag != currentTag) onLanguageSelected(tag)
                                            }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = currentTag == tag,
                                            onClick = {
                                                showLanguageDialog = false
                                                if (tag != currentTag) onLanguageSelected(tag)
                                            },
                                            colors = RadioButtonDefaults.colors(
                                                selectedColor = colors.accent,
                                                unselectedColor = colors.onSurface.copy(alpha = 0.5f)
                                            )
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            stringResource(labelRes),
                                            color = colors.onBackground,
                                            fontSize = 16.sp
                                        )
                                    }
                                }
                            }
                        },
                        confirmButton = {}
                    )
                }
                // 可滚动的设置区域
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    OfflineBanner()
                    Spacer(modifier = Modifier.height(12.dp))

                    // 当前身份说明：本地模式无需账号即可使用全部核心功能
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = colors.accent.copy(alpha = 0.10f)
                    ) {
                        Text(
                            text = if (isCloudAccount) {
                                stringResource(R.string.settings_identity_cloud)
                            } else {
                                stringResource(R.string.settings_identity_local)
                            },
                            color = colors.onBackground.copy(alpha = 0.85f),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))

                    // 头像与名称
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            contentAlignment = Alignment.BottomEnd,
                            modifier = Modifier.size(100.dp)
                        ) {
                            AsyncImage(
                                model = userInfo?.userHeadImg,
                                contentDescription = null,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .clickable { avatarLauncher.launch("image/*") },
                                contentScale = ContentScale.Crop,
                                placeholder = painterResource(R.drawable.default_avatar),
                                error = painterResource(R.drawable.default_avatar)
                            )
                            Icon(
                                imageVector = Icons.Default.Camera,
                                contentDescription = stringResource(R.string.settings_change_avatar),
                                modifier = Modifier
                                    .size(28.dp)
                                    .background(colors.surface, CircleShape)
                                    .padding(4.dp)
                                    .clickable { avatarLauncher.launch("image/*") },
                                tint = colors.onBackground
                            )
                        }

                        Spacer(modifier = Modifier.width(20.dp))

                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedTextField(
                                value = userName,
                                onValueChange = { /* 只读，点击触发编辑浮层 */ },
                                readOnly = true,
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text(stringResource(R.string.settings_name_placeholder), color = colors.onSurface.copy(alpha = 0.5f)) },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = colors.onBackground,
                                    unfocusedTextColor = colors.onBackground,
                                    cursorColor = colors.accent,
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f),
                                    focusedContainerColor = colors.surface.copy(alpha = 0.4f),
                                    unfocusedContainerColor = colors.surface.copy(alpha = 0.4f)
                                ),
                                shape = RoundedCornerShape(12.dp)
                            )
                            // 透明遮罩层：拦截点击，触发编辑浮层
                            Spacer(
                                modifier = Modifier
                                    .matchParentSize()
                                    .clickable {
                                        editText = userName
                                        editingField = "name"
                                    }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    // 个人基本设定
                    Text(
                        stringResource(R.string.settings_basic_setting_title),
                        color = colors.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    // 使用 Box 包裹，透明遮罩层叠在 OutlinedTextField 之上拦截点击事件
                    // 解决 readOnly = true 的 OutlinedTextField 内部手势处理器消费触摸事件导致 clickable 回调不触发的问题
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 100.dp)
                    ) {
                        OutlinedTextField(
                            value = basicSetting,
                            onValueChange = { /* 只读，不处理更改 */ },
                            readOnly = true,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp),
                            placeholder = { Text(stringResource(R.string.settings_basic_setting_placeholder), color = colors.onSurface.copy(alpha = 0.5f)) },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = colors.onBackground,
                                unfocusedTextColor = colors.onBackground,
                                cursorColor = colors.accent,
                                focusedBorderColor = colors.accent,
                                unfocusedBorderColor = colors.onSurface.copy(alpha = 0.3f),
                                focusedContainerColor = colors.surface.copy(alpha = 0.4f),
                                unfocusedContainerColor = colors.surface.copy(alpha = 0.4f)
                            ),
                            shape = RoundedCornerShape(12.dp),
                            maxLines = 5
                        )
                        // 透明遮罩层：铺满整个 Box 区域，Z-order 高于 OutlinedTextField，优先拦截触摸事件
                        Spacer(
                            modifier = Modifier
                                .matchParentSize()
                                .clickable {
                                    editText = basicSetting
                                    editingField = "basic"
                                }
                        )
                    }

                    // 系统基本设定区域已隐藏

                    Spacer(modifier = Modifier.height(24.dp))

                    // ══════════ AI 模型配置（本地单机） ══════════
                    Text(
                        stringResource(R.string.settings_model_section_title),
                        color = colors.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = onNavigateToProviders,
                            modifier = Modifier.weight(1f).height(48.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.4f))
                        ) {
                            Icon(Icons.Default.AccountBalance, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_providers), fontSize = 14.sp)
                        }

                        OutlinedButton(
                            onClick = onNavigateToModels,
                            modifier = Modifier.weight(1f).height(48.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.4f))
                        ) {
                            Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_models), fontSize = 14.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    // ══════════ 数据与备份 ══════════
                    Text(
                        stringResource(R.string.settings_data_section_title),
                        color = colors.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onNavigateToBackupRestore,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.4f))
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_backup), fontSize = 14.sp)
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = onNavigateToAbout,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.4f))
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_about), fontSize = 14.sp)
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    // 语言 / Language：文案固定双语，保证语言选错时仍能找到入口
                    OutlinedButton(
                        onClick = { showLanguageDialog = true },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBackground),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.4f))
                    ) {
                        Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.settings_language), fontSize = 14.sp)
                    }

                    Spacer(modifier = Modifier.height(16.dp)) // 底部留白
                }
            }
        }

        // 全屏编辑浮层
        AnimatedVisibility(
            visible = editingField != null,
            enter = slideInVertically(
                initialOffsetY = { it },
                animationSpec = androidx.compose.animation.core.tween(300)
            ) + fadeIn(),
            exit = slideOutVertically(
                targetOffsetY = { it },
                animationSpec = androidx.compose.animation.core.tween(250)
            ) + fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            val field = editingField ?: ""
            val title = when (field) {
                "name" -> stringResource(R.string.settings_edit_name_title)
                "basic" -> stringResource(R.string.settings_edit_basic_title)
                "system" -> stringResource(R.string.settings_edit_system_title)
                "compulsory" -> stringResource(R.string.settings_edit_compulsory_title)
                else -> stringResource(R.string.common_edit)
            }
            FullscreenEditOverlay(
                title = title,
                initialContent = editText,
                onContentChange = { editText = it },
                onSave = { newContent ->
                    when (editingField) {
                        "name" -> saveProfile(newContent, basicSetting, systemSettings, compulsorySettings)
                        "basic" -> saveProfile(userName, newContent, systemSettings, compulsorySettings)
                        "system" -> saveProfile(userName, basicSetting, newContent, compulsorySettings)
                        "compulsory" -> saveProfile(userName, basicSetting, systemSettings, newContent)
                        else -> saveProfile(userName, basicSetting, systemSettings, compulsorySettings)
                    }
                    editingField = null
                },
                onCancel = {
                    editingField = null
                }
            )
        }
    }
}
