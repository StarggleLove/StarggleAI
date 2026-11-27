package com.ai.stargglechat.data.backup.work

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Base64
import androidx.sqlite.db.SupportSQLiteDatabase
import com.ai.stargglechat.data.backup.BackupArchive
import com.ai.stargglechat.data.backup.BackupFormat
import com.ai.stargglechat.data.backup.BackupImageMeta
import com.ai.stargglechat.data.backup.BackupProgress
import com.ai.stargglechat.data.backup.BackupTableMeta
import com.ai.stargglechat.data.backup.BackupValidationException
import com.ai.stargglechat.data.backup.WorkManifest
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.local.identity.IdentityStore
import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

data class ImportedWork(
    val roomId: String,
    val title: String,
    val sceneCount: Int,
    val historyCount: Int
)

/**
 * 单作品（聊天室）导出/导入。
 *
 * 导入总是生成新副本：新 room_id / scene_id / room_history_id，
 * 其余单列主键 id 重新生成并同步所有引用；导入完成后为无历史场景补一条开场记录，
 * 保证 CleanupService 下次启动不会把导入数据当孤儿清理。
 */
class WorkBackupService(
    private val context: Context,
    private val db: AppDatabase,
    private val identityStore: IdentityStore
) {
    private val idGenerator = SnowflakeIdGenerator(0, 0)

    suspend fun exportWork(
        uri: Uri,
        roomId: String,
        userId: String,
        onProgress: (BackupProgress) -> Unit = {}
    ): Result<WorkManifest> = withContext(Dispatchers.IO) {
        if (roomId.isBlank() || userId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("作品参数缺失"))
        }
        val stamp = System.currentTimeMillis()
        val tempDir = File(context.cacheDir, "work_export_$stamp")
        val zipFile = File(context.cacheDir, "work_export_$stamp.zip")
        try {
            tempDir.mkdirs()
            onProgress(BackupProgress("正在读取作品数据…"))

            val support = db.openHelper.writableDatabase
            val tableMetas = mutableListOf<BackupTableMeta>()
            val imageCandidates = linkedSetOf<String>()
            var title = "未命名作品"
            var sceneIds = emptyList<String>()
            var historyCount = 0

            val jsonFile = File(tempDir, BackupFormat.WORK_ENTRY)
            // 单读事务：避免导出过程中后台写入造成跨表不一致
            support.beginTransactionNonExclusive()
            try {
            jsonFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                val json = JsonWriter(writer)
                json.beginObject()
                json.name("tables").beginArray()

                WorkRemapEngine.ROOM_TABLES.forEach { table ->
                    if (!tableExists(support, table)) return@forEach
                    val columns = columns(support, table)
                    if (columns.isEmpty()) return@forEach

                    json.beginObject()
                    json.name("name").value(table)
                    json.name("columns").beginArray()
                    columns.forEach { json.value(it.name) }
                    json.endArray()
                    json.name("rows").beginArray()

                    var count = 0
                    support.query(
                        "SELECT * FROM \"$table\" WHERE room_id = ?",
                        arrayOf(roomId)
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            json.beginArray()
                            for (i in 0 until cursor.columnCount) {
                                writeCursorValue(json, cursor, i)
                                collectImage(table, columns[i].name, cursor, i, imageCandidates)
                            }
                            json.endArray()
                            if (table == "room_card") {
                                title = cursorText(cursor, "room_name") ?: title
                            }
                            if (table == "room_card_scene") {
                                cursorText(cursor, "scene_id")?.let { sceneIds = sceneIds + it }
                            }
                            count++
                        }
                    }
                    if (table == "room_dialogue_history") historyCount = count

                    json.endArray()
                    json.name("rowCount").value(count.toLong())
                    json.endObject()

                    tableMetas += BackupTableMeta(
                        name = table,
                        columns = columns.map { it.name },
                        primaryKey = columns.filter { it.pk }.map { it.name },
                        rowCount = count
                    )
                }

                // 作品引用的角色卡（room_members / 历史记录）
                appendReferencedRoleCards(
                    support = support,
                    roomId = roomId,
                    json = json,
                    metas = tableMetas,
                    imageCandidates = imageCandidates
                )

                json.endArray()
                json.endObject()
                json.flush()
            }
                support.setTransactionSuccessful()
            } finally {
                support.endTransaction()
            }

            onProgress(BackupProgress("正在打包图片…"))
            val imageMetas = copyReferencedImages(imageCandidates, File(tempDir, BackupFormat.AVATARS_DIR))

            val manifest = WorkManifest(
                format = BackupFormat.WORK_FORMAT,
                formatVersion = BackupFormat.FORMAT_VERSION,
                createdAt = stamp,
                appVersionName = appVersionName(),
                dbVersion = support.version,
                title = title,
                sourceRoomId = roomId,
                sourceUserId = userId,
                sceneIds = sceneIds.distinct(),
                historyCount = historyCount,
                includesImages = imageMetas.isNotEmpty(),
                images = imageMetas,
                tables = tableMetas
            )
            writeManifest(File(tempDir, BackupFormat.MANIFEST_ENTRY), manifest)

            onProgress(BackupProgress("正在压缩…"))
            BackupArchive.zipDirectory(tempDir, zipFile)
            context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                zipFile.inputStream().use { it.copyTo(output) }
            } ?: throw IOException("无法写入目标文件")

            onProgress(BackupProgress("作品导出完成"))
            Result.success(manifest)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            tempDir.deleteRecursively()
            zipFile.delete()
        }
    }

    suspend fun importWork(
        uri: Uri,
        userId: String,
        onProgress: (BackupProgress) -> Unit = {}
    ): Result<ImportedWork> = withContext(Dispatchers.IO) {
        if (userId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("未找到本地身份"))
        }
        val stamp = System.currentTimeMillis()
        val tempDir = File(context.cacheDir, "work_import_$stamp")
        try {
            tempDir.mkdirs()
            onProgress(BackupProgress("正在读取作品文件…"))
            val inputFile = File(tempDir, "input.bin")
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.copyTo(inputFile.outputStream())
            } ?: throw IOException("无法读取作品文件")

            val unpacked = File(tempDir, "unpacked")
            BackupArchive.unzipToDirectory(inputFile, unpacked)

            val manifest = readManifest(File(unpacked, BackupFormat.MANIFEST_ENTRY))
            if (manifest.format != BackupFormat.WORK_FORMAT) {
                throw BackupValidationException("不是有效的作品文件")
            }
            if (manifest.formatVersion <= 0 ||
                manifest.formatVersion > BackupFormat.FORMAT_VERSION
            ) {
                throw BackupValidationException("作品文件版本不受支持")
            }
            val support = db.openHelper.writableDatabase
            if (manifest.dbVersion > support.version) {
                throw BackupValidationException("作品来自更新版本的应用，请先升级应用")
            }

            onProgress(BackupProgress("正在解析作品…"))
            val sourceTables = readWorkJson(File(unpacked, BackupFormat.WORK_ENTRY))
            val remap = buildRemap(support, manifest, sourceTables, userId)

            onProgress(BackupProgress("正在恢复图片…"))
            val imageDir = File(unpacked, BackupFormat.AVATARS_DIR)
            if (imageDir.exists()) restoreImages(imageDir)

            onProgress(BackupProgress("正在写入作品…"))
            val imported = insertWork(support, sourceTables, manifest, remap, userId)

            onProgress(BackupProgress("作品导入完成"))
            Result.success(imported)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ==================== 导入：重映射与写入 ====================

    private fun buildRemap(
        support: SupportSQLiteDatabase,
        manifest: WorkManifest,
        tables: Map<String, SourceTable>,
        activeUserId: String
    ): WorkRemap {
        val newRoomId = idGenerator.nextIdString()

        val sceneIds = tables["room_card_scene"]?.let { table ->
            val index = table.columns.indexOf("scene_id")
            table.rows.mapNotNull { if (index >= 0) it.getOrNull(index)?.toString() else null }
                .filter { it.isNotBlank() }
                .distinct()
                .associateWith { idGenerator.nextIdString() }
        } ?: emptyMap()

        val historyRows = tables["room_dialogue_history"]?.let { table ->
            val index = table.columns.indexOf("room_history_id")
            if (index < 0) emptyList()
            else table.rows.mapNotNull { it.getOrNull(index)?.toString()?.toIntOrNull() }
                .sorted()
        } ?: emptyList()
        val maxHistoryId = support.query(
            "SELECT COALESCE(MAX(room_history_id), 0) FROM room_dialogue_history"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        val historyIds = historyRows.mapIndexed { index, old ->
            old to (maxHistoryId + index + 1)
        }.toMap()

        val idMaps = linkedMapOf<String, Map<String, String>>()
        manifest.tables.forEach { meta ->
            if (meta.primaryKey.size != 1) return@forEach
            val pk = meta.primaryKey.first()
            if (pk in setOf("room_id", "scene_id", "room_history_id")) return@forEach
            if (meta.name == "role_card") return@forEach
            val table = tables[meta.name] ?: return@forEach
            val index = table.columns.indexOf(pk)
            if (index < 0) return@forEach
            val map = linkedMapOf<String, String>()
            table.rows.forEach { row ->
                val old = row.getOrNull(index)?.toString() ?: return@forEach
                if (old.isNotBlank() && old !in map) {
                    map[old] = idGenerator.nextIdString()
                }
            }
            if (map.isNotEmpty()) idMaps["${meta.name}.$pk"] = map
        }

        val npcRoleIds = tables["room_map_role_info"]?.let { table ->
            val index = table.columns.indexOf("role_id")
            if (index < 0) emptyMap()
            else table.rows.mapNotNull { it.getOrNull(index)?.toString() }
                .filter { it.isNotBlank() && it != WorkRemapEngine.NARRATOR_ID }
                .distinct()
                .associateWith { idGenerator.nextIdString() }
        } ?: emptyMap()

        return WorkRemap(
            newRoomId = newRoomId,
            activeUserId = activeUserId,
            sourceRoomId = manifest.sourceRoomId,
            sourceUserId = manifest.sourceUserId,
            sceneIds = sceneIds,
            historyIds = historyIds,
            idMaps = idMaps,
            npcRoleIds = npcRoleIds
        )
    }

    private fun insertWork(
        support: SupportSQLiteDatabase,
        tables: Map<String, SourceTable>,
        manifest: WorkManifest,
        remap: WorkRemap,
        activeUserId: String
    ): ImportedWork {
        var scenes = 0
        var histories = 0
        support.beginTransactionNonExclusive()
        try {
            insertOrder.forEach { tableName ->
                val source = tables[tableName] ?: return@forEach
                if (!tableExists(support, tableName)) return@forEach
                val schema = columnInfos(support, tableName).associateBy { it.name }
                val requiredMissing = schema.values.filter {
                    it.notNull && it.defaultValue == null && !it.pk && it.name !in source.columns
                }
                if (requiredMissing.isNotEmpty()) {
                    throw BackupValidationException(
                        "作品数据缺少必填列 $tableName.${requiredMissing.first().name}"
                    )
                }
                val conflict = if (tableName == "role_card") {
                    SQLiteDatabase.CONFLICT_IGNORE
                } else {
                    SQLiteDatabase.CONFLICT_REPLACE
                }

                source.rows.forEach { row ->
                    val remapped = WorkRemapEngine.remapRow(
                        table = tableName,
                        columns = source.columns,
                        row = row,
                        remap = remap
                    )
                    val values = toContentValues(source.columns, remapped, schema)
                    val rowId = support.insert(tableName, conflict, values)
                    if (rowId == -1L && conflict != SQLiteDatabase.CONFLICT_IGNORE) {
                        throw BackupValidationException("写入作品数据表 $tableName 失败")
                    }
                    if (rowId != -1L) {
                        if (tableName == "room_card_scene") scenes++
                        if (tableName == "room_dialogue_history") histories++
                    }
                }
            }

            insertMissingOpeningHistories(support, remap, activeUserId)

            support.setTransactionSuccessful()
            return ImportedWork(
                roomId = remap.newRoomId,
                title = tables["room_card"]?.rows?.firstOrNull()?.let { row ->
                    val index = tables["room_card"]!!.columns.indexOf("room_name")
                    row.getOrNull(index)?.toString()?.removeSuffix("（导入）")
                } ?: "导入作品",
                sceneCount = scenes,
                historyCount = histories
            )
        } finally {
            support.endTransaction()
        }
    }

    /** 为没有历史记录的场景补一条开场记录，防止 CleanupService 孤儿清理。 */
    private fun insertMissingOpeningHistories(
        support: SupportSQLiteDatabase,
        remap: WorkRemap,
        activeUserId: String
    ) {
        val scenes = remap.sceneIds.values.toList()
        if (scenes.isEmpty()) return
        val existing = mutableSetOf<String>()
        support.query(
            "SELECT DISTINCT scene_id FROM room_dialogue_history WHERE room_id = ?",
            arrayOf(remap.newRoomId)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let { existing += it }
            }
        }
        val schema = columnInfos(support, "room_dialogue_history")
        val factoryColumns = schema.map {
            OpeningHistoryFactory.Column(
                name = it.name,
                type = it.type,
                notNull = it.notNull,
                hasDefault = it.defaultValue != null,
                pk = it.pk
            )
        }
        val now = System.currentTimeMillis()
        scenes.filterNot { it in existing }.forEach { sceneId ->
            val built = OpeningHistoryFactory.build(
                columns = factoryColumns,
                roomId = remap.newRoomId,
                userId = activeUserId,
                sceneId = sceneId,
                now = now
            )
            val values = ContentValues()
            built.forEach { (name, value) ->
                when (value) {
                    null -> values.putNull(name)
                    is Long -> values.put(name, value)
                    is Int -> values.put(name, value)
                    is Boolean -> values.put(name, if (value) 1 else 0)
                    else -> values.put(name, value.toString())
                }
            }
            support.insert(
                "room_dialogue_history",
                SQLiteDatabase.CONFLICT_REPLACE,
                values
            )
        }
    }

    private fun toContentValues(
        columns: List<String>,
        row: List<Any?>,
        schema: Map<String, ColumnInfo>
    ): ContentValues {
        val values = ContentValues()
        columns.forEachIndexed { index, column ->
            val target = schema[column] ?: return@forEachIndexed
            val value = row.getOrNull(index)
            if (value == null) {
                if (!target.notNull) values.putNull(column)
                return@forEachIndexed
            }
            val text = value.toString()
            when {
                target.type.contains("INT", ignoreCase = true) ->
                    values.put(column, text.toLongOrNull() ?: 0L)
                target.type.contains("REAL", ignoreCase = true) ||
                    target.type.contains("FLOA", ignoreCase = true) ||
                    target.type.contains("DOUB", ignoreCase = true) ->
                    values.put(column, text.toDoubleOrNull() ?: 0.0)
                target.type.contains("BLOB", ignoreCase = true) && text.startsWith("b64:") ->
                    values.put(column, Base64.decode(text.removePrefix("b64:"), Base64.NO_WRAP))
                else -> values.put(column, text)
            }
        }
        return values
    }

    // ==================== 导出辅助 ====================

    private fun appendReferencedRoleCards(
        support: SupportSQLiteDatabase,
        roomId: String,
        json: JsonWriter,
        metas: MutableList<BackupTableMeta>,
        imageCandidates: MutableSet<String>
    ) {
        if (!tableExists(support, "role_card")) return
        val roleIds = linkedSetOf<String>()
        listOf("room_members", "room_dialogue_history").forEach { table ->
            if (!tableExists(support, table)) return@forEach
            support.query("SELECT role_id FROM \"$table\" WHERE room_id = ?", arrayOf(roomId)).use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.takeIf { it.isNotBlank() && it != WorkRemapEngine.NARRATOR_ID }
                        ?.let { roleIds += it }
                }
            }
        }
        if (roleIds.isEmpty()) return

        val columns = columns(support, "role_card")
        if (columns.isEmpty()) return
        val placeholders = roleIds.joinToString(",") { "?" }
        json.beginObject()
        json.name("name").value("role_card")
        json.name("columns").beginArray()
        columns.forEach { json.value(it.name) }
        json.endArray()
        json.name("rows").beginArray()
        var count = 0
        support.query(
            "SELECT * FROM role_card WHERE role_id IN ($placeholders)",
            roleIds.toTypedArray()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                json.beginArray()
                for (i in 0 until cursor.columnCount) {
                    writeCursorValue(json, cursor, i)
                    collectImage("role_card", columns[i].name, cursor, i, imageCandidates)
                }
                json.endArray()
                count++
            }
        }
        json.endArray()
        json.name("rowCount").value(count.toLong())
        json.endObject()
        metas += BackupTableMeta(
            name = "role_card",
            columns = columns.map { it.name },
            primaryKey = columns.filter { it.pk }.map { it.name },
            rowCount = count
        )
    }

    private fun copyReferencedImages(
        candidates: Set<String>,
        targetRoot: File
    ): List<BackupImageMeta> {
        val metas = mutableListOf<BackupImageMeta>()
        candidates.forEach { path ->
            val normalized = path.removePrefix("/")
            if (!normalized.startsWith("${BackupFormat.AVATARS_DIR}/")) return@forEach
            val source = File(context.filesDir, normalized)
            if (!source.exists() || !source.isFile) return@forEach
            val target = File(targetRoot, normalized.removePrefix("${BackupFormat.AVATARS_DIR}/"))
            target.parentFile?.mkdirs()
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            metas += BackupImageMeta(
                path = normalized,
                size = source.length(),
                sha256 = sha256(source)
            )
        }
        return metas
    }

    private fun restoreImages(sourceDir: File): Int {
        val destRoot = File(context.filesDir, BackupFormat.AVATARS_DIR).canonicalFile
        destRoot.mkdirs()
        val prefix = destRoot.path + File.separator
        var count = 0
        sourceDir.walkTopDown().filter { it.isFile }.forEach { source ->
            val target = File(destRoot, source.relativeTo(sourceDir).invariantSeparatorsPath)
                .canonicalFile
            if (!target.path.startsWith(prefix)) {
                throw BackupValidationException("作品图片路径非法")
            }
            // 已存在的同名图片保留本地版本，避免覆盖用户头像
            if (target.exists()) return@forEach
            target.parentFile?.mkdirs()
            source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            count++
        }
        return count
    }

    private fun collectImage(
        table: String,
        column: String,
        cursor: Cursor,
        index: Int,
        output: MutableSet<String>
    ) {
        if (column !in IMAGE_COLUMNS[table].orEmpty()) return
        val value = cursorText(cursor, column) ?: return
        if (value.startsWith("${BackupFormat.AVATARS_DIR}/")) output += value
    }

    private fun writeCursorValue(json: JsonWriter, cursor: Cursor, index: Int) {
        when (cursor.getType(index)) {
            Cursor.FIELD_TYPE_NULL -> json.nullValue()
            Cursor.FIELD_TYPE_INTEGER -> json.value(cursor.getLong(index))
            Cursor.FIELD_TYPE_FLOAT -> json.value(cursor.getDouble(index))
            Cursor.FIELD_TYPE_BLOB -> json.value(
                "b64:" + Base64.encodeToString(cursor.getBlob(index), Base64.NO_WRAP)
            )
            else -> json.value(cursor.getString(index))
        }
    }

    private fun readWorkJson(file: File): Map<String, SourceTable> {
        val result = linkedMapOf<String, SourceTable>()
        JsonReader(file.reader(Charsets.UTF_8)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "tables" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            var name = ""
                            var columns = emptyList<String>()
                            var rows = emptyList<List<Any?>>()
                            reader.beginObject()
                            while (reader.hasNext()) {
                                when (reader.nextName()) {
                                    "name" -> name = reader.nextString()
                                    "columns" -> {
                                        val list = mutableListOf<String>()
                                        reader.beginArray()
                                        while (reader.hasNext()) list += reader.nextString()
                                        reader.endArray()
                                        columns = list
                                    }
                                    "rows" -> {
                                        val list = mutableListOf<List<Any?>>()
                                        reader.beginArray()
                                        while (reader.hasNext()) {
                                            reader.beginArray()
                                            val row = mutableListOf<Any?>()
                                            while (reader.hasNext()) {
                                                row += when (reader.peek()) {
                                                    JsonToken.NULL -> {
                                                        reader.nextNull()
                                                        null
                                                    }
                                                    JsonToken.NUMBER -> reader.nextString()
                                                    JsonToken.BOOLEAN -> if (reader.nextBoolean()) "1" else "0"
                                                    else -> reader.nextString()
                                                }
                                            }
                                            reader.endArray()
                                            list += row
                                        }
                                        reader.endArray()
                                        rows = list
                                    }
                                    else -> reader.skipValue()
                                }
                            }
                            reader.endObject()
                            if (name.isNotBlank()) result[name] = SourceTable(columns, rows)
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        }
        return result
    }

    // ==================== 通用辅助 ====================

    private fun tableExists(support: SupportSQLiteDatabase, table: String): Boolean {
        support.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table)
        ).use { cursor -> return cursor.moveToFirst() }
    }

    private fun columns(support: SupportSQLiteDatabase, table: String): List<ColumnInfo> =
        columnInfos(support, table)

    private fun columnInfos(support: SupportSQLiteDatabase, table: String): List<ColumnInfo> {
        val result = mutableListOf<ColumnInfo>()
        support.query("PRAGMA table_info(\"$table\")").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val typeIndex = cursor.getColumnIndexOrThrow("type")
            val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
            val defaultIndex = cursor.getColumnIndexOrThrow("dflt_value")
            val pkIndex = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                result += ColumnInfo(
                    name = cursor.getString(nameIndex),
                    type = cursor.getString(typeIndex) ?: "",
                    notNull = cursor.getInt(notNullIndex) != 0,
                    defaultValue = if (cursor.isNull(defaultIndex)) null else cursor.getString(defaultIndex),
                    pk = cursor.getInt(pkIndex) != 0
                )
            }
        }
        return result
    }

    private fun cursorText(cursor: Cursor, column: String): String? {
        val index = cursor.getColumnIndex(column)
        return if (index >= 0 && !cursor.isNull(index)) cursor.getString(index) else null
    }

    private fun writeManifest(file: File, manifest: WorkManifest) {
        val gson = com.google.gson.GsonBuilder().setPrettyPrinting().create()
        file.writeText(gson.toJson(manifest), Charsets.UTF_8)
    }

    private fun readManifest(file: File): WorkManifest {
        if (!file.exists()) throw BackupValidationException("作品文件缺少 manifest.json")
        return try {
            val gson = com.google.gson.Gson()
            gson.fromJson(file.readText(Charsets.UTF_8), WorkManifest::class.java)
                ?: throw BackupValidationException("作品清单为空")
        } catch (e: BackupValidationException) {
            throw e
        } catch (e: Exception) {
            throw BackupValidationException("作品清单解析失败")
        }
    }

    private fun appVersionName(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
    } catch (e: Exception) {
        "unknown"
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class SourceTable(
        val columns: List<String>,
        val rows: List<List<Any?>>
    )

    private data class ColumnInfo(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val defaultValue: String?,
        val pk: Boolean
    )

    private companion object {
        val IMAGE_COLUMNS = mapOf(
            "room_card" to setOf("room_head_img"),
            "room_card_scene" to setOf("room_head_img", "role_back_img"),
            "room_members" to setOf("role_head_img"),
            "room_dialogue_history" to setOf("role_head_img"),
            "role_card" to setOf("role_head_img")
        )

        /** 插入顺序：父表先行，快照最后（供 CleanupService 校验）。 */
        val insertOrder = listOf(
            "role_card",
            "room_card",
            "room_card_scene",
            "room_members",
            "room_dialogue_history",
            "room_dialogue_history_summary",
            "room_dialogue_events",
            "room_map",
            "room_map_role_info",
            "room_map_role_memory",
            "room_rag_index",
            "entity_event_memory",
            "adventure_foreshadowing",
            "room_role_task",
            "adventure_dungeon",
            "adventure_actor_scheme",
            "adventure_golden_finger",
            "adventure_world_outline",
            "room_map_power",
            "room_map_monster",
            "room_map_item",
            "room_map_equip",
            "room_monster_scene_state",
            "room_adventure_snapshot"
        )
    }
}
