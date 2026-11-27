package com.ai.stargglechat.ui.backup

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ai.stargglechat.R
import com.ai.stargglechat.StarggleChatApp
import com.ai.stargglechat.config.AppLocale
import com.ai.stargglechat.data.backup.BackupProgress
import com.ai.stargglechat.data.backup.FullBackupService
import com.ai.stargglechat.data.backup.work.WorkBackupService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RoomOption(
    val roomId: String,
    val name: String
)

class BackupRestoreViewModel(application: Application) : AndroidViewModel(application) {

    private val db = StarggleChatApp.getDatabase()
    private val identityStore = StarggleChatApp.instance.identityStore

    private val service = FullBackupService(
        context = application,
        db = db,
        identityStore = identityStore
    )
    private val workService = WorkBackupService(
        context = application,
        db = db,
        identityStore = identityStore
    )

    private val _rooms = MutableStateFlow<List<RoomOption>>(emptyList())
    val rooms: StateFlow<List<RoomOption>> = _rooms.asStateFlow()

    private val _isWorking = MutableStateFlow(false)
    val isWorking: StateFlow<Boolean> = _isWorking.asStateFlow()

    private val _progress = MutableStateFlow<BackupProgress?>(null)
    val progress: StateFlow<BackupProgress?> = _progress.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _restoreCompleted = MutableStateFlow(false)
    val restoreCompleted: StateFlow<Boolean> = _restoreCompleted.asStateFlow()

    /** 恢复前由 Activity 注入：停止在途流式回复，避免事务提交后被后台写回脏数据。 */
    var onBeforeRestore: (() -> Unit)? = null

    fun checkEncrypted(uri: Uri, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val encrypted = service.isEncrypted(uri)
            onResult(encrypted)
        }
    }

    fun exportFull(uri: Uri, password: String?, includeImages: Boolean) {
        if (_isWorking.value) return
        viewModelScope.launch {
            _isWorking.value = true
            _progress.value = BackupProgress(AppLocale.string(R.string.backup_progress_preparing_export))
            val result = service.exportFull(
                uri = uri,
                password = password?.takeIf { it.isNotBlank() }?.toCharArray(),
                includeImages = includeImages
            ) { _progress.value = it }

            result.onSuccess {
                _toastMessage.value = AppLocale.string(R.string.backup_export_success)
            }.onFailure {
                _toastMessage.value = AppLocale.string(
                    R.string.backup_export_failed_detail,
                    it.message ?: AppLocale.string(R.string.backup_unknown_error)
                )
            }
            _progress.value = null
            _isWorking.value = false
        }
    }

    fun restoreFull(uri: Uri, password: String?) {
        if (_isWorking.value) return
        viewModelScope.launch {
            _isWorking.value = true
            _progress.value = BackupProgress(AppLocale.string(R.string.backup_progress_preparing_restore))
            onBeforeRestore?.invoke()

            val result = service.restoreFull(
                uri = uri,
                password = password?.takeIf { it.isNotBlank() }?.toCharArray()
            ) { _progress.value = it }

            result.onSuccess { report ->
                _toastMessage.value = if (report.apiKeysMissing) {
                    AppLocale.string(R.string.backup_restore_done_apikeys)
                } else {
                    AppLocale.string(R.string.backup_restore_done)
                }
                _restoreCompleted.value = true
            }.onFailure {
                _toastMessage.value = AppLocale.string(
                    R.string.backup_restore_failed_detail,
                    it.message ?: AppLocale.string(R.string.backup_unknown_error)
                )
            }
            _progress.value = null
            _isWorking.value = false
        }
    }

    fun loadRooms() {
        viewModelScope.launch {
            val userId = identityStore.activeUserId()
            val rooms = withContext(Dispatchers.IO) {
                val result = mutableListOf<RoomOption>()
                db.openHelper.readableDatabase.query(
                    "SELECT room_id, room_name FROM room_card WHERE user_id = ? ORDER BY updated_at DESC",
                    arrayOf(userId)
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val roomId = cursor.getString(0) ?: continue
                        result += RoomOption(roomId, cursor.getString(1) ?: "未命名作品")
                    }
                }
                result
            }
            _rooms.value = rooms
        }
    }

    fun exportWork(uri: Uri, roomId: String) {
        if (_isWorking.value) return
        viewModelScope.launch {
            _isWorking.value = true
            _progress.value = BackupProgress(AppLocale.string(R.string.backup_progress_preparing_work_export))
            val result = workService.exportWork(
                uri = uri,
                roomId = roomId,
                userId = identityStore.activeUserId()
            ) { _progress.value = it }
            result.onSuccess {
                _toastMessage.value = AppLocale.string(R.string.backup_work_export_success)
            }.onFailure {
                _toastMessage.value = AppLocale.string(
                    R.string.backup_work_export_failed_detail,
                    it.message ?: AppLocale.string(R.string.backup_unknown_error)
                )
            }
            _progress.value = null
            _isWorking.value = false
        }
    }

    fun importWork(uri: Uri) {
        if (_isWorking.value) return
        viewModelScope.launch {
            _isWorking.value = true
            _progress.value = BackupProgress(AppLocale.string(R.string.backup_progress_preparing_work_import))
            val result = workService.importWork(
                uri = uri,
                userId = identityStore.activeUserId()
            ) { _progress.value = it }
            result.onSuccess { imported ->
                _toastMessage.value = AppLocale.string(R.string.backup_work_import_success, imported.title)
                loadRooms()
            }.onFailure {
                _toastMessage.value = AppLocale.string(
                    R.string.backup_work_import_failed_detail,
                    it.message ?: AppLocale.string(R.string.backup_unknown_error)
                )
            }
            _progress.value = null
            _isWorking.value = false
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }
}
