package com.ai.stargglechat.ui.modelmanage

import android.app.Application
import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.R
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.model.CompanyInfo
import com.ai.stargglechat.data.model.ModelInfo
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.service.AiModelInfoService
import com.ai.stargglechat.data.service.ChatTTSService
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.services.CompanyManageService
import com.ai.stargglechat.services.tts.TTSManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class AIModelManageViewModel(application: Application) : AndroidViewModel(application) {

    // ── 数据库 ──
    private val db: AppDatabase = StarggleChatApp.getDatabase()

    // ── Repository 层 ──
    private val aiModelRepo = AiModelInfoRepository(db.aiModelInfoDao())
    private val companyRepo = CompanyInfoRepository(db.companyInfoDao(), aiModelRepo, db)
    private val userInfoRepo = UserInfoRepository(db.userInfoDao())
    private val roleCardRepo = RoleCardRepository(db.roleCardDao())
    private val roleTTSVoiceRepo = RoleTTSVoiceRepository(db.roleTTSVoiceDao())
    private val ttsTaskRepo = TTSTaskRepository(db.ttsTaskDao())
    private val purposeModelRepo = AiPurposeModelRepository(db.aiPurposeModelDao())

    // ── 业务 Service ──
    private val companyService = CompanyManageService(companyRepo, aiModelRepo)
    private val aiModelService = AiModelInfoService(aiModelRepo, companyRepo)
    private val ttsManager by lazy {
        TTSManager(
            ttsTaskRepo, roleTTSVoiceRepo, aiModelRepo,
            companyRepo, userInfoRepo, roleCardRepo
        )
    }
    private val chatTTSService by lazy { ChatTTSService(ttsManager) }

    private val prefs = getApplication<Application>().getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
    val userId: String get() = prefs.getString("userId", "") ?: ""

    private suspend fun getDecryptedUserId(): String = userId

    /** 自由冒险模式下分路页只展示主叙事 + 回合导演。 */
    val freeAdventureModeEnabled: Boolean = com.ai.stargglechat.data.util.SwitchUtils.freeAdventureModeEnabled

    // ── UI 状态 ──
    private val _companyList = MutableStateFlow<List<CompanyInfo>>(emptyList())
    val companyList: StateFlow<List<CompanyInfo>> = _companyList.asStateFlow()

    private val _textModels = MutableStateFlow<List<ModelInfo>>(emptyList())
    val textModels: StateFlow<List<ModelInfo>> = _textModels.asStateFlow()

    private val _voiceModels = MutableStateFlow<List<ModelInfo>>(emptyList())
    val voiceModels: StateFlow<List<ModelInfo>> = _voiceModels.asStateFlow()

    /** purpose -> ai_model_id；未出现的 purpose 表示跟随当前启用模型。 */
    private val _purposeBindings = MutableStateFlow<Map<String, String>>(emptyMap())
    val purposeBindings: StateFlow<Map<String, String>> = _purposeBindings.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val _showEditDialog = MutableStateFlow(false)
    val showEditDialog: StateFlow<Boolean> = _showEditDialog.asStateFlow()

    private val _editType = MutableStateFlow("text")
    val editType: StateFlow<String> = _editType.asStateFlow()

    private val _editingModel = MutableStateFlow<ModelInfo?>(null)
    val editingModel: StateFlow<ModelInfo?> = _editingModel.asStateFlow()

    private val _showDeleteDialog = MutableStateFlow(false)
    val showDeleteDialog: StateFlow<Boolean> = _showDeleteDialog.asStateFlow()

    private val _deletingModel = MutableStateFlow<ModelInfo?>(null)
    val deletingModel: StateFlow<ModelInfo?> = _deletingModel.asStateFlow()

    // 语音试听
    private val _showPreviewDialog = MutableStateFlow(false)
    val showPreviewDialog: StateFlow<Boolean> = _showPreviewDialog.asStateFlow()

    private val _previewModel = MutableStateFlow<ModelInfo?>(null)
    val previewModel: StateFlow<ModelInfo?> = _previewModel.asStateFlow()

    private val _previewPlaying = MutableStateFlow(false)
    val previewPlaying: StateFlow<Boolean> = _previewPlaying.asStateFlow()

    // 空串哨兵=初始 idle 态：构造期取串会跨 recreate（ViewModelStore 存活）过期，
    // idle 文案由 UI 组合期按当前 locale 渲染（见 AIModelManageScreen ifEmpty 分支）
    private val _previewStatus = MutableStateFlow("")
    val previewStatus: StateFlow<String> = _previewStatus.asStateFlow()

    private val _previewVoiceTone = MutableStateFlow("female-warm")
    val previewVoiceTone: StateFlow<String> = _previewVoiceTone.asStateFlow()

    private val _previewSpeed = MutableStateFlow(1.0f)
    val previewSpeed: StateFlow<Float> = _previewSpeed.asStateFlow()

    private val _previewPitch = MutableStateFlow(0)
    val previewPitch: StateFlow<Int> = _previewPitch.asStateFlow()

    fun setPreviewVoiceTone(tone: String) { _previewVoiceTone.value = tone }
    fun setPreviewSpeed(speed: Float) { _previewSpeed.value = speed }
    fun setPreviewPitch(pitch: Int) { _previewPitch.value = pitch }

    // 新增：远程获取模型列表的状态
    private val _fetchedModels = MutableStateFlow<List<String>>(emptyList())
    val fetchedModels: StateFlow<List<String>> = _fetchedModels.asStateFlow()

    private val _fetchingModels = MutableStateFlow(false)
    val fetchingModels: StateFlow<Boolean> = _fetchingModels.asStateFlow()

    private val _fetchError = MutableStateFlow<String?>(null)
    val fetchError: StateFlow<String?> = _fetchError.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var previewAudioFile: File? = null

    init {
        loadCompanies()
        loadModels()
    }

    fun refreshData() {
        loadCompanies()
        loadModels()
        loadPurposeBindings()
    }

    // ── 运营商列表 ──
    fun loadCompanies() {
        viewModelScope.launch {
            try {
                val userId = getDecryptedUserId()
                val result = companyService.getCompanyList(userId)
                if (result.isSuccess) {
                    val entities = result.getOrDefault(emptyList())
                    if (entities.isEmpty()) {
                        // 运营商列表为空，初始化一条可编辑的默认运营商
                        companyService.ensureDefaultCompanies(userId)
                        // 重新加载
                        val retryResult = companyService.getCompanyList(userId)
                        if (retryResult.isSuccess) {
                            val retryEntities = retryResult.getOrDefault(emptyList())
                            _companyList.value = retryEntities.map { entity ->
                                CompanyInfo(
                                    comId = entity.comId,
                                    comName = entity.comName
                                )
                            }
                        }
                    } else {
                        _companyList.value = entities.map { entity ->
                            CompanyInfo(
                                comId = entity.comId,
                                comName = entity.comName
                            )
                        }
                    }
                } else {
                    _toastMessage.value = AppLocale.string(R.string.model_load_providers_failed_detail, result.exceptionOrNull()?.message ?: "")
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.model_load_providers_failed_detail, e.message ?: "")
            }
        }
    }

    // ── 模型列表 ──
    fun loadModels() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val list = aiModelService.getModelList(userId = userId)
                val all = list.map { mapToModelInfo(it) }
                _textModels.value = all.filter { it.aiModelType != "2" }
                _voiceModels.value = all.filter { it.aiModelType == "2" }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.model_load_models_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    private fun mapToModelInfo(map: Map<String, Any?>): ModelInfo {
        android.util.Log.d("ModelDebug", "raw entity map: $map")
        return ModelInfo(
            aiModelId = map["aiModelId"] as? String ?: "",
            comId = map["comId"] as? String ?: "",
            comName = map["comName"] as? String,
            aiModelName = map["aiModelName"] as? String ?: "",
            aiModelType = map["aiModelType"] as? String ?: "0",
            isUsing = map["isUsing"] as? String ?: "0",
            extraConfig = map["extraConfig"] as? String
        )
    }

    // ── 分路模型绑定 ──
    fun loadPurposeBindings() {
        viewModelScope.launch {
            try {
                reloadPurposeBindings()
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.model_load_bindings_failed_detail, e.message ?: "")
            }
        }
    }

    /**
     * @param aiModelId null/空白 = 解绑，恢复跟随 is_using='1' 的当前启用模型
     */
    fun setPurposeBinding(purpose: String, aiModelId: String?) {
        viewModelScope.launch {
            try {
                if (aiModelId.isNullOrBlank()) {
                    purposeModelRepo.unbind(userId, purpose)
                } else {
                    purposeModelRepo.bind(userId, purpose, aiModelId)
                }
                reloadPurposeBindings()
                _toastMessage.value = if (aiModelId.isNullOrBlank()) {
                    AppLocale.string(R.string.model_binding_reset)
                } else {
                    AppLocale.string(R.string.model_binding_saved)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.model_save_binding_failed_detail, e.message ?: "")
            }
        }
    }

    fun clearPurposeBindings() {
        viewModelScope.launch {
            try {
                purposeModelRepo.clear(userId)
                _purposeBindings.value = emptyMap()
                _toastMessage.value = AppLocale.string(R.string.model_bindings_reset_all)
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.model_reset_bindings_failed_detail, e.message ?: "")
            }
        }
    }

    private suspend fun reloadPurposeBindings() {
        _purposeBindings.value = purposeModelRepo.getAll(userId)
            .associate { it.purpose to it.aiModelId }
    }

    fun selectTab(index: Int) { _selectedTab.value = index }

    fun openAddDialog(type: String) {
        _editType.value = type
        _editingModel.value = null
        _showEditDialog.value = true
        // 清空已获取的远程模型列表
        _fetchedModels.value = emptyList()
        _fetchError.value = null
    }

    fun openEditDialog(model: ModelInfo) {
        _editType.value = if (model.aiModelType == "2") "voice" else "text"
        _editingModel.value = model
        _showEditDialog.value = true
    }

    fun closeEditDialog() { _showEditDialog.value = false }

    // ── 远程获取模型列表 ──
    /**
     * @param comId 运营商ID
     * @param userApiKey 用户输入的密钥；如果为 null 或空，则尝试从数据库获取
     */
    fun fetchModels(comId: String, userApiKey: String?, showErrorToast: Boolean = true) {
        if (comId.isBlank() || comId == "edge_tts") {
            _fetchedModels.value = emptyList()
            return
        }
        viewModelScope.launch {
            _fetchingModels.value = true
            _fetchError.value = null
            try {
                withContext(Dispatchers.IO) {
                    // 获取运营商的 comUrl
                    val company = companyRepo.getById(comId)
                        ?: throw IllegalStateException(AppLocale.string(R.string.model_provider_not_found))
                    val url = company.comUrl.trimEnd('/') + "/models"
                    AppLogger.d("AIModelManageVM", "fetchModels request url: $url")

                    // 确定使用的 API Key
                    val finalApiKey = if (!userApiKey.isNullOrBlank()) userApiKey else company.apiKey
                    if (finalApiKey.isBlank()) {
                        throw IllegalStateException(AppLocale.string(R.string.model_api_key_missing))
                    }

                    val isStarggle = url.lowercase().contains("starggle")||company.comName.lowercase().contains("starggle")
                    val connection = URL(url).openConnection() as HttpURLConnection
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.setRequestProperty("Authorization", "Bearer $finalApiKey")
                    connection.requestMethod = if (isStarggle) "POST" else "GET"
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 15_000
                    if (isStarggle) {
                        connection.doOutput = true
                        connection.outputStream.use { os ->
                            os.write("{}".toByteArray())
                        }
                    }

                    val responseCode = connection.responseCode
                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        // 读取错误响应体获取更多信息
                        val errorBody = try {
                            connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                        } catch (_: Exception) { "" }
                        val errorMsg = AppLocale.string(R.string.model_request_failed_code, responseCode) +
                                if (errorBody.isNotBlank()) AppLocale.string(R.string.model_error_detail_suffix, errorBody) else ""
                        throw RuntimeException(errorMsg)
                    }

                    val responseText = connection.inputStream.bufferedReader().use { it.readText() }
                    AppLogger.d("AIModelManageVM", "fetchModels response: ${responseText.take(500)}")
                    val json = JSONObject(responseText)

                    // 兼容多种 API 响应格式:
                    //   OpenAI:  {"object": "list", "data": [{"id": "gpt-4", ...}, ...]}
                    //   部分国产: {"models": [{"id": "...", ...}, ...]}
                    //   有些:    {"data": [{"id": "...", ...}, ...]}
                    val models = mutableListOf<String>()
                    val dataArray = json.optJSONArray("data")
                    val modelsArray = json.optJSONArray("models")

                    val sourceArray = when {
                        dataArray != null && dataArray.length() > 0 -> dataArray
                        modelsArray != null && modelsArray.length() > 0 -> modelsArray
                        else -> null
                    }

                    if (sourceArray != null) {
                        for (i in 0 until sourceArray.length()) {
                            val item = sourceArray.optJSONObject(i) ?: continue
                            // 先取 "id", 没有则取 "name", 再没有则取 "model"
                            val modelId = item.optString("id", "")
                                .ifBlank { item.optString("name", "") }
                                .ifBlank { item.optString("model", "") }
                            if (modelId.isNotBlank()) {
                                models.add(modelId)
                            }
                        }
                    }

                    if (models.isEmpty()) {
                        val errorMsg = AppLocale.string(R.string.model_parse_no_models, responseText.take(200))
                        AppLogger.w("AIModelManageVM", errorMsg)
                        throw RuntimeException(errorMsg)
                    }

                    // 根据编辑类型过滤模型列表
                    val filtered = when (_editType.value) {
                        "voice" -> models.filter { it.contains("tts", ignoreCase = true) }
                        "text" -> models.filter {
                            !it.contains("image", ignoreCase = true) &&
                                    !it.contains("tts", ignoreCase = true)
                        }
                        else -> models
                    }
                    _fetchedModels.value = filtered
                }
            } catch (e: Exception) {
                _fetchError.value = e.message ?: AppLocale.string(R.string.model_fetch_failed)
                _fetchedModels.value = emptyList()
                if (showErrorToast) {
                    _toastMessage.value = AppLocale.string(R.string.model_fetch_list_failed_detail, e.message ?: "")
                }
            } finally {
                _fetchingModels.value = false
            }
        }
    }

    // ── 保存模型（本地 + 可选更新密钥） ──
    fun saveModel(comId: String, modelName: String, apiKey: String = "") {
        if (modelName.isBlank()) { _toastMessage.value = AppLocale.string(R.string.model_name_required); return }
        if (comId.isBlank()) { _toastMessage.value = AppLocale.string(R.string.model_provider_required); return }

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val type = _editType.value
                val editing = _editingModel.value
                val result = aiModelService.saveOrUpdateModel(
                    userId = userId,
                    aiModelId = editing?.aiModelId,
                    comId = comId,
                    aiModelName = modelName,
                    isUsing = editing?.isUsing ?: "0",
                    isThink = "0",
                    aiModelType = if (type == "voice") "2" else "0"
                )
                val msg = result["message"] as? String ?: AppLocale.string(R.string.model_op_success)
                _toastMessage.value = msg
                closeEditDialog()
                loadModels()

                // 如果填写了 API Key 且不是 edge_tts，则更新运营商密钥
                if (apiKey.isNotBlank() && comId != "edge_tts") {
                    try {
                        val userIdDec = getDecryptedUserId()
                        companyRepo.updateCompany(
                            comId = comId,
                            userId = userIdDec,
                            apiKey = apiKey
                        )
                    } catch (e: Exception) {
                        _toastMessage.value = AppLocale.string(R.string.model_key_update_failed_detail, e.message ?: "")
                    }
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_save_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    // ── 启用/停用模型 ──
    fun toggleUsingModel(model: ModelInfo, use: Boolean) {
        viewModelScope.launch {
            try {
                val result = aiModelService.saveOrUpdateModel(
                    userId = userId,
                    aiModelId = model.aiModelId,
                    comId = null,
                    aiModelName = null,
                    isUsing = if (use) "1" else "0",
                    isThink = null,
                    aiModelType = model.aiModelType
                )
                _toastMessage.value = if (use) {
                    AppLocale.string(R.string.model_switched_to_current)
                } else {
                    AppLocale.string(R.string.model_deactivated_toast)
                }
                loadModels()
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.model_op_failed_detail, e.message ?: "")
            }
        }
    }

    fun confirmDelete(model: ModelInfo) {
        _deletingModel.value = model
        _showDeleteDialog.value = true
    }

    fun cancelDelete() {
        _showDeleteDialog.value = false
        _deletingModel.value = null
    }

    fun executeDelete() {
        val model = _deletingModel.value ?: return
        viewModelScope.launch {
            try {
                aiModelService.deleteModel(userId, model.aiModelId)
                _toastMessage.value = AppLocale.string(R.string.model_deleted)
                loadModels()
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.model_delete_failed_detail, e.message ?: "")
            } finally {
                cancelDelete()
            }
        }
    }

    // ── 语音试听 ──
    fun openPreview(model: ModelInfo) {
        _previewModel.value = model
        _previewPlaying.value = false
        _previewStatus.value = AppLocale.string(R.string.model_preview_status_idle)
        try {
            model.extraConfig?.let {
                JSONObject(it).apply {
                    _previewVoiceTone.value = optString("voiceTone", "female-warm")
                    _previewSpeed.value = optDouble("speed", 1.0).toFloat()
                    _previewPitch.value = optInt("pitch", 0)
                }
            } ?: run {
                _previewVoiceTone.value = "female-warm"
                _previewSpeed.value = 1.0f
                _previewPitch.value = 0
            }
        } catch (_: Exception) {
            _previewVoiceTone.value = "female-warm"
            _previewSpeed.value = 1.0f
            _previewPitch.value = 0
        }
        stopPreviewAudio()
        _showPreviewDialog.value = true
    }

    fun closePreview() {
        stopPreviewAudio()
        _showPreviewDialog.value = false
    }

    fun togglePreviewPlay() {
        if (_previewPlaying.value) {
            stopPreviewAudio()
            _previewPlaying.value = false
            _previewStatus.value = AppLocale.string(R.string.model_preview_stopped)
        } else {
            startPreviewAudio()
        }
    }

    private fun stopPreviewAudio() {
        mediaPlayer?.apply {
            if (isPlaying) stop()
            release()
        }
        mediaPlayer = null
        previewAudioFile?.delete()
        previewAudioFile = null
    }

    private fun startPreviewAudio() {
        val model = _previewModel.value ?: return
        viewModelScope.launch {
            _previewPlaying.value = true
            _previewStatus.value = AppLocale.string(R.string.model_preview_synthesizing)
            try {
                val (audioData, _, error) = chatTTSService.synthesize(
                    text = AppLocale.string(R.string.model_preview_sample_text),
                    userIdEnc = userId,
                    roleId = "",
                    messageId = null,
                    voiceId = _previewVoiceTone.value,
                    provider = model.comName,
                    speed = _previewSpeed.value.toDouble(),
                    audioFormat = "mp3"
                )
                if (audioData == null || error.isNotEmpty()) {
                    _previewPlaying.value = false
                    _previewStatus.value = AppLocale.string(R.string.model_preview_synthesize_failed_value, error)
                    _toastMessage.value = AppLocale.string(R.string.model_tts_failed_detail, error)
                    return@launch
                }

                val file = File(getApplication<Application>().cacheDir, "preview_${System.currentTimeMillis()}.mp3")
                withContext(Dispatchers.IO) { file.writeBytes(audioData) }
                previewAudioFile = file

                withContext(Dispatchers.Main) {
                    mediaPlayer = MediaPlayer().apply {
                        setDataSource(getApplication(), Uri.fromFile(file))
                        setOnPreparedListener { mp ->
                            mp.start()
                            _previewStatus.value = AppLocale.string(R.string.model_preview_playing)
                        }
                        setOnCompletionListener {
                            _previewPlaying.value = false
                            _previewStatus.value = AppLocale.string(R.string.model_preview_finished)
                            release()
                            mediaPlayer = null
                        }
                        setOnErrorListener { _, _, _ ->
                            _previewPlaying.value = false
                            _previewStatus.value = AppLocale.string(R.string.model_play_failed)
                            _toastMessage.value = AppLocale.string(R.string.model_audio_play_failed)
                            false
                        }
                        prepareAsync()
                    }
                }
            } catch (e: Exception) {
                _previewPlaying.value = false
                _previewStatus.value = AppLocale.string(R.string.model_preview_synthesize_failed_value, e.message ?: "")
                _toastMessage.value = AppLocale.string(R.string.model_tts_failed_detail, e.message ?: "")
            }
        }
    }

    fun clearToast() { _toastMessage.value = null }

    fun getCompanyName(comId: String): String {
        return _companyList.value.find { it.comId == comId }?.comName ?: comId
    }

    override fun onCleared() {
        super.onCleared()
        mediaPlayer?.release()
        previewAudioFile?.delete()
    }
}