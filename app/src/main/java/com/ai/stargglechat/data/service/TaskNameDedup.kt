// data/service/TaskNameDedup.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity

/**
 * 任务去重键规范化 + 列表去重助手。
 *
 * 背景：LLM 每轮抽取「约定/委托/目标」类条件任务写入 room_role_task，近重复写法会被
 * 当作新任务重复登记（实测「周末与阿凯的饭局」vs「周末与阿凯饭局」、「阿凯留宿安排」vs
 * 「与阿凯留宿约定」），导致任务线展示重复、flash 注意力被稀释、可能按两个约定分别承接。
 *
 * 用法：
 * - [normalizeTaskDedupKey]：把任务名/描述折叠为去重键（仅判定用，不参与展示）。
 * - [dedupeTasks]：按名键 + 描述键去重，保留列表靠前（注册较早）条目，展示端兜底历史脏数据。
 * - 写入端（6.5h/6.5c）：用规范化键查重 + 批次内即时登记，堵住同批抽取内近重复。
 */
private val TASK_DEDUP_STRIP_REGEX = Regex("[^\\p{L}\\p{N}]")

/**
 * 规范化任务名/描述为去重键：去标点空白 → 去常见虚词（的/了）→ 去「与」前缀 → 小写。
 *
 * 名称写法漂移大的（如「阿凯留宿安排」vs「与阿凯留宿约定」）由 [dedupeTasks] 的描述键兜底
 * ——同一约定/目标的描述文本去掉标点后通常逐字相同。
 */
internal fun normalizeTaskDedupKey(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    return raw
        .replace(TASK_DEDUP_STRIP_REGEX, "")
        .replace("的", "").replace("了", "")
        .removePrefix("与")
        .lowercase()
}

/**
 * 按规范化任务名 + 任务描述去重，保留列表靠前（注册较早）的条目。
 *
 * 注意：去重基准应为「本人活跃任务」——调用方需先过滤 roleId 与状态（排除 DORMANT/已完成），
 * 否则已完成约定会被描述键误挡无法重新登记。
 */
internal fun dedupeTasks(tasks: List<RoomRoleTaskEntity>): List<RoomRoleTaskEntity> {
    val seenNameKeys = mutableSetOf<String>()
    val seenDescKeys = mutableSetOf<String>()
    return tasks.filter { t ->
        val nameKey = normalizeTaskDedupKey(t.taskName)
        val descKey = t.taskDesc?.let(::normalizeTaskDedupKey).orEmpty()
        val isDup = (nameKey.isNotBlank() && !seenNameKeys.add(nameKey)) ||
                (descKey.isNotBlank() && !seenDescKeys.add(descKey))
        !isDup
    }
}
