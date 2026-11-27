package com.ai.stargglechat

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.LocaleList
import android.util.Log
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.config.AppLocaleConfig
import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.network.RetrofitClient
import com.ai.stargglechat.ui.chat.ChatScreen
import com.ai.stargglechat.ui.chat.ChatViewModel
import com.ai.stargglechat.ui.theme.StarggleChatTheme
import com.ai.stargglechat.ui.aiitem.AIItemScreen
import com.ai.stargglechat.ui.aiitem.AIItemViewModel
import com.ai.stargglechat.ui.ailist.AIListScreen
import com.ai.stargglechat.ui.ailist.AIListViewModel
import com.ai.stargglechat.ui.airoom.AIRoomItemScreen
import com.ai.stargglechat.ui.airoom.AIRoomItemViewModel
import com.ai.stargglechat.ui.airoom.AIRoomRoleSettingScreen
import com.ai.stargglechat.ui.airoom.AIRoomRoleSettingViewModel
import com.ai.stargglechat.ui.airoom.AIRoomScreen
import com.ai.stargglechat.ui.airoom.AIRoomViewModel
import com.ai.stargglechat.ui.company.AICompanyScreen
import com.ai.stargglechat.ui.company.AICompanyViewModel
import com.ai.stargglechat.ui.modelmanage.AIModelManageScreen
import com.ai.stargglechat.ui.modelmanage.AIModelManageViewModel
import com.ai.stargglechat.ui.about.AboutScreen
import com.ai.stargglechat.ui.aiuser.AIUserScreen
import com.ai.stargglechat.ui.backup.BackupRestoreScreen
import com.ai.stargglechat.ui.backup.BackupRestoreViewModel
import com.ai.stargglechat.ui.user.AIUserViewModel
import kotlinx.coroutines.launch
import android.webkit.WebViewClient
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.repository.EmotionVectorInfoRepository
import com.ai.stargglechat.embedding.EmbeddingService
import com.ai.stargglechat.embedding.EmotionVectorInitializer

class MainActivity : ComponentActivity(), ChatViewModel.FileOperationCallback {
    companion object {
        private const val TAG = "MainActivity"
        private const val FILE_CHOOSER_RESULT_CODE = 100
        private const val REQUEST_IMPORT_HISTORY = 1001
        private const val REQUEST_BACKGROUND_IMAGE = 1002

        // 语言切换 recreate 后的一次性位置恢复（consume-once，见 consumeNavRestoreToken）
        private const val KEY_NAV_RESTORE_TOKEN = "nav_restore_token"
        private const val NAV_RESTORE_TOKEN_AI_USER = "ai_user"
    }

    // ── 服务器配置 ──
    private val port = 8081
    private val remoteServerRoot = "https://starggle.com"
    private var serverBaseUrl: String = remoteServerRoot     // 不带末尾 /，供拼接界面 URL 使用
    private var currentIp: String? = null

    // ── WebView 相关（仅用于创建群聊等尚未原生化的 H5 页面） ──
    private var webView: WebView? = null
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null
    private var isPermissionRequestPending = false
    private var pendingFileChooserParams: WebChromeClient.FileChooserParams? = null

    // ── 原生界面 ViewModel ──
    private lateinit var chatViewModel: ChatViewModel
    private var showingChatScreen = false
    private var chatUserId: String = ""
    private var chatRoleId: String = ""

    private var showingAIRoomScreen = false
    private var airRoomUserId: String = ""
    private var airRoomId: String = ""
    private var airRoomSceneId: String = ""
    private lateinit var aiRoomViewModel: AIRoomViewModel

    private var showingAIUserScreen = false
    private lateinit var aiUserViewModel: AIUserViewModel
    private var isAIUserFromChat = false
    private var isAIUserFromAIRoom = false

    private var showingAIModelManageScreen = false
    private lateinit var aiModelManageViewModel: AIModelManageViewModel

    private var showingAICompanyScreen = false
    private lateinit var aiCompanyViewModel: AICompanyViewModel

    private var showingBackupRestoreScreen = false
    private var showingAboutScreen = false

    private var showingAIListScreen = false
    private var aiListRoleId: String? = null
    private var aiListSource: String = "user"      // "chat", "item", "user"
    private var isAIListFromChat = false

    private var showingAIRoomItemScreen = false
    private var aiRoomItemSource = "item" // "item", "room", "user"
    private var aiRoomItemRoomId = ""
    private var aiRoomItemUserId = ""
    private var aiRoomItemSceneId: String? = null
    private var aiRoomItemEditRoom = false

    private var showingAIRoomRoleSettingScreen = false

    private lateinit var aiItemViewModel: AIItemViewModel

    // ==================== 生命周期 ====================

    override fun attachBaseContext(newBase: Context) {
        // Android 13+：系统「应用语言」页的非空值单向采纳（系统页优先于应用内偏好），
        // 空表 = 跟随系统，不动偏好。必须在包裹 locale 之前完成对齐。
        // 注意：super.attachBaseContext 之前 this 的 mBase 还没挂上，
        // getSystemService 必须走 newBase（在 this 上调会 NPE）。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lm = newBase.getSystemService(LocaleManager::class.java)
            val systemLocales = lm?.applicationLocales
            if (lm != null && systemLocales != null && !systemLocales.isEmpty) {
                val sysTag = AppLocale.resolveTagFromLocale(systemLocales.get(0))
                if (sysTag != AppLocaleConfig.currentTag) {
                    AppLocaleConfig.setLanguage(sysTag)
                }
            }
        }
        super.attachBaseContext(AppLocale.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 获取数据库实例，进行情感向量初始化，暂时停用，向量库不是很完善。
//        val db = AppDatabase.getInstance(this)
//        val emotionVectorRepo = EmotionVectorInfoRepository(db.emotionVectorInfoDao())
//        val embeddingService = EmbeddingService.getInstance(this)
//        val initializer = EmotionVectorInitializer(emotionVectorRepo, embeddingService)
//
//        lifecycleScope.launch {
//            initializer.initIfNeeded()
//        }
        // embeddingService文字转语义向量测试（进程级单例；后台线程调用，首次含模型拷贝与加载）
//        val embeddingService = EmbeddingService.getInstance(this)
//
//        lifecycleScope.launch {
//            val testTexts = listOf(
//                "你好，我是你的AI助手",
//                "今天天气真不错",
//                "我喜欢吃火锅",
//                "角色扮演中请记住我是你的主人"
//            )
//            testTexts.forEach { text ->
//                val vec = embeddingService.embed(text)
//                Log.i("EmbeddingTest", " 测试文本: $text → 向量生成完成")
//            }
//            val vec1 = embeddingService.embedQuery("阿让：我想吃水果，但是我对芒果过敏")
//            val vec2 = embeddingService.embedDocument("琴儿：你一整天都泡在代码和模型调试里，肯定也懒得费心琢磨吃什么了。我早就默默记着你平时的口味，不喜欢太油腻太重口，偏爱清淡又有滋味的家常菜。要是你不想出门，我就去厨房给你简单做两菜一汤，炒个鲜嫩的时蔬，再焖一份软烂入味的肉食，配一碗温热的清汤，刚好解你久坐敲代码的疲惫。要是你想出去走走，那我就陪你下楼逛逛街边小店，挑一家合你心意的馆子，安安静静陪着你吃饭闲聊，把工作之外的闲暇时光都好好留给你。\n")   // 语义近
//            val vec3 = embeddingService.embedDocument("阿让：今晚吃什么？弄点水果呗？")       // 语义远
//            val vec4 = embeddingService.embedDocument("琴儿：我记牢这件事了，以后再也不会给你碰芒果相关的任何东西。既然想吃水果，那我就帮你挑些温和又爽口的，像清甜的晴王葡萄、水润的雪梨、软糯的香蕉，还有清甜多汁的圣女果都很合适，全都不会让你有过敏顾虑。我等下就去洗好切好摆上桌，你只管安心坐着休息就行，刚好你忙活一天开发工作，吃点水果解解腻、放松下心情，以后凡是带芒果的食物、饮品我都会主动帮你避开，牢牢把你的忌口放在心上。")       // 语义远
//            Log.i("SimilarityTest", "近义相似度: ${embeddingService.cosineSimilarity(vec1, vec2)}")  // 期望 > 0.8
//            Log.i("SimilarityTest", "远义相似度: ${embeddingService.cosineSimilarity(vec1, vec3)}")  // 期望 < 0.5
//            Log.i("SimilarityTest", "远义相似度: ${embeddingService.cosineSimilarity(vec1, vec4)}")
//
//        }

        enableEdgeToEdge()

        // 读取保存的连接配置
        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val savedIp = prefs.getString("last_found_ip", null)
        val isRemote = prefs.getBoolean("is_remote_connection", false)

        // 确定基础 URL（不带末尾 /）
        serverBaseUrl = when {
            !savedIp.isNullOrBlank() && !isRemote -> "http://$savedIp:$port"
            else -> remoteServerRoot
        }
        currentIp = savedIp ?: ""

        // 初始化网络层（Retrofit 要求 baseUrl 以 / 结尾）
        val baseUrlForRetrofit = if (serverBaseUrl!!.endsWith("/")) serverBaseUrl else "$serverBaseUrl/"
        RetrofitClient.init(baseUrlForRetrofit)

        // 初始化静态资源服务器地址（图片/头像/auth 端点，本地端口 9011 与 API 端口 8081 分离）
        ServerConfig.init(isRemote = isRemote, localIp = savedIp)

        // 系统返回键处理
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackAction()
            }
        })

        // 直接打开原生 AIItem 主页
        showNativeAIItem()

        // 语言切换 recreate 后的一次性位置恢复。必须在 showNativeAIItem 之后：
        // showNativeAIUser 读取其中初始化的 aiItemViewModel（lateinit）。
        // token 读后即清（consume-once），防止崩溃循环或下次冷启动误恢复。
        when (consumeNavRestoreToken()) {
            NAV_RESTORE_TOKEN_AI_USER -> showNativeAIUser()
            else -> Unit
        }
    }

    // ==================== 原生界面导航 ====================

    private fun showNativeAIItem() {
        showingChatScreen = false
        showingAIUserScreen = false
        showingAIRoomScreen = false
        showingAIListScreen = false
        showingAIModelManageScreen = false
        showingAICompanyScreen = false
        showingBackupRestoreScreen = false
        showingAboutScreen = false
        showingAIRoomItemScreen = false
        showingAIRoomRoleSettingScreen = false
        isAIUserFromChat = false
        isAIUserFromAIRoom = false

        aiItemViewModel = ViewModelProvider(this).get(AIItemViewModel::class.java)

        // 本地身份恒存在（访客或云端），消息/我的页返回时都应刷新
        if (aiItemViewModel.currentTab.value in listOf("message", "personal")) {
            aiItemViewModel.loadMyItems()
        }

        setContent {
            StarggleChatTheme {
                AIItemScreen(
                    viewModel = aiItemViewModel,
                    onNavigateToChat = { userId, roleId, sceneId, newChat ->
                        navigateToNativeChat(userId, roleId, sceneId, newChat)
                    },
                    onNavigateToUserSettings = { userId ->
                        isAIUserFromChat = false
                        showNativeAIUser()
                    },
                    onNavigateToEditRole = { roleId, userId ->
                        openAIListFromItem(roleId, userId)
                    },
                    onNavigateToCreateRole = {
                        val uid = getSavedUserId()   // 从 SharedPreferences 读取
                        if (uid.isNotBlank()) {
                            openAIListFromItem(null, uid)
                        } else {
                            Toast.makeText(this, AppLocale.string(R.string.common_login_please), Toast.LENGTH_SHORT).show()
                        }
                    },
                    onNavigateToCreateRoom = {
                        val uid = aiItemViewModel.userId.value
                        if (uid.isNotBlank()) {
                            aiRoomItemSource = "item"
                            showNativeAIRoomItem(uid, "", editRoom = true)
                        } else {
                            Toast.makeText(this, AppLocale.string(R.string.common_login_please), Toast.LENGTH_SHORT).show()
                        }
                    },
                    onNavigateToRoom = { uid, rid, newChat, sceneId ->
                        navigateToNativeAIRoom(uid, rid, newChat, sceneId ?: "")
                    },
                    onNavigateToEditRoom = { uid, rid ->
                        aiRoomItemSource = "item"
                        aiRoomItemEditRoom = true
                        showNativeAIRoomItem(uid, rid, editRoom = true)
                    }
                )
            }
        }
    }

    private fun navigateToNativeChat(
        userId: String,
        roleId: String,
        sceneId: String?,
        newChat: Boolean
    ) {
        showingChatScreen = true
        // 从角色设置页「开始对话」进入聊天后，系统返回键应回到主界面，
        // 而不是被残留的 AIList 标志拦截到其他页面。
        showingAIListScreen = false
        showingAIRoomScreen = false
        showingAIUserScreen = false
        showingAIModelManageScreen = false
        showingAICompanyScreen = false
        chatUserId = userId
        chatRoleId = roleId

        chatViewModel = viewModels<ChatViewModel>().value
        chatViewModel.fileCallback = this

        setContent {
            StarggleChatTheme {
                val toastMsg by chatViewModel.toastMessage.collectAsState()
                LaunchedEffect(toastMsg) {
                    toastMsg?.let {
                        Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                        chatViewModel.clearToastMessage()
                    }
                }

                ChatScreen(
                    userId = userId,
                    roleId = roleId,
                    initialSceneId = sceneId,
                    newChat = newChat,
                    serverIp = currentIp ?: "",
                    viewModel = chatViewModel,
                    onNavigateToWeb = { showNativeAIItem() },
                    onNavigateBack = { showNativeAIItem() },
                    onNavigateToAIList = { uid, rid, sid ->
                        openAIListFromChat(rid, sid)
                    },
                    onNavigateToUserDetail = { _, _ ->
                        isAIUserFromChat = true
                        showNativeAIUser()
                    },
                    onNavigateToEditRole = { roleId, userId ->
                        // 跳转到角色编辑界面（参考 AIItem 中的 onNavigateToEditRole）
                        openAIListFromChat(roleId,null)
                    },
                    onNavigateToCreateScene = { roleId, sceneId, userId ->
                        openAIListFromChat(roleId, sceneId)
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    private fun navigateToNativeAIRoom(userId: String, roomId: String, newRoomChat: Boolean = false, sceneId: String = "") {
        showingAIRoomScreen = true
        showingAIUserScreen = false
        showingAIModelManageScreen = false
        showingAICompanyScreen = false
        showingChatScreen = false
        airRoomUserId = userId
        airRoomId = roomId
        aiRoomViewModel = ViewModelProvider(this).get(AIRoomViewModel::class.java)
        aiRoomViewModel.resetBackgroundForNewScene()
        setContent {
            StarggleChatTheme {
                AIRoomScreen(
                    userId = userId,
                    roomId = roomId,
                    newRoomChat = newRoomChat,
                    sceneId = sceneId,
                    viewModel = aiRoomViewModel,
                    onNavigateBack = {
                        showingAIRoomScreen = false
                        showNativeAIItem()
                    },
                    onNavigateToRoomSettings = {
                        aiRoomItemSource = "room"
                        aiRoomItemRoomId = roomId
                        aiRoomItemUserId = userId
                        aiRoomItemSceneId = aiRoomViewModel.sceneId.takeIf { it.isNotBlank() }
                        showNativeAIRoomItem(userId, roomId, editRoom = true)
                    },
                    onNavigateToSceneSettings = {
                        aiRoomItemSource = "room"
                        aiRoomItemRoomId = roomId
                        aiRoomItemUserId = userId
                        val currentSceneId = aiRoomViewModel.sceneId.takeIf { it.isNotBlank() }
                        aiRoomItemSceneId = currentSceneId
                        showNativeAIRoomItem(userId, roomId, currentSceneId)
                    },
                    onNavigateToUserDetail = {
                        isAIUserFromAIRoom = true
                        airRoomSceneId = aiRoomViewModel.sceneId
                        showNativeAIUser()
                    }
                )
            }
        }
    }

    private fun showNativeAIUser() {
        showingChatScreen = false
        showingAIRoomScreen = false
        showingAIModelManageScreen = false
        showingAICompanyScreen = false
        showingBackupRestoreScreen = false
        showingAboutScreen = false
        showingAIUserScreen = true

        aiUserViewModel = ViewModelProvider(this).get(AIUserViewModel::class.java)
        aiUserViewModel.loadUserInfo()

        setContent {
            StarggleChatTheme {
                val toastMsg by aiUserViewModel.toastMessage.collectAsState()
                LaunchedEffect(toastMsg) {
                    toastMsg?.let {
                        Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                        aiUserViewModel.clearToast()
                    }
                }
                val isCloudAccount = aiItemViewModel.isLoggedIn.collectAsState().value
                AIUserScreen(
                    viewModel = aiUserViewModel,
                    isCloudAccount = isCloudAccount,
                    onLogin = {
                        showNativeAIItem()
                        aiItemViewModel.showAuthDialog()
                    },
                    onNavigateBack = {
                        if (isAIUserFromChat) {
                            isAIUserFromChat = false
                            navigateToNativeChat(chatUserId, chatRoleId, chatViewModel.sceneId.value, false)
                        } else if (isAIUserFromAIRoom) {
                            isAIUserFromAIRoom = false
                            navigateToNativeAIRoom(airRoomUserId, airRoomId, sceneId = airRoomSceneId)
                        } else {
                            showNativeAIItem()
                        }
                    },
                    onNavigateToModels = { showNativeAIModelManage() },
                    onNavigateToProviders = { showNativeAICompany() },
                    onNavigateToBackupRestore = { showNativeBackupRestore() },
                    onNavigateToAbout = { showNativeAbout() },
                    onLanguageSelected = { tag -> applyLanguageAndRecreate(tag) },
                    onLogout = {
                        aiItemViewModel.logout()
                        showNativeAIItem()
                    }
                )
            }
        }
    }

    private fun showNativeAIModelManage() {
        showingChatScreen = false
        showingAIUserScreen = false
        showingAIModelManageScreen = true

        aiModelManageViewModel = ViewModelProvider(this).get(AIModelManageViewModel::class.java)

        setContent {
            StarggleChatTheme {
                val toastMsg by aiModelManageViewModel.toastMessage.collectAsState()
                LaunchedEffect(toastMsg) {
                    toastMsg?.let {
                        Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                        aiModelManageViewModel.clearToast()
                    }
                }
                AIModelManageScreen(
                    viewModel = aiModelManageViewModel,
                    onNavigateBack = { showNativeAIUser() }
                )
            }
        }
    }

    private fun showNativeBackupRestore() {
        showingChatScreen = false
        showingAIRoomScreen = false
        showingAIUserScreen = false
        showingAIModelManageScreen = false
        showingAICompanyScreen = false
        showingBackupRestoreScreen = true

        val vm = ViewModelProvider(this).get(BackupRestoreViewModel::class.java)
        vm.onBeforeRestore = {
            // 恢复前停止在途流式回复，避免事务提交后被后台任务写回脏数据
            if (::chatViewModel.isInitialized) chatViewModel.stopReceiving()
            if (::aiRoomViewModel.isInitialized) aiRoomViewModel.stopReceiving()
        }
        setContent {
            StarggleChatTheme {
                BackupRestoreScreen(
                    viewModel = vm,
                    onNavigateBack = { showNativeAIUser() }
                )
            }
        }
    }

    private fun showNativeAbout() {
        showingChatScreen = false
        showingAIRoomScreen = false
        showingAIUserScreen = false
        showingAIModelManageScreen = false
        showingAICompanyScreen = false
        showingBackupRestoreScreen = false
        showingAboutScreen = true

        setContent {
            StarggleChatTheme {
                AboutScreen(onNavigateBack = { showNativeAIUser() })
            }
        }
    }

    private fun showNativeAICompany() {
        showingChatScreen = false
        showingAIUserScreen = false
        showingAICompanyScreen = true

        aiCompanyViewModel = ViewModelProvider(this).get(AICompanyViewModel::class.java)

        setContent {
            StarggleChatTheme {
                val toastMsg by aiCompanyViewModel.toastMessage.collectAsState()
                LaunchedEffect(toastMsg) {
                    toastMsg?.let {
                        Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show()
                        aiCompanyViewModel.clearToast()
                    }
                }
                AICompanyScreen(
                    viewModel = aiCompanyViewModel,
                    onNavigateBack = { showNativeAIUser() }
                )
            }
        }
    }

    // ── AIList 编辑角色/场景 ──

    private fun openAIListFromChat(roleId: String?, sceneId: String? = null) {
        aiListSource = "chat"
        openAIListScreenInternal(roleId, sceneId, chatUserId)
    }

    private fun openAIListFromUser() {
        aiListSource = "user"
        openAIListScreenInternal(null, null,getSavedUserId())
    }

    private fun openAIListFromItem(roleId: String?, userId: String, sceneId: String? = null) {
        aiListSource = "item"
        openAIListScreenInternal(roleId, sceneId, userId)
    }

    private fun openAIListScreenInternal(roleId: String? = null, sceneId: String? = null, userId: String) {
        showingAIListScreen = true
        aiListRoleId = roleId
        val listViewModel = ViewModelProvider(this).get(AIListViewModel::class.java)
        listViewModel.clearDeleteSuccess() // 防止上次删除后的残留状态导致秒回
        setContent {
            StarggleChatTheme {
                AIListScreen(
                    viewModel = listViewModel,
                    roleId = roleId,
                    sceneId = sceneId,
                    userId = userId,
                    onNavigateBack = { handleBackAction() },
                    onStartChat = { sid, rid, uid ->
                        navigateToNativeChat(uid, rid, sid, false)
                    },
                    onDeleteComplete = {
                        showingAIListScreen = false
                        aiItemViewModel.switchTab("personal")
                        aiItemViewModel.setPersonalSubTab("myRoles")
                        showNativeAIItem()
                    }
                )
            }
        }
    }

    // ── AIRoomItem 编辑/创建聊天室 ──
    private fun showNativeAIRoomItem(userId: String, roomId: String, sceneId: String? = null, editRoom: Boolean = false) {
        showingAIRoomItemScreen = true
        aiRoomItemRoomId = roomId
        aiRoomItemUserId = userId
        aiRoomItemEditRoom = editRoom
        if (sceneId != null) {
            aiRoomItemSceneId = sceneId
        }
        val vm = ViewModelProvider(this).get(AIRoomItemViewModel::class.java)
        setContent {
            StarggleChatTheme {
                AIRoomItemScreen(
                    viewModel = vm,
                    roomId = roomId,
                    sceneId = sceneId,
                    userId = userId,
                    editRoom = editRoom,
                    onNavigateBack = { handleBackAction() },
                    onNavigateToRoleSetting = { rid, uid ->
                        aiRoomItemRoomId = rid
                        aiRoomItemUserId = uid
                        showNativeAIRoomRoleSetting(rid, uid)
                    },
                    onStartChat = { rid, sid ->
                        showingAIRoomItemScreen = false
                        navigateToNativeAIRoom(userId, rid, sceneId = sid ?: "")
                    },
                    onRoomDeleted = {
                        showingAIRoomItemScreen = false
                        showNativeAIItem()
                    }
                )
            }
        }
    }

    // ── AIRoomRoleSetting 成员管理 ──
    private fun showNativeAIRoomRoleSetting(roomId: String, userId: String) {
        showingAIRoomRoleSettingScreen = true
        val vm = ViewModelProvider(this).get(AIRoomRoleSettingViewModel::class.java)
        setContent {
            StarggleChatTheme {
                AIRoomRoleSettingScreen(
                    viewModel = vm,
                    roomId = roomId,
                    userId = userId,
                    onNavigateBack = { handleBackAction() }
                )
            }
        }
    }

    // ==================== WebView 辅助（仅创建群聊等页面） ====================

    private fun loadWebView(url: String) {
        showingChatScreen = false
        val wv = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                }
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
            }

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {}
                override fun onPageFinished(view: WebView?, url: String?) {}
                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        Toast.makeText(this@MainActivity, AppLocale.string(R.string.common_page_load_failed), Toast.LENGTH_SHORT).show()
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url.toString()
                    // 拦截聊天链接
                    if (url.contains("/chat/ai-main") && url.contains("role_id=")) {
                        val uri = request?.url
                        val roleId = uri?.getQueryParameter("role_id")
                        val userIdFromUrl = uri?.getQueryParameter("user_id")
                        if (roleId != null) {
                            val finalUserId = userIdFromUrl ?: getSavedUserId()
                            navigateToNativeChat(finalUserId, roleId, null, true)
                            return true
                        }
                    }
                    if (url.contains("/chat/ai-room") && url.contains("room_id=")) {
                        val uri = request?.url
                        val roomId = uri?.getQueryParameter("room_id")
                        val userIdFromUrl = uri?.getQueryParameter("user_id")
                        val sceneIdFromUrl = uri?.getQueryParameter("scene_id") ?: ""
                        if (roomId != null) {
                            val finalUserId = userIdFromUrl ?: getSavedUserId()
                            navigateToNativeAIRoom(finalUserId, roomId, sceneId = sceneIdFromUrl)
                            return true
                        }
                    }
                    return false
                }
            }

            webChromeClient = createWebChromeClient()
            addJavascriptInterface(WebAppInterface(), "Android")
        }

        webView = wv
        setContentView(wv)
        wv.loadUrl(url)
    }

    // ==================== 文件操作回调 ====================
    override fun onExportCharacterCard() {
        lifecycleScope.launch {
            val success = chatViewModel.performExportCharacterCard(this@MainActivity)
            val msg = if (success) AppLocale.string(R.string.common_export_card_saved) else AppLocale.string(R.string.common_export_failed)
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onExportHistory() {
        lifecycleScope.launch {
            val success = chatViewModel.performExportHistory(this@MainActivity)
            val msg = if (success) AppLocale.string(R.string.common_export_history_saved) else AppLocale.string(R.string.common_export_failed)
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onImportHistory() {
        selectFile("application/json", REQUEST_IMPORT_HISTORY)
    }

    override fun onSelectBackgroundImage() {
        selectFile("image/*", REQUEST_BACKGROUND_IMAGE)
    }

    private fun selectFile(mimeType: String, requestCode: Int) {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
        }
        startActivityForResult(intent, requestCode)
    }

    // ==================== Activity 结果处理 ====================
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            FILE_CHOOSER_RESULT_CODE -> {
                fileUploadCallback?.let { callback ->
                    if (resultCode == Activity.RESULT_OK && data != null) {
                        val results = arrayOf(data.data ?: return@let)
                        callback.onReceiveValue(results)
                    } else {
                        callback.onReceiveValue(null)
                    }
                    fileUploadCallback = null
                    isPermissionRequestPending = false
                    pendingFileChooserParams = null
                }
            }
            REQUEST_IMPORT_HISTORY -> {
                if (resultCode == RESULT_OK && data != null) {
                    data.data?.let { uri -> chatViewModel.performImportHistory(uri, this) }
                }
            }
            REQUEST_BACKGROUND_IMAGE -> {
                if (resultCode == RESULT_OK && data != null) {
                    data.data?.let { uri ->
                        chatViewModel.performUploadBackground(uri, this)
                        chatViewModel.refreshBackgroundAfterUpload()
                    }
                }
            }
        }
    }

    // ==================== 权限处理（WebView 文件选择） ====================
    private fun checkStoragePermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasImage = checkSelfPermission(android.Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            val hasVideo = checkSelfPermission(android.Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            if (hasImage && hasVideo) {
                true
            } else {
                val list = mutableListOf<String>()
                if (!hasImage) list.add(android.Manifest.permission.READ_MEDIA_IMAGES)
                if (!hasVideo) list.add(android.Manifest.permission.READ_MEDIA_VIDEO)
                requestPermissions(list.toTypedArray(), 101)
                false
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
                true
            } else {
                requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 101)
                false
            }
        } else {
            true
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
        deviceId: Int
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults, deviceId)
        if (requestCode == 101) {
            val allGranted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (allGranted) {
                Toast.makeText(this, AppLocale.string(R.string.common_file_permission_granted), Toast.LENGTH_SHORT).show()
                if (isPermissionRequestPending && pendingFileChooserParams != null) {
                    Handler(Looper.getMainLooper()).postDelayed({
                        openFileChooserInternal(pendingFileChooserParams)
                    }, 300)
                }
            } else {
                Toast.makeText(this, AppLocale.string(R.string.common_file_permission_needed), Toast.LENGTH_LONG).show()
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = null
            }
            isPermissionRequestPending = false
            pendingFileChooserParams = null
        }
    }

    // ==================== WebView 文件选择器 ====================
    private fun createWebChromeClient(): WebChromeClient {
        return object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: WebChromeClient.FileChooserParams?
            ): Boolean {
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = filePathCallback

                if (isPermissionRequestPending) {
                    fileUploadCallback?.onReceiveValue(null)
                    fileUploadCallback = null
                    isPermissionRequestPending = false
                }

                if (!checkStoragePermission()) {
                    pendingFileChooserParams = fileChooserParams
                    isPermissionRequestPending = true
                    return true
                }

                return openFileChooserInternal(fileChooserParams)
            }

            // 兼容旧版 Android
            @Suppress("unused")
            fun openFileChooser(uploadMsg: ValueCallback<Uri>?, acceptType: String?) {
                openFileChooser(uploadMsg, acceptType, null)
            }

            @Suppress("unused")
            fun openFileChooser(uploadMsg: ValueCallback<Uri>?) {
                openFileChooser(uploadMsg, null, null)
            }

            @Suppress("unused")
            fun openFileChooser(uploadMsg: ValueCallback<Uri>?, acceptType: String?, capture: String?) {
                fileUploadCallback?.onReceiveValue(null)
                fileUploadCallback = uploadMsg?.let {
                    ValueCallback<Array<Uri>> { uris ->
                        uris?.firstOrNull()?.let { uri -> uploadMsg.onReceiveValue(uri) }
                    }
                }

                if (!checkStoragePermission()) {
                    isPermissionRequestPending = true
                    return
                }

                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                try {
                    startActivityForResult(intent, FILE_CHOOSER_RESULT_CODE)
                } catch (e: Exception) {
                    fileUploadCallback = null
                    Toast.makeText(this@MainActivity, AppLocale.string(R.string.common_file_picker_unavailable), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openFileChooserInternal(fileChooserParams: WebChromeClient.FileChooserParams?): Boolean {
        val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        return try {
            startActivityForResult(intent, FILE_CHOOSER_RESULT_CODE)
            true
        } catch (e: Exception) {
            fileUploadCallback?.onReceiveValue(null)
            fileUploadCallback = null
            Toast.makeText(this@MainActivity, AppLocale.string(R.string.common_file_picker_unavailable), Toast.LENGTH_SHORT).show()
            false
        }
    }

    // ==================== 返回键逻辑 ====================
    private fun handleBackAction() {
        when {
            showingAIListScreen -> {
                showingAIListScreen = false
                when (aiListSource) {
                    "chat" -> navigateToNativeChat(chatUserId, chatRoleId, chatViewModel.sceneId.value, false)
                    "item" -> showNativeAIItem()
                    else   -> showNativeAIUser()
                }
            }
            showingAIRoomRoleSettingScreen -> {
                showingAIRoomRoleSettingScreen = false
                showNativeAIRoomItem(aiRoomItemUserId, aiRoomItemRoomId, aiRoomItemSceneId, editRoom = aiRoomItemEditRoom)
            }
            showingBackupRestoreScreen -> {
                showingBackupRestoreScreen = false
                showNativeAIUser()
            }
            showingAboutScreen -> {
                showingAboutScreen = false
                showNativeAIUser()
            }
            showingAIRoomItemScreen -> {
                showingAIRoomItemScreen = false
                when (aiRoomItemSource) {
                    "room" -> navigateToNativeAIRoom(aiRoomItemUserId, aiRoomItemRoomId, sceneId = aiRoomItemSceneId ?: "")
                    "user" -> showNativeAIUser()
                    else   -> showNativeAIItem()
                }
            }
            showingAIUserScreen && isAIUserFromChat -> {
                isAIUserFromChat = false
                navigateToNativeChat(chatUserId, chatRoleId, chatViewModel.sceneId.value, false)
            }
            showingAIUserScreen && isAIUserFromAIRoom -> {
                isAIUserFromAIRoom = false
                navigateToNativeAIRoom(airRoomUserId, airRoomId, sceneId = airRoomSceneId)
            }
            showingAIRoomScreen -> {
                showingAIRoomScreen = false
                showNativeAIItem()
            }
            showingChatScreen -> showNativeAIItem()
            showingAIUserScreen -> showNativeAIItem()
            showingAIModelManageScreen -> showNativeAIUser()
            showingAICompanyScreen -> showNativeAIUser()
            else -> {
                // 若 WebView 存在且可后退，则后退；否则退到后台
                if (webView?.canGoBack() == true) {
                    webView?.goBack()
                } else {
                    moveTaskToBack(true)
                    Toast.makeText(this, AppLocale.string(R.string.common_moved_to_background), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ==================== 语言切换 ====================

    /** 读取并清除恢复标记（consume-once）。返回 token 或 null（停在根页）。 */
    private fun consumeNavRestoreToken(): String? {
        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        val token = prefs.getString(KEY_NAV_RESTORE_TOKEN, null)
        if (token != null) {
            prefs.edit().remove(KEY_NAV_RESTORE_TOKEN).apply()
        }
        return token
    }

    /**
     * 个人中心语言切换入口：写偏好 → 推送系统（Android 13+）→ 标记恢复位置 → 重建生效。
     * 已知限制：恢复仅回到个人中心，isAIUserFromChat 等来源标记丢失（返回键回根页）。
     */
    fun applyLanguageAndRecreate(tag: String) {
        AppLocaleConfig.setLanguage(tag)
        pushSystemApplicationLocales(tag)
        // 恢复标记写在重建触发之前：无论手动 recreate 还是系统重建，都由新实例消费一次
        getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_NAV_RESTORE_TOKEN, NAV_RESTORE_TOKEN_AI_USER)
            .apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android 13+：pushSystemApplicationLocales 已触发系统驱动的 Activity 重建
            // （manifest configChanges 不含 locale）。手动 recreate 会与之叠加成两次重建，
            // token 被第一次消费后第二次落回根页，故 33+ 交给系统重建。
            return
        }
        recreate()
    }

    /** Android 13+：与系统「应用语言」设置页单向同步；选「跟随系统」时清空系统覆盖。 */
    private fun pushSystemApplicationLocales(tag: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val lm = getSystemService(LocaleManager::class.java) ?: return
        lm.applicationLocales = when (tag) {
            AppLocaleConfig.LANG_ZH -> LocaleList.forLanguageTags("zh-CN")
            AppLocaleConfig.LANG_EN -> LocaleList.forLanguageTags("en")
            else -> LocaleList.getEmptyLocaleList()
        }
    }

    // ==================== 辅助方法 ====================
    private fun getSavedUserId(): String {
        val prefs = getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
        return prefs.getString("userId", "") ?: ""
    }

    inner class WebAppInterface {
        @android.webkit.JavascriptInterface
        fun goBack() {
            runOnUiThread { handleBackAction() }
        }
        @android.webkit.JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread { Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        fileUploadCallback?.onReceiveValue(null)
    }
}