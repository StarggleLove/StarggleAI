package com.ai.stargglechat.data.service

import androidx.sqlite.db.SupportSQLiteDatabase
import com.ai.stargglechat.config.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 应用启动时清理冗余/孤儿数据。
 *
 */
object CleanupService {

    private const val TAG = "CleanupService"

    fun runOnStartup(database: SupportSQLiteDatabase, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            cleanRedundantData(database)
        }
    }

    private fun cleanRedundantData(db: SupportSQLiteDatabase) {
        val deleted = mutableMapOf<String, Int>()

        try {
            // 1. role_card_scene: 删除 scene_id 不存在于 user_dialogue_history 的记录
            deleted["role_card_scene"] = db.compileStatement(
                "DELETE FROM role_card_scene WHERE scene_id NOT IN (SELECT DISTINCT scene_id FROM user_dialogue_history)"
            ).executeUpdateDelete()

            // 2. user_dialogue_history: 删除 scene_id 不存在于 role_card_scene 的记录
            deleted["user_dialogue_history"] = db.compileStatement(
                "DELETE FROM user_dialogue_history WHERE scene_id NOT IN (SELECT DISTINCT scene_id FROM role_card_scene)"
            ).executeUpdateDelete()

            // 3. chat_summary_info: 删除 history_id 不存在于 user_dialogue_history 的记录
            deleted["chat_summary_info"] = db.compileStatement(
                "DELETE FROM chat_summary_info WHERE history_id NOT IN (SELECT DISTINCT history_id FROM user_dialogue_history)"
            ).executeUpdateDelete()

            // 4. user_dialogue_history_summary: 删除 history_id 不存在于 user_dialogue_history 的记录
            deleted["user_dialogue_history_summary"] = db.compileStatement(
                "DELETE FROM user_dialogue_history_summary WHERE history_id NOT IN (SELECT DISTINCT history_id FROM user_dialogue_history)"
            ).executeUpdateDelete()

            // 5. room_card_scene: 删除 scene_id 不存在于 room_dialogue_history 的记录（排除 NULL scene_id）
            deleted["room_card_scene"] = db.compileStatement(
                "DELETE FROM room_card_scene WHERE scene_id NOT IN (SELECT DISTINCT scene_id FROM room_dialogue_history WHERE scene_id IS NOT NULL)"
            ).executeUpdateDelete()

            // 6. room_dialogue_history: 删除 scene_id（非 NULL）不存在于 room_card_scene 的记录
            deleted["room_dialogue_history"] = db.compileStatement(
                "DELETE FROM room_dialogue_history WHERE scene_id IS NOT NULL AND scene_id NOT IN (SELECT DISTINCT scene_id FROM room_card_scene)"
            ).executeUpdateDelete()

            // 7. room_members: 删除 room_id 不存在于 room_card 的记录
            deleted["room_members"] = db.compileStatement(
                "DELETE FROM room_members WHERE room_id NOT IN (SELECT DISTINCT room_id FROM room_card)"
            ).executeUpdateDelete()

            // 8. room_dialogue_history_summary: 删除 room_history_id 不存在于 room_dialogue_history 的记录
            deleted["room_dialogue_history_summary"] = db.compileStatement(
                "DELETE FROM room_dialogue_history_summary WHERE CAST(room_history_id AS INTEGER) NOT IN (SELECT DISTINCT room_history_id FROM room_dialogue_history)"
            ).executeUpdateDelete()

            // 9. room_dialogue_events: 删除 scene_id（非 NULL）不存在于 room_card_scene 的孤儿事件
            deleted["room_dialogue_events"] = db.compileStatement(
                "DELETE FROM room_dialogue_events WHERE scene_id IS NOT NULL AND scene_id NOT IN (SELECT DISTINCT scene_id FROM room_card_scene)"
            ).executeUpdateDelete()

            // 10. user_dialogue_events: 删除 scene_id（非 NULL）不存在于 role_card_scene 的孤儿事件
            deleted["user_dialogue_events"] = db.compileStatement(
                "DELETE FROM user_dialogue_events WHERE scene_id IS NOT NULL AND scene_id NOT IN (SELECT DISTINCT scene_id FROM role_card_scene)"
            ).executeUpdateDelete()

            // 11. user_dialogue_events: 删除 source_history_id 不存在于 user_dialogue_history 的孤儿有效事件
            //（TEXT 雪花 ID 用字符串精确比较，不做 CAST 以防精度丢失；
            // 只清 ACTIVE——撤回产生的 SUPERSEDED 墓碑在源历史行删除后仍保留，供审计/变体切回恢复）
            deleted["user_dialogue_events_orphan_history"] = db.compileStatement(
                "DELETE FROM user_dialogue_events WHERE status = 'ACTIVE' AND source_history_id IS NOT NULL AND source_history_id NOT IN (SELECT DISTINCT history_id FROM user_dialogue_history)"
            ).executeUpdateDelete()

            // 12. role_live_state: 删除 scene_id 不存在于 role_card_scene 的孤儿角色实时状态
            deleted["role_live_state"] = db.compileStatement(
                "DELETE FROM role_live_state WHERE scene_id NOT IN (SELECT DISTINCT scene_id FROM role_card_scene)"
            ).executeUpdateDelete()

            val total = deleted.values.sum()
            if (total > 0) {
                val details = deleted.filter { it.value > 0 }
                    .map { "${it.key}=${it.value}" }
                    .joinToString(", ")
                AppLogger.d(TAG, "冗余数据清理完成，共删除 $total 条: $details")
            } else {
                AppLogger.d(TAG, "冗余数据清理完成，无冗余数据")
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "冗余数据清理失败: ${e.message}", e)
        }
    }
}
