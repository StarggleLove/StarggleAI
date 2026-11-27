// data/local/entity/adventure/ActorSchemeEntity.kt
package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 角色/势力独立谋划表（世界独立运转的跨轮状态层）。
 *
 * 每个核心角色/势力是一套独立自洽的行为系统——拥有自己的目标、动机与行动节律，
 * 在主角不在场时照常推进。本表持久化这些**推进态**谋划，供导演每轮读取、
 * 跨轮追踪（进展到哪步、何时何地引爆），主角计划与它们交叉时才发生碰撞。
 *
 * 与既有 `room_map_role_info.secret_plan`（每 NPC 静态"秘密/计划/战略布局"）的关系：
 * secret_plan 是**动机种子**（静态设定），本表是**在其上的推进态**（current_step/next_move/timeline
 * 每轮前移）。导演提取调用 D 对照 secret_plan 作动机来源，避免两套计划源漂移。
 *
 * 作用域：**room 级**（非 scene 级）——势力的谋划横跨场景推进，主角换场景时世界照转，
 * 谋划不因场景切换而失忆。每 actor 一行（唯一索引 actor_name+room_id，REPLACE 幂等 upsert）。
 *
 * 生命周期：ACTIVE（活跃推进） → RESOLVED（已兑现/收束） / DROPPED（放弃）。
 */
@Entity(
    tableName = "adventure_actor_scheme",
    indices = [
        Index(value = ["room_id"]),
        Index(value = ["status"]),
        Index(value = ["actor_name", "room_id"], unique = true)
    ]
)
data class ActorSchemeEntity(
    @PrimaryKey
    @ColumnInfo(name = "scheme_id")
    val schemeId: String,              // Snowflake ID

    @ColumnInfo(name = "actor_name")
    val actorName: String,             // 角色/势力名（唯一标识，upsert 键）

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "goal")
    val goal: String,                  // 独立目标（≤40字）

    @ColumnInfo(name = "motive")
    val motive: String? = null,        // 动机来源（对照 secret_plan/既有暗线，≤40字）

    @ColumnInfo(name = "current_step")
    val currentStep: String = "",      // 当前进展到哪步（≤60字）

    @ColumnInfo(name = "next_move")
    val nextMove: String = "",         // 下一步行动（≤60字）

    @ColumnInfo(name = "conflict_with_player")
    val conflictWithPlayer: String = "", // 与主角计划的冲突点（≤40字），无则空

    @ColumnInfo(name = "timeline")
    val timeline: String = "",         // 引爆时间线（如"2轮后""已启动"，≤40字）

    @ColumnInfo(name = "status")
    val status: String = "ACTIVE",     // ACTIVE | RESOLVED | DROPPED

    @ColumnInfo(name = "updated_round_id")
    val updatedRoundId: Long,          // 最近更新轮次序号（roomHistoryId）

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
