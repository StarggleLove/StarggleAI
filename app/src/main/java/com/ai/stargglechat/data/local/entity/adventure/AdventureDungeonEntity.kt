// data/local/entity/adventure/AdventureDungeonEntity.kt
package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.json.JSONArray

/**
 * 完整副本实体：导演专属的结构层容器，一次独立 LLM 生成（async14），主角后进场。
 *
 * 设计定位（与伏笔子副本的关系）：
 * - 完整副本 = 脊骨：获得感锚定的最终目标（境界跃迁/情感事件）+ 成套配角 + 阶段规划 + 轮数预算 + 完成条件；
 * - 现有伏笔系统产出的子副本 = 血肉：在副本骨架内照常埋设/回收（adventure_foreshadowing.dungeon_id 打标归属）；
 * - 主 LLM 不注入本实体（只见子副本），完整副本仅导演 A/B 可见，防正文提前泄底。
 *
 * 生命周期：PENDING（已生成未激活） → ACTIVE（已注入导演，引子进场） → COMPLETED（完成条件达成）
 *           / ABANDONED（双生成防御淘汰/重置清场）。
 * 五段法（铺垫/冲突/危机/高潮/收获）作用于子副本执行层，不落本表；本表只跟踪阶段指针与轮数预算。
 *
 * 可变状态（status/currentStageIndex/roundsUsed）随回合快照拍摄（room_adventure_snapshot.dungeon_snapshot），
 * 重回时整行恢复——与 actor_schemes 的快照回滚口径一致。
 */
@Entity(
    tableName = "adventure_dungeon",
    indices = [
        Index(value = ["room_id", "scene_id"]),
        Index(value = ["status"])
    ]
)
data class AdventureDungeonEntity(
    @PrimaryKey
    @ColumnInfo(name = "dungeon_id")
    val dungeonId: String,                 // Snowflake ID

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    // === 核心设定（获得感锚定三元组） ===
    @ColumnInfo(name = "title")
    val title: String,                     // 副本名

    @ColumnInfo(name = "final_goal")
    val finalGoal: String,                 // 最终目标：定死为「获得什么」（如「成长到筑基」「确认关系」）

    @ColumnInfo(name = "completion_criteria")
    val completionCriteria: String,        // 完成条件：可判定的具象事件（代码侧据此确认 final_cleared）

    @ColumnInfo(name = "power_guarantee")
    val powerGuarantee: String? = null,    // 实力保底：主角+助力>反派（仅结算层保底，非过程轻松）

    @ColumnInfo(name = "entry_hook")
    val entryHook: String? = null,         // 引子：把主角引进副本的事件/NPC 钩子

    // === 阶段规划 ===
    @ColumnInfo(name = "stages_json")
    val stagesJson: String = "[]",         // 阶段列表 JSON：["练气中期:子目标X", ...]，每阶段一个子副本锚点

    @ColumnInfo(name = "current_stage_index")
    val currentStageIndex: Int = 0,        // 当前阶段指针（代码侧按 B 报 stage_cleared 推进）

    // === 总纲全文 ===
    @ColumnInfo(name = "dungeon_brief")
    val dungeonBrief: String,              // 1500-2000 字条目式总纲（cast/事件流程/道具/风土/反转反杀点位），导演注入用

    // === 轮数预算与用量 ===
    @ColumnInfo(name = "round_budget")
    val roundBudget: Int = 20,             // 轮数预算（跑不完保险丝：接近预算时注入硬窗口收敛文案）

    @ColumnInfo(name = "activated_round")
    val activatedRound: Long? = null,      // 激活轮次（首次注入导演的轮）

    @ColumnInfo(name = "rounds_used")
    val roundsUsed: Int = 0,               // 已消耗轮数（每轮注入时由服务层累加）

    // === 终点绑定 ===
    @ColumnInfo(name = "bound_foreshadow_id")
    val boundForeshadowId: String? = null, // 终点绑定的长线伏笔（完成即回收）

    // === 状态 ===
    @ColumnInfo(name = "status")
    val status: String = "PENDING",        // PENDING | ACTIVE | COMPLETED | ABANDONED

    @ColumnInfo(name = "genre_label")
    val genreLabel: String = "",           // 生成时的题材标签（追溯/统计用）

    // === 时间戳 ===
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
) {
    /**
     * 解析阶段列表为「阶段名:子目标」字符串数组；损坏 JSON 返回空列表（调用方降级为无阶段注入）。
     */
    fun stageList(): List<String> = try {
        val arr = JSONArray(stagesJson)
        (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** 当前阶段条目（越界返回 null：阶段已全部完成或 stages 为空）。 */
    fun currentStage(): String? = stageList().getOrNull(currentStageIndex)
}
