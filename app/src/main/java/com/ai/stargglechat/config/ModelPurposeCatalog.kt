// config/ModelPurposeCatalog.kt
package com.ai.stargglechat.config

/**
 * 分路模型配置页的一行描述。
 *
 * [purpose] 与 [ServerConfig.PURPOSE_MAIN] / [ServerConfig.AsyncPurpose] 一一对应，
 * 是 LlmConfigResolver 查绑定表时使用的键；title/description 仅用于 UI。
 */
data class ModelPurposeDescriptor(
    val purpose: String,
    val title: String,
    val description: String,
    val group: String
)

/**
 * 16 路模型路由的稳定清单（main + async1..async15）。
 *
 * 新增/调整分路时必须同步这里与 [ServerConfig.AsyncPurpose]；
 * ModelPurposeCatalogTest 会锁死「16 路各出现一次」的契约。
 */
object ModelPurposeCatalog {

    private const val GROUP_MAIN = "主叙事"
    private const val GROUP_DIRECTOR = "导演"
    private const val GROUP_MEMORY = "记忆与状态"
    private const val GROUP_WORLD = "世界构建"
    private const val GROUP_GENERIC = "通用"

    val all: List<ModelPurposeDescriptor> = listOf(
        ModelPurposeDescriptor(
            purpose = ServerConfig.PURPOSE_MAIN,
            title = "主叙事",
            description = "每轮正文的流式生成",
            group = GROUP_MAIN
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.DIRECTOR_OUTLINE,
            title = "导演 A · 弧线方向",
            description = "跨轮剧情弧线、选角与脑洞池",
            group = GROUP_DIRECTOR
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.DIRECTOR_PREVIEW,
            title = "导演 B · 剧情指导",
            description = "本轮章节报告与剧情指导",
            group = GROUP_DIRECTOR
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.DIRECTOR_REVIEW,
            title = "导演 C · 复盘",
            description = "自检、意图兑现与主角行动计划",
            group = GROUP_DIRECTOR
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.ACTOR_SCHEMES,
            title = "导演 D · 角色谋划",
            description = "NPC / 势力的独立行动线",
            group = GROUP_DIRECTOR
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.SUMMARIZE_REPLY,
            title = "正文摘要",
            description = "每轮正文摘要",
            group = GROUP_MEMORY
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.CONVERSATION_MEMORY,
            title = "老旧记忆总结",
            description = "长程对话记忆累积",
            group = GROUP_MEMORY
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.MEMORY_SUMMARY,
            title = "记忆摘要与任务",
            description = "摘要与条件型任务提取",
            group = GROUP_MEMORY
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.CHARACTER_SNAPSHOT,
            title = "角色快照",
            description = "角色即时状态增量更新",
            group = GROUP_MEMORY
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.MEMORY_INDEX,
            title = "记忆索引",
            description = "交互 NPC、伏笔与关键片段",
            group = GROUP_MEMORY
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.WORLD_RECONCILE,
            title = "世界状态对账",
            description = "资产、任务、地图、身份等变更",
            group = GROUP_MEMORY
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.NPC_RECONCILE,
            title = "NPC 对账",
            description = "新建与更新 NPC 档案",
            group = GROUP_MEMORY
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.WORLD_FOUNDATION,
            title = "世界基础构建",
            description = "首轮主线、资产、NPC 提取",
            group = GROUP_WORLD
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.DUNGEON_DESIGN,
            title = "完整副本设计",
            description = "低频生成完整副本总纲",
            group = GROUP_WORLD
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.WORLD_OUTLINE_DESIGN,
            title = "全书大纲设计",
            description = "低频生成地区链与势力网",
            group = GROUP_WORLD
        ),
        ModelPurposeDescriptor(
            purpose = ServerConfig.AsyncPurpose.GENERIC_CHAT,
            title = "通用后台对话",
            description = "普通聊天、群聊、建议等",
            group = GROUP_GENERIC
        )
    )

    /** 按 UI 展示顺序分组；组内顺序与 [all] 一致。 */
    val groups: List<Pair<String, List<ModelPurposeDescriptor>>> =
        listOf(GROUP_MAIN, GROUP_DIRECTOR, GROUP_MEMORY, GROUP_WORLD, GROUP_GENERIC)
            .map { group -> group to all.filter { it.group == group } }
            .filter { it.second.isNotEmpty() }

    /**
     * 自由冒险模式实际使用的分路：主叙事 + 回合导演 B-lite。
     * 其余分路保留在 [all] 中，仅旧小说模式回滚时需要在配置页展示。
     */
    val freeAdventure: List<ModelPurposeDescriptor> = all.filter {
        it.purpose == ServerConfig.PURPOSE_MAIN ||
            it.purpose == ServerConfig.AsyncPurpose.DIRECTOR_PREVIEW
    }

    /** 自由冒险模式下的分组视图（只含 [freeAdventure]）。 */
    val freeAdventureGroups: List<Pair<String, List<ModelPurposeDescriptor>>> =
        groups.map { (group, descriptors) ->
            group to descriptors.filter { descriptor ->
                freeAdventure.any { it.purpose == descriptor.purpose }
            }
        }.filter { it.second.isNotEmpty() }
}
