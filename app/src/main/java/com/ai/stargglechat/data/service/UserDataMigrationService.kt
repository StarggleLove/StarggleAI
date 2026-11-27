package com.ai.stargglechat.data.service

import androidx.room.withTransaction
import com.ai.stargglechat.data.local.AppDatabase
import com.ai.stargglechat.data.repository.UserInfoRepository

/**
 * 纯逻辑：根据表结构找出所有带 user_id 的业务表。
 * 抽成 object 以便 JVM 单测，不依赖 Room。
 */
object UserDataMigrationPlanner {
    private val SYSTEM_TABLES = setOf(
        "android_metadata",
        "room_master_table",
        "sqlite_sequence"
    )

    fun userScopedTables(schema: Map<String, List<String>>): List<String> =
        schema.entries
            .filter { (name, columns) ->
                name !in SYSTEM_TABLES &&
                    !name.startsWith("sqlite_") &&
                    columns.any { it.equals("user_id", ignoreCase = true) }
            }
            .map { it.key }
            .sorted()
}

/**
 * 访客 → 云端账号的数据迁移。
 *
 * 仅重写 user_id 列（以及 user_info 主键/登录字段），不复制行、不改任何业务 id，
 * 因此所有 DAO 查询在迁移后自然命中。整个过程在一个事务内完成，失败回滚。
 */
class UserDataMigrationService(
    private val db: AppDatabase,
    private val userInfoRepo: UserInfoRepository
) {
    companion object {
        /** 判定"有内容"的哨兵表：只看用户真正创建的数据，不把设置行算进去。 */
        private val CONTENT_TABLES = listOf(
            "role_card",
            "room_card",
            "user_dialogue_history",
            "room_dialogue_history",
            "ai_model_info",
            "company_info"
        )
    }

    /** 目标身份下是否已有用户内容（用于决定是否自动合并）。 */
    fun hasLocalContent(userId: String): Boolean {
        if (userId.isBlank()) return false
        val schema = readSchema()
        val readable = db.openHelper.readableDatabase
        return CONTENT_TABLES.any { table ->
            if (!schema.containsKey(table)) return@any false
            readable.query("SELECT COUNT(*) FROM \"$table\" WHERE user_id = ?", arrayOf(userId)).use { c ->
                c.moveToFirst() && c.getLong(0) > 0L
            }
        }
    }

    /**
     * 把 from 名下的全部数据迁移到 to。
     * @return 迁移的业务表数量
     */
    suspend fun migrate(
        from: String,
        to: String,
        targetLoginId: String = "",
        targetEmail: String = ""
    ): Result<Int> {
        if (from.isBlank() || to.isBlank() || from == to) return Result.success(0)
        return try {
            var migratedTables = 0
            db.withTransaction {
                val schema = readSchema()
                val tables = UserDataMigrationPlanner.userScopedTables(schema)
                val writable = db.openHelper.writableDatabase

                tables.filterNot { it == "user_info" }.forEach { table ->
                    val rowCount = countRows(writable, table, from)
                    if (rowCount > 0L) {
                        // OR REPLACE：合并场景下以访客行为准，避开 unique(user_id, ...) 冲突
                        writable.execSQL(
                            "UPDATE OR REPLACE \"$table\" SET user_id = ? WHERE user_id = ?",
                            arrayOf(to, from)
                        )
                        migratedTables++
                    }
                }

                mergeUserInfoRow(writable, from, to, targetLoginId, targetEmail)
            }
            Result.success(migratedTables)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun mergeUserInfoRow(
        writable: androidx.sqlite.db.SupportSQLiteDatabase,
        from: String,
        to: String,
        targetLoginId: String,
        targetEmail: String
    ) {
        val targetExists = userInfoRepo.getByUserId(to) != null
        if (targetExists) {
            // 目标账号已有资料：保留目标行，删除访客占位行
            writable.execSQL("DELETE FROM user_info WHERE user_id = ?", arrayOf(from))
        } else {
            writable.execSQL(
                "UPDATE OR REPLACE user_info SET user_id = ?, " +
                    "login_id = CASE WHEN ? = '' THEN login_id ELSE ? END, " +
                    "email = CASE WHEN ? = '' THEN email ELSE ? END, " +
                    "updated_at = ? WHERE user_id = ?",
                arrayOf<Any>(
                    to,
                    targetLoginId, targetLoginId,
                    targetEmail, targetEmail,
                    System.currentTimeMillis(), from
                )
            )
        }
    }

    private fun countRows(
        writable: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
        userId: String
    ): Long {
        writable.query("SELECT COUNT(*) FROM \"$table\" WHERE user_id = ?", arrayOf(userId)).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    private fun readSchema(): Map<String, List<String>> {
        val readable = db.openHelper.readableDatabase
        val schema = linkedMapOf<String, List<String>>()
        readable.query(
            "SELECT name FROM sqlite_master WHERE type = 'table'"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(0) ?: continue
                if (name.startsWith("sqlite_")) continue
                val columns = mutableListOf<String>()
                readable.query("PRAGMA table_info(\"$name\")").use { pc ->
                    val nameIndex = pc.getColumnIndexOrThrow("name")
                    while (pc.moveToNext()) {
                        columns.add(pc.getString(nameIndex))
                    }
                }
                schema[name] = columns
            }
        }
        return schema
    }
}
