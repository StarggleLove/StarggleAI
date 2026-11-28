package com.ai.stargglechat.ui.company

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.R
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.model.CompanyFullInfo
import com.ai.stargglechat.data.repository.AiModelInfoRepository
import com.ai.stargglechat.data.repository.CompanyInfoRepository
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.services.CompanyManageService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AICompanyViewModel(application: Application) : AndroidViewModel(application) {

    // 数据库实例
    private val db: AppDatabase = StarggleChatApp.getDatabase()

    // Repository
    private val aiModelRepo = AiModelInfoRepository(db.aiModelInfoDao())
    private val companyRepo = CompanyInfoRepository(db.companyInfoDao(), aiModelRepo, db)

    // 业务 Service
    private val companyService = CompanyManageService(companyRepo, aiModelRepo)

    // 本地持久化
    private val prefs = getApplication<Application>().getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    /** 加密的用户ID（界面显示等场景使用） */
    val userId: String get() = prefs.getString("userId", "") ?: ""


    // ── UI 状态 ──
    private val _companyList = MutableStateFlow<List<CompanyFullInfo>>(emptyList())
    val companyList: StateFlow<List<CompanyFullInfo>> = _companyList.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _showEditDialog = MutableStateFlow(false)
    val showEditDialog: StateFlow<Boolean> = _showEditDialog.asStateFlow()

    private val _editingCompany = MutableStateFlow<CompanyFullInfo?>(null)
    val editingCompany: StateFlow<CompanyFullInfo?> = _editingCompany.asStateFlow()

    private val _showDeleteDialog = MutableStateFlow(false)
    val showDeleteDialog: StateFlow<Boolean> = _showDeleteDialog.asStateFlow()

    private val _deletingCompany = MutableStateFlow<CompanyFullInfo?>(null)
    val deletingCompany: StateFlow<CompanyFullInfo?> = _deletingCompany.asStateFlow()

    init {
        loadCompanies()
    }

    /**
     * 加载运营商列表
     */
    fun loadCompanies() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                // 单机版首次使用时给一条可编辑的默认运营商，避免下拉框为空
                companyService.ensureDefaultCompanies(userId)
                val result = companyService.getCompanyList(userId)
                if (result.isSuccess) {
                    val entities = result.getOrDefault(emptyList())
                    // 实体中的 apiKey 已由 Service 层掩码
                    _companyList.value = entities.map { entity ->
                        CompanyFullInfo(
                            comId = entity.comId,
                            comName = entity.comName,
                            comUrl = entity.comUrl,
                            apiKey = entity.apiKey
                        )
                    }
                } else {
                    _toastMessage.value = AppLocale.string(R.string.company_load_failed_detail, result.exceptionOrNull()?.message ?: "")
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.company_load_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun openAddDialog() {
        _editingCompany.value = null
        _showEditDialog.value = true
    }

    fun openEditDialog(company: CompanyFullInfo) {
        _editingCompany.value = company
        _showEditDialog.value = true
    }

    fun closeEditDialog() {
        _showEditDialog.value = false
    }

    /**
     * 保存运营商（新增 / 更新）
     */
    fun saveCompany(comName: String, comUrl: String, apiKey: String) {
        if (comName.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.company_name_required)
            return
        }
        if (comUrl.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.company_url_required)
            return
        }
        if (apiKey.isBlank()) {
            _toastMessage.value = AppLocale.string(R.string.company_api_key_required)
            return
        }

        viewModelScope.launch {
            _isLoading.value = true
            try {
                val comId = _editingCompany.value?.comId
                val result = companyService.saveOrUpdateCompany(
                    userId = userId,
                    comId = comId,
                    comName = comName,
                    comUrl = comUrl,
                    apiKey = apiKey
                )
                if (result.isSuccess) {
                    _toastMessage.value = if (comId != null) {
                        AppLocale.string(R.string.company_updated)
                    } else {
                        AppLocale.string(R.string.company_added)
                    }
                    closeEditDialog()
                    loadCompanies()
                } else {
                    _toastMessage.value = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.common_save_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.common_save_failed_detail, e.message ?: "")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun confirmDelete(company: CompanyFullInfo) {
        _deletingCompany.value = company
        _showDeleteDialog.value = true
    }

    fun cancelDelete() {
        _showDeleteDialog.value = false
        _deletingCompany.value = null
    }

    fun executeDelete() {
        val company = _deletingCompany.value ?: return
        viewModelScope.launch {
            try {
                val result = companyService.deleteCompany(userId, company.comId)
                if (result.isSuccess) {
                    _toastMessage.value = AppLocale.string(R.string.company_deleted)
                    loadCompanies()
                } else {
                    _toastMessage.value = result.exceptionOrNull()?.message ?: AppLocale.string(R.string.common_delete_failed)
                }
            } catch (e: Exception) {
                _toastMessage.value = AppLocale.string(R.string.company_delete_failed_detail, e.message ?: "")
            } finally {
                cancelDelete()
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }
}