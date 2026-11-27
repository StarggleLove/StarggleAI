// data/service/PlayerStateCache.kt
package com.ai.stargglechat.data.service

/**
 * 玩家状态内存缓存
 *
 * 从 playerSnapshot 文本反序列化，供 applyWorldUpdate 增量操作，
 * 会话结束时序列化回 playerSnapshot 写入 history。
 *
 * 替代 room_user_adventure + room_user_asset 两张表。
 */
class PlayerStateCache {

    // ── 基础状态 ──
    var nowMapId: String? = null      // 当前地图 ID（解析时存地图名，写回时需转 ID）
    var nowMapName: String? = null    // 当前地图名（用于展示）
    var healthStatus: String? = null  // 生命状态
    var powerDescription: String? = null  // 实力描述（自由文本，如"精神阈值65，精神强度55，综合评价C级中阶机甲师"或"筑基期三层"）
    var wealthDescription: String? = null // 财富描述（自由文本，如"3500信用点"或"50金币 30银币"）
    var identity: String? = null      // 身份标签（逗号分隔，如"昊天宗外门弟子,铜牌猎人"）
    var codeName: String? = null      // 称号/别名（逗号分隔，如"疾风剑圣,屠龙者"）

    // ── 社会资本（真源：势力背景/声望/人脉——导演信息差对账的"真侧"素材，区别于各NPC主观认知impression）──
    var factionDescription: String? = null        // 势力背景/靠山（所属势力/组织、幕后背景、地位深度，区别于身份标签）
    var reputationDescription: String? = null     // 声望/名声（主角真实江湖名声，非某NPC对主角的印象）
    var connectionsDescription: String? = null    // 人脉（结识的、可动用/欠情的关键人物网络）

    // ── 资产列表 ──
    val assets: MutableList<CachedAsset> = mutableListOf()

    data class CachedAsset(
        val name: String,
        val type: String,        // item / equip / skill / material / special
        var quantity: Int,
        val desc: String? = null,
        val refId: String? = null,
        val isCore: Boolean = false
    )

    // ── 高潮优先级追踪状态 ──

    /**
     * 高潮优先级分层追踪器。
     *
     * 在每次叙事提取完成后由 [AdventureAgentService] 更新，
     * 下一轮上下文构造时由 [AgentPromptBuilder] 读取生成导演指令。
     *
     * 持久化方式：内联到 playerSnapshot 文本末尾行，格式（AI可读中文描述，仅输出非零字段）：
     * ```
     * 高潮追踪: 距S级高潮2轮, 连续B级1次
     * ```
     * 兼容旧格式 `consecutiveB=1,roundsSinceS=2` 的反序列化。
     * 字段全零时跳过输出，新 session 从零开始。
     */
    data class ClimaxState(
        var consecutiveBClimaxCount: Int = 0,
        var totalRoundsSinceLastS: Int = 0
    )

    val climaxState: ClimaxState = ClimaxState()

    // ── 从 playerSnapshot 文本反序列化 ──

    /**
     * 从 buildPlayerSnapshot 生成的文本格式解析。
     *
     * 格式：
     * ```
     * 位置: xx | 等级: xx [powerExt] | 生命: xx | 货币: xx
     * 金手指: name1(desc1), name2(desc2)
     * 道具: name×qty, name×qty
     * 装备: name1, name2
     * 技能: name1, name2
     * 任务: taskName(status)
     * ```
     */
    fun loadFromSnapshot(snapshot: String?) {
        if (snapshot.isNullOrBlank()) return

        // 清空旧状态，防止与快照数据合并污染
        assets.clear()
        nowMapId = null
        nowMapName = null
        healthStatus = null
        powerDescription = null
        wealthDescription = null
        identity = null
        codeName = null
        factionDescription = null
        reputationDescription = null
        connectionsDescription = null
        // 重置高潮追踪状态
        climaxState.consecutiveBClimaxCount = 0
        climaxState.totalRoundsSinceLastS = 0

        val lines = snapshot.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return

        // 第一行：基础状态（以 " | " 分隔）
        // 新格式: "位置: xx | 生命: xx"
        // 旧格式兼容: "位置: xx | 等级: xx | 生命: xx | 货币: xx"
        val firstLine = lines[0]
        for (part in firstLine.split("|")) {
            val trimmed = part.trim()
            when {
                trimmed.startsWith("位置:") -> nowMapName = trimmed.removePrefix("位置:").trim()
                trimmed.startsWith("生命:") -> healthStatus = trimmed.removePrefix("生命:").trim()
                // 旧格式兼容：等级和货币在新格式中已移到独立行
                // 旧格式数据直接作为初始描述文本，LLM 下轮会自行更新为新格式
                trimmed.startsWith("等级:") -> {
                    powerDescription = trimmed.removePrefix("等级:").trim()
                }
                trimmed.startsWith("货币:") -> {
                    wealthDescription = trimmed.removePrefix("货币:").trim()
                }
            }
        }

        // 后续行：身份、称号、实力描述、财富描述、资产和任务
        for (line in lines.drop(1)) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("实力描述:") -> {
                    // 「未知」为 toSnapshot 的空值占位：剔回 null，防把占位当真值读回——
                    // 导演/主 LLM 拿到「实力描述: 未知」会触发实力空白畏手畏脚（首轮实力坐标锚的对偶面）
                    val desc = trimmed.removePrefix("实力描述:").trim()
                    powerDescription = desc.takeIf { it.isNotBlank() && it != "未知" }
                }
                trimmed.startsWith("财富描述:") -> {
                    wealthDescription = trimmed.removePrefix("财富描述:").trim().takeIf { it.isNotBlank() }
                }
                trimmed.startsWith("身份:") -> identity = trimmed.removePrefix("身份:").trim().takeIf { it.isNotBlank() }
                trimmed.startsWith("称号:") -> codeName = trimmed.removePrefix("称号:").trim().takeIf { it.isNotBlank() }
                trimmed.startsWith("势力背景:") -> factionDescription = trimmed.removePrefix("势力背景:").trim().takeIf { it.isNotBlank() }
                trimmed.startsWith("声望:") -> reputationDescription = trimmed.removePrefix("声望:").trim().takeIf { it.isNotBlank() }
                trimmed.startsWith("人脉:") -> connectionsDescription = trimmed.removePrefix("人脉:").trim().takeIf { it.isNotBlank() }
                trimmed.startsWith("金手指:") -> {
                    val itemsStr = trimmed.removePrefix("金手指:").trim()
                    parseAssetList(itemsStr, "special", isCore = true)
                }
                trimmed.startsWith("道具:") -> {
                    val itemsStr = trimmed.removePrefix("道具:").trim()
                    parseAssetList(itemsStr, "item")
                }
                trimmed.startsWith("装备:") -> {
                    val itemsStr = trimmed.removePrefix("装备:").trim()
                    parseAssetList(itemsStr, "equip")
                }
                trimmed.startsWith("技能:") -> {
                    val itemsStr = trimmed.removePrefix("技能:").trim()
                    parseAssetList(itemsStr, "skill")
                }
                trimmed.startsWith("高潮追踪:") -> {
                    val content = trimmed.removePrefix("高潮追踪:").trim()
                    if (content.contains("=")) {
                        // 旧格式兼容: lastS=3,consecutiveB=1,roundsSinceS=2
                        for (pair in content.split(",")) {
                            val parts = pair.trim().split("=", limit = 2)
                            if (parts.size != 2) continue
                            val value = parts[1].trim()
                            when (parts[0].trim()) {
                                "consecutiveB" -> climaxState.consecutiveBClimaxCount = value.toIntOrNull() ?: 0
                                "roundsSinceS" -> climaxState.totalRoundsSinceLastS = value.toIntOrNull() ?: 0
                            }
                        }
                    } else {
                        // 新格式: 距S级高潮2轮, 连续B级1次
                        for (part in content.split(",")) {
                            val p = part.trim()
                            when {
                                p.contains("距S级高潮") -> {
                                    p.removePrefix("距S级高潮").removeSuffix("轮").trim()
                                        .toIntOrNull()?.let { climaxState.totalRoundsSinceLastS = it }
                                }
                                p.contains("连续B级") -> {
                                    p.removePrefix("连续B级").removeSuffix("次").trim()
                                        .toIntOrNull()?.let { climaxState.consecutiveBClimaxCount = it }
                                }
                            }
                        }
                    }
                }
                // 任务行忽略（任务由 RoomRoleTaskEntity 独立管理）
            }
        }
    }

    /**
     * 解析资产列表文本。
     * 格式：`name1(desc1), name2, name3`
     * 不再解析数量（name×qty），资产采用"有无"模式而非堆叠模式。
     */
    private fun parseAssetList(text: String, defaultType: String, isCore: Boolean = false) {
        if (text.isBlank()) return
        for (item in text.split(",")) {
            val s = item.trim()
            if (s.isBlank()) continue

            // 提取描述：name(desc) → name + desc
            val parenIdx = s.indexOf('(')
            val nameRaw: String
            val desc: String?
            if (parenIdx > 0 && s.endsWith(")")) {
                nameRaw = s.substring(0, parenIdx).trim()
                desc = s.substring(parenIdx + 1, s.length - 1).trim().takeIf { it.isNotBlank() }
            } else {
                nameRaw = s
                desc = null
            }

            // 剥离旧格式的数量后缀 ×N（兼容历史快照，当前 toSnapshot() 已不再输出 ×N）
            val crossIdx = nameRaw.indexOf('×')
            val name = if (crossIdx > 0) nameRaw.substring(0, crossIdx).trim() else nameRaw

            if (name.isNotBlank()) {
                assets.add(CachedAsset(
                    name = name,
                    type = defaultType,
                    quantity = 1,
                    desc = desc,
                    isCore = isCore
                ))
            }
        }
    }

    // ── 序列化为 playerSnapshot 文本 ──

    fun toSnapshot(): String {
        return buildString {
            // 第一行：位置 + 生命
            append("位置: ${nowMapName ?: "未知"}")
            append(" | 生命: ${healthStatus ?: "未知"}")
            append("\n")

            // 实力描述（自由文本，AI自行识别更新）
            append("实力描述: ${powerDescription ?: "未知"}\n")

            // 财富描述（自由文本，AI自行识别更新）
            append("财富描述: ${wealthDescription ?: "0"}\n")

            // 身份和称号
            if (!identity.isNullOrBlank()) append("身份: $identity\n")
            if (!codeName.isNullOrBlank()) append("称号: $codeName\n")
            if (!factionDescription.isNullOrBlank()) append("势力背景: $factionDescription\n")
            if (!reputationDescription.isNullOrBlank()) append("声望: $reputationDescription\n")
            if (!connectionsDescription.isNullOrBlank()) append("人脉: $connectionsDescription\n")

            // 金手指
            val coreAssets = assets.filter { it.isCore }
            if (coreAssets.isNotEmpty()) {
                append("金手指: ")
                append(coreAssets.joinToString(", ") { a ->
                    if (!a.desc.isNullOrBlank()) "${a.name}(${a.desc})" else a.name
                })
                append("\n")
            }

            // 普通资产按类型分组
            val normalAssets = assets.filter { !it.isCore }
            val items = normalAssets.filter { it.type.equals("item", ignoreCase = true) }
            val equips = normalAssets.filter { it.type.equals("equip", ignoreCase = true) }
            val skills = normalAssets.filter { it.type.equals("skill", ignoreCase = true) }

            if (items.isNotEmpty()) {
                append("道具: ")
                append(items.joinToString(", ") { it.name })
                append("\n")
            }
            if (equips.isNotEmpty()) {
                append("装备: ")
                append(equips.joinToString(", ") { it.name })
                append("\n")
            }
            if (skills.isNotEmpty()) {
                append("技能: ")
                append(skills.joinToString(", ") { it.name })
                append("\n")
            }

            // 高潮追踪状态（仅输出有意义的非零字段，AI可读的中文描述）
            val cs = climaxState
            val climaxParts = mutableListOf<String>()
            if (cs.totalRoundsSinceLastS > 0) climaxParts.add("距S级高潮${cs.totalRoundsSinceLastS}轮")
            if (cs.consecutiveBClimaxCount > 0) climaxParts.add("连续B级${cs.consecutiveBClimaxCount}次")
            if (climaxParts.isNotEmpty()) {
                append("高潮追踪: ${climaxParts.joinToString(", ")}\n")
            }
        }.trimEnd()
    }

    // ── 资产操作 ──

    fun findAsset(name: String): CachedAsset? {
        return assets.find { it.name.equals(name, ignoreCase = true) }
    }

    fun hasAsset(name: String): Boolean {
        return assets.any { it.name.equals(name, ignoreCase = true) }
    }

    fun addAsset(
        name: String,
        type: String,
        quantity: Int = 1,
        desc: String? = null,
        refId: String? = null,
        isCore: Boolean = false
    ) {
        val existingIdx = assets.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (existingIdx >= 0) {
            // 已有资产：仅更新描述（不累加数量，避免 LLM 重新注册已有物品导致 x2/x3）
            val existing = assets[existingIdx]
            if (!desc.isNullOrBlank() && existing.desc.isNullOrBlank()) {
                assets[existingIdx] = existing.copy(desc = desc)
            }
        } else {
            assets.add(CachedAsset(name, type, quantity, desc, refId, isCore))
        }
    }

    /**
     * 移除资产（"有无"模式：资产要么存在要么不存在，不做数量扣减）。
     * 调用方注意：同一资产只保留一份，移除即全量删除。
     */
    fun removeAsset(name: String): Boolean {
        val existing = findAsset(name) ?: return false
        assets.remove(existing)
        return true
    }

    /**
     * 强制覆盖资产描述（金手指解锁进度渲染用）。
     *
     * 与 [addAsset] 的差异：addAsset 同名时只在旧 desc 为空时补写，金手指揭露进度需要每次
     * 回收解锁后刷新 desc（如「已揭露1/3层；功能:驭雷」）——旧 desc 非空也须覆盖。
     *
     * @return 是否命中并更新（资产不存在时 false，调用方可据此降级）
     */
    fun updateAssetDesc(name: String, desc: String): Boolean {
        val idx = assets.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (idx < 0) return false
        assets[idx] = assets[idx].copy(desc = desc.takeIf { it.isNotBlank() })
        return true
    }

    // ── 状态变更 ──

    fun moveTo(mapId: String?, mapName: String? = null) {
        nowMapId = mapId
        if (mapName != null) nowMapName = mapName
    }

    fun updateHealth(status: String?) {
        healthStatus = status
    }

    fun updatePowerDescription(desc: String?) {
        powerDescription = desc
    }

    fun updateWealthDescription(desc: String?) {
        wealthDescription = desc
    }

    fun updateFactionDescription(desc: String?) {
        factionDescription = desc
    }

    fun updateReputationDescription(desc: String?) {
        reputationDescription = desc
    }

    fun updateConnectionsDescription(desc: String?) {
        connectionsDescription = desc
    }

    // ── 工具方法 ──

    fun isInitialized(): Boolean {
        return nowMapName != null || healthStatus != null || powerDescription != null || assets.isNotEmpty()
    }
}
