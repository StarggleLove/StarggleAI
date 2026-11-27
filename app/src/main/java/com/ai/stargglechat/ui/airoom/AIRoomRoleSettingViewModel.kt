package com.ai.stargglechat.ui.airoom

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.R
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.service.PersonaExtractionService
import com.ai.stargglechat.data.service.RoomRoleSettingsService
import com.ai.stargglechat.network.service.DeepSeekService
import com.ai.stargglechat.ui.util.ImagePathResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AIRoomRoleSettingViewModel(application: Application) : AndroidViewModel(application) {
	private val db: AppDatabase = StarggleChatApp.getDatabase()

	private val roleCardRepo = RoleCardRepository(db.roleCardDao())
	private val roomCardRepo = RoomCardRepository(db.roomCardDao())
	private val roomMemberRepo = RoomMemberRepository(db.roomMemberDao())

	private val roomCardSceneRepo = RoomCardSceneRepository(db.roomCardSceneDao())

	private val llmConfigResolver = com.ai.stargglechat.network.llm.LlmConfigResolver(db)
	private val deepSeekService = DeepSeekService()
	private val personaExtractionService by lazy {
		PersonaExtractionService(deepSeekService, llmConfigResolver)
	}

	private val roomRoleSettingsService = RoomRoleSettingsService(
		roleCardRepo, roomCardRepo, roomMemberRepo
	)

	// ===== UI 状态 =====
	private val _availableRoles = MutableStateFlow<List<RoleCardEntity>>(emptyList())
	val availableRoles: StateFlow<List<RoleCardEntity>> = _availableRoles

	private val _selectedRoles = MutableStateFlow<List<RoleCardEntity>>(emptyList())
	val selectedRoles: StateFlow<List<RoleCardEntity>> = _selectedRoles

	private val _isLoading = MutableStateFlow(false)
	val isLoading: StateFlow<Boolean> = _isLoading

	private val _toastMessage = MutableStateFlow<String?>(null)
	val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

	private var initialAvailableRoles: List<RoleCardEntity> = emptyList()
	private var searchJob: Job? = null

	var roomId: String = ""
	var userId: String = ""

	fun clearToast() {
		_toastMessage.value = null
	}

	fun loadData(roomId: String, userId: String) {
		this.roomId = roomId
		this.userId = userId

		viewModelScope.launch {
			_isLoading.value = true
			try {
				// Load both lists in parallel
				val allRolesResult = roomRoleSettingsService.getRoleCardList()
				val selectedResult = roomRoleSettingsService.getRoomRoleCardList(roomId, userId)

				val allRoles = allRolesResult.getOrDefault(emptyList())
				val selected = selectedResult.getOrDefault(emptyList())

				_selectedRoles.value = selected.map { it.copy(roleHeadImg = ImagePathResolver.resolve(getApplication(),it.roleHeadImg)) }
				initialAvailableRoles = allRoles.map { it.copy(roleHeadImg = ImagePathResolver.resolve(getApplication(),it.roleHeadImg)) }

				// Filter out already selected roles
				val selectedIds = selected.map { it.roleId }.toSet()
				_availableRoles.value = initialAvailableRoles.filter { it.roleId !in selectedIds }
			} catch (e: Exception) {
				_toastMessage.value = AppLocale.string(R.string.room_data_load_failed_detail, e.message)
			} finally {
				_isLoading.value = false
			}
		}
	}

	fun searchRoles(keyword: String) {
		searchJob?.cancel()
		if (keyword.isBlank()) {
			// Restore from initial data
			val selectedIds = _selectedRoles.value.map { it.roleId }.toSet()
			_availableRoles.value = initialAvailableRoles.filter { it.roleId !in selectedIds }
			return
		}

		searchJob = viewModelScope.launch {
			delay(300) // debounce
			try {
				val result = roomRoleSettingsService.getRoleCardList(
					roleName = keyword
				)
				val searchResults = result.getOrDefault(emptyList()).map { it.copy(roleHeadImg = ImagePathResolver.resolve(getApplication(),it.roleHeadImg)) }
				val selectedIds = _selectedRoles.value.map { it.roleId }.toSet()
				_availableRoles.value = searchResults.filter { it.roleId !in selectedIds }
			} catch (e: Exception) {
				_toastMessage.value = AppLocale.string(R.string.room_search_failed_detail, e.message)
			}
		}
	}

	fun addRoles(roleIds: List<String>) {
		// 先解析待添加角色再动状态：未命中时提前返回，不能先清空已有选择再返回
		//（会导致 UI 显示 0/1 而 DB 仍是旧角色，状态脱节）
		// 只保留第一个待添加的角色（最多1个）
		val actualAdd = _availableRoles.value.filter { it.roleId in roleIds }.take(1)
		if (actualAdd.isEmpty()) return

		// 替换模式：已有角色时先移除再添加新角色
		val removed = _selectedRoles.value.toList()
		val actualAddIds = actualAdd.map { it.roleId }.toSet()

		_availableRoles.value = (_availableRoles.value.filter { it.roleId !in actualAddIds } + removed).distinctBy { it.roleId }
		_selectedRoles.value = actualAdd
		// Sync initial data：新加入的移出初始池；被替换下来的回补初始池
		//（否则搜索清空关键词恢复列表时该角色永久消失）
		initialAvailableRoles = (initialAvailableRoles.filter { it.roleId !in actualAddIds } + removed).distinctBy { it.roleId }

		autoSave()
	}

	fun removeRoles(roleIds: List<String>) {
		val toRemove = _selectedRoles.value.filter { it.roleId in roleIds }
		if (toRemove.isEmpty()) return
		_selectedRoles.value = _selectedRoles.value.filter { it.roleId !in roleIds }
		_availableRoles.value = _availableRoles.value + toRemove
		// Sync initial data
		initialAvailableRoles = initialAvailableRoles + toRemove

		// room_member_scene_data 表已废弃

		// 删到 0 也必须落库（saveRoomRoles 对空列表会清空全部成员），
		// 否则 UI 显示 0 个角色而 DB 仍是旧角色，下次进入界面状态脱节
		persistConfiguration()
	}

	private fun autoSave() {
		if (_selectedRoles.value.size < 1) return
		persistConfiguration()
	}

	fun saveConfiguration() {
		if (_selectedRoles.value.size < 1) {
			_toastMessage.value = AppLocale.string(R.string.room_need_one_role_to_save)
			return
		}
		persistConfiguration()
	}

	private fun persistConfiguration() {
		viewModelScope.launch {
			_isLoading.value = true
			try {
				val result = roomRoleSettingsService.saveRoomRoles(
					roomId = roomId,
					userId = userId,
					roleIds = _selectedRoles.value.map { it.roleId }
				)
				result.onSuccess {
					_toastMessage.value = AppLocale.string(R.string.room_config_save_success)
					// room_member_scene_data 表已废弃，角色数据由 RoomMapRoleInfoEntity 统一管理
				}.onFailure { e ->
					_toastMessage.value = AppLocale.string(R.string.room_config_save_failed_detail, e.message)
				}
			} catch (e: Exception) {
				_toastMessage.value = AppLocale.string(R.string.room_config_save_failed_detail, e.message)
			} finally {
				_isLoading.value = false
			}
		}
	}
}
