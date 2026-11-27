package com.ai.stargglechat.data.backup

object BackupFormat {
    const val FULL_FORMAT = "starggle.full"
    const val WORK_FORMAT = "starggle.work"
    const val FORMAT_VERSION = 1

    const val MANIFEST_ENTRY = "manifest.json"
    const val DATABASE_ENTRY = "db.json"
    const val WORK_ENTRY = "work.json"
    const val AVATARS_DIR = "avatars"

    /** 纯缓存表：音频 BLOB 体积大且可再生，不进入备份。 */
    const val CACHE_TABLE = "tts_task"

    const val FULL_BACKUP_EXT = ".scbak"
    const val WORK_BACKUP_EXT = ".scwork"

    const val ENCRYPTION_MAGIC = "SGBK"
    const val ENCRYPTION_VERSION = 1

    const val MAX_ZIP_ENTRIES = 20_000
    const val MAX_ENTRY_BYTES = 512L * 1024 * 1024
    const val MAX_UNCOMPRESSED_BYTES = 2L * 1024 * 1024 * 1024

    val SYSTEM_TABLES = setOf("android_metadata", "room_master_table", "sqlite_sequence")
}

data class BackupIdentity(
    val kind: String,
    val activeUserId: String,
    val localUserId: String,
    val cloudLoginId: String = "",
    val cloudLoggedIn: Boolean = false
)

data class BackupTableMeta(
    val name: String,
    val columns: List<String>,
    val primaryKey: List<String>,
    val rowCount: Int
)

data class BackupImageMeta(
    val path: String,
    val size: Long,
    val sha256: String
)

data class BackupManifest(
    val format: String,
    val formatVersion: Int,
    val createdAt: Long,
    val appVersionName: String,
    val appVersionCode: Long,
    val dbVersion: Int,
    val identity: BackupIdentity,
    val excludedTables: List<String> = emptyList(),
    val includesImages: Boolean = true,
    val images: List<BackupImageMeta> = emptyList(),
    val apiKeysIncluded: Boolean = false,
    val tables: List<BackupTableMeta> = emptyList()
)

data class WorkManifest(
    val format: String,
    val formatVersion: Int,
    val createdAt: Long,
    val appVersionName: String,
    val dbVersion: Int,
    val title: String,
    val sourceRoomId: String,
    val sourceUserId: String,
    val sceneIds: List<String>,
    val historyCount: Int,
    val includesImages: Boolean = true,
    val images: List<BackupImageMeta> = emptyList(),
    val tables: List<BackupTableMeta> = emptyList()
)

class BackupValidationException(message: String) : Exception(message)

data class BackupProgress(
    val stage: String,
    val processed: Int = 0,
    val total: Int = 0
)

data class RestoreReport(
    val restoredTables: Int,
    val restoredRows: Int,
    val restoredImages: Int,
    val apiKeysMissing: Boolean
)
