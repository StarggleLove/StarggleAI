// network/agent/TurnDirectorLite.kt
package com.ai.stargglechat.network.agent

import com.ai.stargglechat.network.service.RoomAdventureCallService

/**
 * 自由冒险的回合导演结果（前置，每轮 1 跳）。
 *
 * 一个调用同时完成两件事：
 * 1. 结算上一轮已发生的事实（[worldChanges]，复用 6.5d 的数据形态与落库通道）；
 * 2. 给本轮主叙事一个轻量场景锚点（[scene]）与 0~2 条 NPC 动向（[npcMoves]）。
 *
 * 不再有章节卡、弧线、step/duration、高潮节拍、伏笔排期。
 */
data class TurnDirectorLiteResult(
    val recap: String = "",
    val worldChanges: RoomAdventureCallService.WorldStateChanges =
        RoomAdventureCallService.WorldStateChanges(),
    val scene: SceneAnchor = SceneAnchor(),
    val npcMoves: List<NpcMove> = emptyList(),
    /** 具名 NPC 建档/更新（0~3 条）；由调用方复用 reconcileNpcs 落 room_map_role_info。 */
    val npcUpdates: List<NpcUpdate> = emptyList()
)

/**
 * B-lite 的 NPC 建档输出。
 * 字段口径对齐 room_map_role_info；空白字段不覆盖旧值。
 */
data class NpcUpdate(
    val name: String,
    val action: String,          // CREATE / UPDATE
    val identity: String = "",
    val appearance: String = "",
    val persona: String = "",
    val attitude: String = "",
    val memo: String = "",
    val secretPlan: String = ""
)

data class SceneAnchor(
    val location: String = "",
    val situation: String = "",
    val pressure: String = "",
    val opportunity: String = "",
    val hooks: List<String> = emptyList()
)

data class NpcMove(
    val actor: String,
    val move: String,
    val consequence: String = ""
)

data class TurnDirectorLiteInput(
    val userMessage: String,
    val previousAiReply: String?,
    val sceneDescription: String?,
    val userMainSettings: String?,
    val playerSnapshot: String?,
    val sceneNpcSummary: String?,
    val taskLinesSummary: String?
)

/**
 * 自由冒险 B-lite 提示词。
 *
 * 与小说版导演 B 的区别：只输出「上轮结算 + 本轮轻锚点」，不做章节设计；
 * 状态字段沿用 6.5d 的根级 key，落库直接复用 parseWorldStateResponse，不新增状态通道。
 */
object TurnDirectorLitePrompt {

    fun system(): String = """
你是自由冒险的场景导演。你的职责只有两件事：
1. 结算上一轮已经发生的事实（物品、生命、位置、任务、NPC 变化）；
2. 为本轮主叙事提供一个轻量场景锚点。

[P0] 用户本轮发言是最高优先级输入。用户明确要做什么，就围绕它推进；禁止替用户做决定，禁止改写用户意图。
[P0] 只依据给定材料结算与规划，禁止凭空发明世界设定、NPC、物品或关系。
[P0] 世界独立运转：NPC/势力有自己的目的，可在 npc_moves 中推进 0~2 条，不迎合主角。
[P0] 不重复上一轮已经发生的情节、对话和揭示。
[P1] 锚点是方向，不是逐句脚本；主叙事可以自由发挥。
[P1] 上一轮没有发生的变化不要虚构；无法确定就留空。
[P1] 这是自由冒险，不是小说章节：不设计章节名、弧线、高潮节拍或结局。

## 世界状态结算口径
- 只结算「上一轮正文」中已经发生的事实，不结算本轮尚未发生的。
- 资产：正文明确获得/失去才记录；模糊提及不记录。
- 生命：只记录明确受伤、恢复或死亡。
- 位置：只记录主角明确移动到的新地点。
- 任务：只记录明确完成的目标。
- 财富/实力/身份/称号：只在正文明确改变时更新，写完整描述。
- 如果「主角当前状态」中位置/实力/财富仍为未知，可从场景设定、上一轮正文或主角设定中提取一次初始值；只写材料明确支持的内容，不确定就留空。

## NPC 建档口径
- 上一轮正文出现的具名 NPC，若不在「当前场景 NPC」中，输出 CREATE；已在场且身份/状态有变化，输出 UPDATE；无变化不输出。
- name 用正文中的稳定称呼；identity/appearance/persona/attitude/memo 只写材料明确支持的内容；secret_plan 只写正文已揭示的秘密或计划，不推测隐藏内容。
- 每轮最多 3 条；没有则输出空数组。

## 场景锚点口径
- 直接承接上一轮结束状态或用户本轮指令，给 2~4 个可交互钩子。
- 钩子是可被用户选择、利用或对抗的具体事件、人物或机会，不写主角的决定。
- 不预写本轮结局，不代替主叙事写台词。
严格输出 JSON，不要输出额外解释。
    """.trimIndent()

    fun user(input: TurnDirectorLiteInput): String = buildString {
        append("## 上一轮正文（已发生事实）\n")
        append(trimMiddle(input.previousAiReply, head = 1500, tail = 1500).ifBlank { "无（首轮）" })
        append("\n\n## 本轮用户发言 [P0]\n")
        append(input.userMessage.take(1200))
        append("\n\n## 场景设定\n")
        append(input.sceneDescription?.take(2000).orEmpty().ifBlank { "无" })
        append("\n\n## 主角设定\n")
        append(input.userMainSettings?.take(1200).orEmpty().ifBlank { "无" })
        append("\n\n## 主角当前状态\n")
        append(input.playerSnapshot?.take(1200).orEmpty().ifBlank { "无" })
        append("\n\n## 当前场景 NPC\n")
        append(input.sceneNpcSummary?.take(1500).orEmpty().ifBlank { "无" })
        append("\n\n## 当前任务\n")
        append(input.taskLinesSummary?.take(800).orEmpty().ifBlank { "无" })
        append("\n\n## 输出 JSON（严格按此结构；无内容用空数组或空字符串）\n")
        append(JSON_TEMPLATE)
    }

    /** 保头 + 保尾，避免长正文把锚点指令挤出上下文。 */
    private fun trimMiddle(text: String?, head: Int, tail: Int): String {
        val value = text?.trim().orEmpty()
        if (value.length <= head + tail) return value
        return value.take(head) + "\n……（中段省略）……\n" + value.takeLast(tail)
    }

    private val JSON_TEMPLATE = """
{
  "recap": "上一轮一句话（首轮为空字符串）",
  "assets_gained": [{"name":"","type":"item|equip","acquire_type":"","desc":"","owner":"","is_core":false}],
  "assets_removed": [{"name":"","qty":1,"owner":""}],
  "skills_used": [{"name":"","desc":"","target":""}],
  "health_changes": [{"target":"","status":""}],
  "tasks_completed": [{"task_name":""}],
  "new_maps": [{"name":"","desc":"","level":1,"parent_map_name":""}],
  "identity_changes": [{"identity":"","owner":""}],
  "code_name_changes": [{"code_name":"","owner":""}],
  "location_changes": [{"map_name":""}],
  "wealth_description": [{"description":"","owner":""}],
  "power_description": [{"description":"","owner":""}],
  "social_capital": [{"type":"faction|reputation|connections","description":""}],
  "npc_updates": [{"name":"","action":"CREATE|UPDATE","identity":"","appearance":"","persona":"","attitude":"","memo":"","secret_plan":""}],
  "npc_moves": [{"actor":"","move":"","consequence":""}],
  "scene": {
    "location": "",
    "situation": "",
    "pressure": "",
    "opportunity": "",
    "hooks": ["可交互钩子1", "可交互钩子2"]
  }
}
    """.trimIndent()
}
