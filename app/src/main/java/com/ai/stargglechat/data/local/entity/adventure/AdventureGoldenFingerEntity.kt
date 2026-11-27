// data/local/entity/adventure/AdventureGoldenFingerEntity.kt
package com.ai.stargglechat.data.local.entity.adventure

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.json.JSONArray
import org.json.JSONObject

/**
 * 金手指实体：主角核心成长依赖的功能真源 + 来历之谜的持久层。
 *
 * 设计定位（与资产 is_core 标记的关系）：
 * - 旧资产提取只产出 name + desc(≤30字)，下游撑不起「核心成长依赖」的角色——本表补齐
 *   硬功能机制/不可替代原因/限制代价/成长路径四元真源，导演 A/B 据此排期助力与考验；
 * - 来历之谜由 AI 完全编造，分 2-4 层（layers_json），每层回收（A-GOLD 伏笔回收）=
 *   揭露一层 + 解锁一项功能；revealed_layers 是持久进度（场景切换权威，快照仅管重回回滚）；
 * - 注入分层防泄底：导演 A/B 见全貌（GoldenFingerPromptBuilder 注入），主 LLM 只见
 *   已解锁功能与已揭露层（full_text 安全表设定 + recycle unlock 渲染），隐藏层永不入正文链路。
 *
 * 反套路约束（提示词层执行，本表只存结果）：默认禁系统面板/签到/老爷爷，用户设定明确写了则豁免；
 * 常态下世界唯一；无金手指文章不建行（阶段性助力由 A-ALLY 承担）。
 *
 * 生命周期：SEED（种子：三源扫描命中或中途获得，仅 name/form 级信息）
 *           → ACTIVE（导演 B 补全 golden_finger_complete 后落全字段，注册 A-GOLD 伏笔）。
 * 终层揭露后 A-GOLD 伏笔行代码侧置 RESOLVED，但本表行保持 ACTIVE（功能常驻，来历线已完结）。
 *
 * 可变状态（revealed_layers）随回合快照拍摄（room_adventure_snapshot.golden_finger_snapshot），
 * 重回时整行恢复——与 dungeon_snapshot 口径一致。
 */
@Entity(
    tableName = "adventure_golden_finger",
    indices = [
        Index(value = ["room_id"], unique = true)   // 常态唯一兜底：一间房至多一条金手指线
    ]
)
data class AdventureGoldenFingerEntity(
    @PrimaryKey
    @ColumnInfo(name = "golden_finger_id")
    val goldenFingerId: String,            // Snowflake ID

    @ColumnInfo(name = "room_id")
    val roomId: String,

    @ColumnInfo(name = "scene_id")
    val sceneId: String,                   // 来源场景（仅记录；进度以本表行为权威，防场景切换丢失）

    // === 种子信息（SEED 态即有） ===
    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "form")
    val form: String = "",                 // 形态：物品/能力/血脉/系统等（≤20字）

    @ColumnInfo(name = "function_brief")
    val functionBrief: String = "",        // 种子级功能简述（提取期 ≤60字；补全后被 mechanism 取代语义）

    @ColumnInfo(name = "source_quote")
    val sourceQuote: String = "",          // 三源命中的原文引用（追溯用，≤80字）

    // === 补全真源（ACTIVE 态落全） ===
    @ColumnInfo(name = "mechanism")
    val mechanism: String? = null,         // 硬功能机制：可结算的效果描述（主LLM可写/导演可作助力源/safety_core可引）

    @ColumnInfo(name = "uniqueness")
    val uniqueness: String? = null,        // 不可替代原因 + 世界唯一口径

    @ColumnInfo(name = "limits")
    val limits: String? = null,            // 限制与代价（硬核可结算的另一面）

    @ColumnInfo(name = "growth_path")
    val growthPath: String? = null,        // 成长路径：境界挂钩的升级排期（导演按此铺揭示/解锁节奏）

    @ColumnInfo(name = "hook")
    val hook: String? = null,              // A-GOLD 伏笔勾子（表层悬念，主LLM可见，不含隐藏层内容）

    // === 来历之谜分层 ===
    @ColumnInfo(name = "layers_json")
    val layersJson: String = "[]",         // [{layer,title,content,unlock}]，content=隐藏来历（仅导演可见）

    @ColumnInfo(name = "revealed_layers")
    val revealedLayers: Int = 0,           // 已揭露层数（每层 A-GOLD 回收 +1；终层=来历线完结）

    // === 状态 ===
    @ColumnInfo(name = "status")
    val status: String = "SEED",           // SEED | ACTIVE

    @ColumnInfo(name = "source_round")
    val sourceRound: Long? = null,         // 种子提取轮次（追溯用）

    // === 时间戳 ===
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
) {
    /** 解析来历分层列表；损坏 JSON 返回空列表（调用方降级为无层注入）。 */
    fun layerList(): List<GoldenFingerLayer> = try {
        val arr = JSONArray(layersJson)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            GoldenFingerLayer(
                layer = o.optInt("layer", i + 1),
                title = o.optString("title"),
                content = o.optString("content"),
                unlock = o.optString("unlock")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** 已揭露层（按 layer 序号 ≤ revealedLayers），供注入时拼「已解锁功能」清单。 */
    fun revealedLayerList(): List<GoldenFingerLayer> =
        layerList().filter { it.layer <= revealedLayers }

    /** 是否已补全（ACTIVE 态真源齐备）。 */
    fun isActive(): Boolean = status == "ACTIVE"

    companion object {
        /** 分层列表序列化为 layers_json（落库前调用，损坏输入降级为空数组）。 */
        fun serializeLayers(layers: List<GoldenFingerLayer>): String = try {
            val arr = JSONArray()
            layers.forEach { l ->
                arr.put(
                    JSONObject()
                        .put("layer", l.layer)
                        .put("title", l.title)
                        .put("content", l.content)
                        .put("unlock", l.unlock)
                )
            }
            arr.toString()
        } catch (_: Exception) {
            "[]"
        }
    }
}

/** 金手指来历单层：layer=序号(1起)，content=隐藏来历（仅导演可见），unlock=该层揭露时解锁的功能。 */
data class GoldenFingerLayer(
    val layer: Int,
    val title: String,
    val content: String,
    val unlock: String
)
