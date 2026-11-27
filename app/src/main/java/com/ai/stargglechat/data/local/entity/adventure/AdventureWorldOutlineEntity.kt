// data/local/entity/adventure/AdventureWorldOutlineEntity.kt
package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.json.JSONArray
import org.json.JSONObject

/**
 * 全书大纲实体：副本层之上的全视角世界书（跨地区故事链 + 势力网 + 跨区主线 + 全局终点）。
 *
 * 设计定位（与其他层的关系）：
 * - 大纲只写骨不写肉：谁/哪里/为什么/走向哪，具体剧情归导演 A/B，正文归主 LLM；
 * - 副本按大纲当前地区段生成（Phase 7 副本设计注入 buildDungeonContext 投影，region_action 推进地区指针），
 *   大纲不管副本；
 * - 注入纪律：导演 A 见当前地区段（含势力幕后计划，供设计因果链）；导演 B 与主 LLM 不直连大纲
 *   （防泄底，势力身份走 A 的选角通路）。
 *
 * 生命周期：一次独立 LLM 生成（async15）即 ACTIVE，单行制（UNIQUE(room_id)），无激活仪式；
 * 生成失败下一轮 Phase 6.9 幂等重试，绝不阻塞主流程。
 * 可变状态（currentRegionIndex）随回合快照拍摄（room_adventure_snapshot.outline_snapshot），
 * 重回时整行恢复——与 dungeon_snapshot 口径一致。
 */
@Entity(
    tableName = "adventure_world_outline",
    indices = [
        Index(value = ["room_id"], unique = true)   // 单行制兜底：一间房至多一份全书大纲
    ]
)
data class AdventureWorldOutlineEntity(
    @PrimaryKey
    @ColumnInfo(name = "outline_id")
    val outlineId: String,                 // Snowflake ID

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,                   // 来源场景（仅记录；大纲为房间级结构，进度以本表行为权威）

    @ColumnInfo(name = "user_id")
    val userId: String,

    // === 全局骨架 ===
    @ColumnInfo(name = "title")
    val title: String,                     // 大纲名（整局故事主线名）

    @ColumnInfo(name = "global_endpoint")
    val globalEndpoint: String,            // 全局终点：主角最终达成的境界/事件（治长线漂移的横向坐标）

    @ColumnInfo(name = "protagonist_anchor")
    val protagonistAnchor: String? = null, // 主角锚：卷入世界的起因 + 与金手指来历的挂钩（只引用不另造背景）

    // === 结构层 ===
    @ColumnInfo(name = "regions_json")
    val regionsJson: String = "[]",        // 地区链 JSON：[{name,tier,factions[],core_event,end_condition,exit}]

    @ColumnInfo(name = "main_lines_json")
    val mainLinesJson: String = "[]",      // 跨区主线 ≤3 条：["主线名:起点地区→中继→兑现地区", ...]

    @ColumnInfo(name = "current_region_index")
    val currentRegionIndex: Int = 0,       // 当前地区指针（副本生成 region_action=advance 时 +1）

    // === 状态 ===
    @ColumnInfo(name = "status")
    val status: String = "ACTIVE",         // 生成即 ACTIVE（单行制，无 PENDING 仪式）

    @ColumnInfo(name = "genre_label")
    val genreLabel: String = "",           // 生成时的题材标签（追溯/统计用）

    // === 时间戳 ===
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
) {
    /** 解析地区链；损坏 JSON 返回空列表（调用方降级为无大纲注入）。 */
    fun regionList(): List<OutlineRegion> = try {
        val arr = JSONArray(regionsJson)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val factionArr = o.optJSONArray("factions")
            val factions = if (factionArr == null) emptyList() else (0 until factionArr.length()).mapNotNull { j ->
                val f = factionArr.optJSONObject(j) ?: return@mapNotNull null
                val castArr = f.optJSONArray("core_cast")
                OutlineFaction(
                    name = f.optString("name"),
                    stance = f.optString("stance"),
                    coreCast = if (castArr == null) emptyList() else (0 until castArr.length()).mapNotNull { k ->
                        castArr.optString(k).takeIf { it.isNotBlank() }
                    },
                    secretPlan = f.optString("secret_plan"),
                    conflictWithPlayer = f.optString("conflict_with_player"),
                    involvement = f.optString("involvement")
                ).takeIf { it.name.isNotBlank() }
            }
            OutlineRegion(
                name = o.optString("name"),
                tier = o.optString("tier"),
                factions = factions,
                coreEvent = o.optString("core_event"),
                endCondition = o.optString("end_condition"),
                exit = o.optString("exit")
            ).takeIf { it.name.isNotBlank() }
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** 当前地区（越界返回 null：地区链已走完或 regions 为空）。 */
    fun currentRegion(): OutlineRegion? = regionList().getOrNull(currentRegionIndex)

    /**
     * 滚动延伸闸（Phase 6.9）：指针逼近地区链末段（距末段 ≤1 个地区）时需要延伸。
     * 段落追加后指针与新末端距离自然拉开（新段 3-6 个地区），闸自动关闭——无需行外延伸状态。
     * regions 为空（损坏降级）时永不延伸（无法续写）。
     */
    fun needsExtension(): Boolean {
        val regions = regionList()
        if (regions.isEmpty()) return false
        return regions.size - 1 - currentRegionIndex <= 1
    }

    /** 跨区主线列表（≤3 条，损坏 JSON 返回空列表）。 */
    fun mainLineList(): List<String> = try {
        val arr = JSONArray(mainLinesJson)
        (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }
    } catch (_: Exception) {
        emptyList()
    }

    companion object {
        /** 地区链序列化为 regions_json（落库前调用，损坏输入降级为空数组）。 */
        fun serializeRegions(regions: List<OutlineRegion>): String = try {
            val arr = JSONArray()
            regions.forEach { r ->
                val factionArr = JSONArray()
                r.factions.forEach { f ->
                    val castArr = JSONArray()
                    f.coreCast.forEach { castArr.put(it) }
                    factionArr.put(
                        JSONObject()
                            .put("name", f.name)
                            .put("stance", f.stance)
                            .put("core_cast", castArr)
                            .put("secret_plan", f.secretPlan)
                            .put("conflict_with_player", f.conflictWithPlayer)
                            .put("involvement", f.involvement)
                    )
                }
                arr.put(
                    JSONObject()
                        .put("name", r.name)
                        .put("tier", r.tier)
                        .put("factions", factionArr)
                        .put("core_event", r.coreEvent)
                        .put("end_condition", r.endCondition)
                        .put("exit", r.exit)
                )
            }
            arr.toString()
        } catch (_: Exception) {
            "[]"
        }

        /** 跨区主线序列化为 main_lines_json（落库前调用）。 */
        fun serializeMainLines(lines: List<String>): String = try {
            val arr = JSONArray()
            lines.filter { it.isNotBlank() }.forEach { arr.put(it) }
            arr.toString()
        } catch (_: Exception) {
            "[]"
        }

        /**
         * 滚动延伸的主线合并：旧主线在前原样保留（既有承诺不可删改），延伸新增按返回序追加去重，
         * 总量硬上限 3 条（旧满 3 条时新主线整体不收）。与 LLM 输出解耦——无论模型返回什么都可判定。
         */
        fun mergeMainLines(old: List<String>, new: List<String>): List<String> {
            val merged = old.filter { it.isNotBlank() }.toMutableList()
            new.forEach { line ->
                if (line.isNotBlank() && !merged.contains(line) && merged.size < 3) merged.add(line)
            }
            return merged
        }
    }
}

/** 大纲地区：跨地区故事链的一节。tier=境界阶/社会坐标档位（对齐全局终点）。 */
data class OutlineRegion(
    val name: String,
    val tier: String,
    val factions: List<OutlineFaction> = emptyList(),
    val coreEvent: String,                 // 本篇核心事件
    val endCondition: String,              // 结束条件（可判定的具象事件）
    val exit: String = ""                  // 出口：通往哪个地区、推进哪条主线
)

/** 大纲势力：敌/友/中立 + 幕后计划（全知，仅导演层可见）。 */
data class OutlineFaction(
    val name: String,
    val stance: String,                        // 敌 | 友 | 中立
    val coreCast: List<String> = emptyList(),  // 核心配角名册（"名字:身份"）
    val secretPlan: String = "",               // 幕后计划（未揭示前禁入正文）
    val conflictWithPlayer: String = "",       // 与主角的根本冲突
    val involvement: String = ""               // 主角如何被卷入
)
