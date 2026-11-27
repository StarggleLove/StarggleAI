package com.ai.stargglechat.data.backup

import android.database.Cursor
import android.util.Base64
import androidx.sqlite.db.SupportSQLiteDatabase
import com.ai.stargglechat.data.local.AppDatabase
import com.google.gson.stream.JsonWriter
import java.io.Writer

/**
 * 在单个读事务内把所有业务表导出为 JSON 行数组。
 *
 * 输出结构：{ "tables": [ { "name", "columns", "rows": [[...]], "rowCount" } ] }
 * 行按列位置排列，未知类型会以 b64: 前缀编码。
 */
class DatabaseSnapshotReader(
    private val db: AppDatabase
) {
    fun writeJson(
        out: Writer,
        excludedTables: Set<String>
    ): List<BackupTableMeta> {
        val support = db.openHelper.writableDatabase
        val metas = mutableListOf<BackupTableMeta>()
        support.beginTransactionNonExclusive()
        try {
            val json = JsonWriter(out)
            json.beginObject()
            json.name("tables").beginArray()

            enumerateTables(support).forEach { table ->
                if (table in excludedTables || table in BackupFormat.SYSTEM_TABLES) {
                    return@forEach
                }
                val columns = tableInfo(support, table)
                if (columns.isEmpty()) return@forEach

                json.beginObject()
                json.name("name").value(table)
                json.name("columns").beginArray()
                columns.forEach { json.value(it.name) }
                json.endArray()

                json.name("rows").beginArray()
                var rowCount = 0
                support.query("SELECT * FROM \"$table\"").use { cursor ->
                    while (cursor.moveToNext()) {
                        json.beginArray()
                        for (index in 0 until cursor.columnCount) {
                            writeValue(json, cursor, index)
                        }
                        json.endArray()
                        rowCount++
                    }
                }
                json.endArray()
                json.name("rowCount").value(rowCount.toLong())
                json.endObject()

                metas += BackupTableMeta(
                    name = table,
                    columns = columns.map { it.name },
                    primaryKey = columns.filter { it.pk }.map { it.name },
                    rowCount = rowCount
                )
            }

            json.endArray()
            json.endObject()
            json.flush()
            support.setTransactionSuccessful()
            return metas
        } finally {
            support.endTransaction()
        }
    }

    private fun enumerateTables(support: SupportSQLiteDatabase): List<String> {
        val tables = mutableListOf<String>()
        support.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                if (name.startsWith("sqlite_")) continue
                if (name in BackupFormat.SYSTEM_TABLES) continue
                tables += name
            }
        }
        return tables
    }

    private fun tableInfo(
        support: SupportSQLiteDatabase,
        table: String
    ): List<ColumnInfo> {
        val columns = mutableListOf<ColumnInfo>()
        support.query("PRAGMA table_info(\"$table\")").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
            val defaultIndex = cursor.getColumnIndexOrThrow("dflt_value")
            val pkIndex = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                columns += ColumnInfo(
                    name = cursor.getString(nameIndex),
                    notNull = cursor.getInt(notNullIndex) != 0,
                    defaultValue = if (cursor.isNull(defaultIndex)) null else cursor.getString(defaultIndex),
                    pk = cursor.getInt(pkIndex) != 0
                )
            }
        }
        return columns
    }

    private fun writeValue(json: JsonWriter, cursor: Cursor, index: Int) {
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

    private data class ColumnInfo(
        val name: String,
        val notNull: Boolean,
        val defaultValue: String?,
        val pk: Boolean
    )
}
