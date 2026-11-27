package com.ai.stargglechat.data.backup

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import androidx.sqlite.db.SupportSQLiteDatabase
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.embedding.EmbeddingModelMarker
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.File

/**
 * 把 db.json 流式写回数据库。
 *
 * 语义：
 * - 备份中出现的表先清空再逐行 REPLACE 写入；
 * - 目标库新增的表不动（备份来自旧版本时）；
 * - 目标列缺失且有 NOT NULL 默认值时，交给 SQLite 默认值；
 *   缺少"必填且无默认值"的列直接失败，整事务回滚。
 */
class DatabaseRestoreWriter(
    private val db: AppDatabase
) {
    fun restore(
        manifest: BackupManifest,
        dbJson: File
    ): Pair<Int, Int> {
        val support = db.openHelper.writableDatabase
        val currentVersion = support.version
        if (manifest.dbVersion > currentVersion) {
            throw BackupValidationException("备份来自更新版本的应用，请先升级应用再恢复")
        }

        val existingTables = existingTables(support)
        val backupTables = manifest.tables.map { it.name }

        var restoredTables = 0
        var restoredRows = 0

        support.beginTransactionNonExclusive()
        try {
            backupTables.forEach { table ->
                if (table in existingTables) {
                    support.execSQL("DELETE FROM \"$table\"")
                } else if (manifest.dbVersion >= currentVersion) {
                    throw BackupValidationException("当前版本缺少数据表 $table")
                }
            }
            if (BackupFormat.CACHE_TABLE in existingTables) {
                support.execSQL("DELETE FROM \"${BackupFormat.CACHE_TABLE}\"")
            }

            JsonReader(dbJson.reader(Charsets.UTF_8)).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "tables" -> {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                val tableResult = readTable(reader, existingTables, manifest, currentVersion)
                                if (tableResult != null) {
                                    restoredTables++
                                    restoredRows += tableResult
                                }
                            }
                            reader.endArray()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            }

            // 旧备份（dbVersion < 7）不含 app_meta 表、不可能携带新模型向量：
            // 强制作废向量版本标记，恢复完成后下次启动触发 EmbeddingBackfill 一次性重建。
            // 新备份（>= 7）的 app_meta 行已随表写入，标记与向量一致，无需处理。
            if (manifest.dbVersion < 7) {
                support.execSQL(
                    "DELETE FROM app_meta WHERE meta_key = ?",
                    arrayOf(EmbeddingModelMarker.META_KEY)
                )
            }

            support.setTransactionSuccessful()
            return restoredTables to restoredRows
        } finally {
            support.endTransaction()
        }
    }

    /** @return 写入行数；null 表示该表被跳过（旧备份中的已删除表）。 */
    private fun readTable(
        reader: JsonReader,
        existingTables: Set<String>,
        manifest: BackupManifest,
        currentVersion: Int
    ): Int? {
        var tableName: String? = null
        var columns: List<String>? = null
        var insertCount: Int? = null

        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "name" -> tableName = reader.nextString()
                "columns" -> {
                    val list = mutableListOf<String>()
                    reader.beginArray()
                    while (reader.hasNext()) list += reader.nextString()
                    reader.endArray()
                    columns = list
                }
                "rows" -> {
                    val name = tableName ?: throw BackupValidationException("备份表结构缺失")
                    val cols = columns ?: throw BackupValidationException("备份列信息缺失")
                    if (name in BackupFormat.SYSTEM_TABLES) {
                        reader.skipValue()
                    } else if (name !in existingTables) {
                        if (manifest.dbVersion >= currentVersion) {
                            throw BackupValidationException("当前版本缺少数据表 $name")
                        }
                        reader.skipValue()
                    } else {
                        insertCount = readRows(reader, name, cols)
                    }
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return insertCount
    }

    private fun readRows(
        reader: JsonReader,
        table: String,
        backupColumns: List<String>
    ): Int {
        val support = db.openHelper.writableDatabase
        val targetColumns = tableInfo(support, table).associateBy { it.name }
        val insertColumns = backupColumns.filter { it in targetColumns }

        // 必填且无默认值的列必须出现在备份中
        targetColumns.values.forEach { column ->
            if (column.notNull && column.defaultValue == null && !column.pk &&
                column.name !in backupColumns
            ) {
                throw BackupValidationException("备份缺少必填列 ${table}.${column.name}")
            }
        }

        var count = 0
        reader.beginArray()
        while (reader.hasNext()) {
            reader.beginArray()
            val values = ContentValues()
            backupColumns.forEach { backupColumn ->
                val targetType = targetColumns[backupColumn]?.type
                val value = readValue(reader, targetType)
                if (targetType != null) {
                    putValue(values, backupColumn, targetType, value)
                }
            }
            reader.endArray()

            val rowId = support.insert(table, SQLiteDatabase.CONFLICT_REPLACE, values)
            if (rowId == -1L) {
                throw BackupValidationException("写入数据表 $table 失败")
            }
            count++
        }
        reader.endArray()
        return count
    }

    private fun readValue(reader: JsonReader, targetType: String?): Any? {
        return when (reader.peek()) {
            JsonToken.NULL -> {
                reader.nextNull()
                null
            }
            JsonToken.STRING -> {
                val text = reader.nextString()
                if (targetType?.contains("BLOB", ignoreCase = true) == true &&
                    text.startsWith("b64:")
                ) {
                    Base64.decode(text.removePrefix("b64:"), Base64.NO_WRAP)
                } else {
                    text
                }
            }
            JsonToken.NUMBER -> {
                val number = reader.nextString()
                when {
                    targetType?.contains("REAL", ignoreCase = true) == true ||
                        targetType?.contains("FLOA", ignoreCase = true) == true ||
                        targetType?.contains("DOUB", ignoreCase = true) == true ->
                        number.toDoubleOrNull() ?: 0.0
                    targetType?.contains("INT", ignoreCase = true) == true ->
                        number.toLongOrNull() ?: 0L
                    else -> number
                }
            }
            JsonToken.BOOLEAN -> if (reader.nextBoolean()) 1L else 0L
            else -> null
        }
    }

    private fun putValue(values: ContentValues, column: String, type: String, value: Any?) {
        when (value) {
            null -> values.putNull(column)
            is ByteArray -> values.put(column, value)
            is Double -> values.put(column, value)
            is Long -> values.put(column, value)
            is Int -> values.put(column, value)
            is Boolean -> values.put(column, if (value) 1 else 0)
            else -> values.put(column, value.toString())
        }
    }

    private fun existingTables(support: SupportSQLiteDatabase): Set<String> {
        val tables = mutableSetOf<String>()
        support.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let { tables += it }
            }
        }
        return tables
    }

    private fun tableInfo(support: SupportSQLiteDatabase, table: String): List<ColumnInfo> {
        val columns = mutableListOf<ColumnInfo>()
        support.query("PRAGMA table_info(\"$table\")").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val typeIndex = cursor.getColumnIndexOrThrow("type")
            val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
            val defaultIndex = cursor.getColumnIndexOrThrow("dflt_value")
            val pkIndex = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                columns += ColumnInfo(
                    name = cursor.getString(nameIndex),
                    type = cursor.getString(typeIndex) ?: "",
                    notNull = cursor.getInt(notNullIndex) != 0,
                    defaultValue = if (cursor.isNull(defaultIndex)) null else cursor.getString(defaultIndex),
                    pk = cursor.getInt(pkIndex) != 0
                )
            }
        }
        return columns
    }

    private data class ColumnInfo(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val defaultValue: String?,
        val pk: Boolean
    )
}
