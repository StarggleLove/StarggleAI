package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.adventure.AdventureDungeonEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 完整副本 prompt 构建与导演注入节测试（2026-09-01 副本系统落地）。
 *
 * 覆盖：
 * - DungeonPromptBuilder.buildSystemPrompt：获得感锚定 / 实力保底双口径（可赢性≠过程轻松）/ 世界内生 /
 *   条目式 brief 要求 / JSON 输出契约 / 禁 emoji
 * - GenrePromptConfig.getDungeonGoalTemplate：超凡（境界跃迁）vs 现代非超凡（情感/事业事件）分流
 * - buildDirectorDungeonSection：当前阶段标记 / 预算用量 / 保险丝硬收敛文案 / 防泄底纪律
 * - AdventureDungeonEntity.stageList/currentStage：阶段列表解析与越界降级
 */
class DungeonPromptTest {

    // ==================== 生成 system prompt ====================

    @Test
    fun `system prompt anchors final goal as permanent gain`() {
        val prompt = DungeonPromptBuilder.buildSystemPrompt(DungeonPromptBuilder.DungeonDesignInput(genreGoalTemplate = "模板"))
        assertTrue("获得感锚定必须写死（获得什么而非做完事）", prompt.contains("永久获得什么"))
        assertTrue("完成条件必须可判定具象事件", prompt.contains("可判定的具象事件"))
    }

    @Test
    fun `system prompt keeps winnable guarantee separate from easy process`() {
        val prompt = DungeonPromptBuilder.buildSystemPrompt(DungeonPromptBuilder.DungeonDesignInput(genreGoalTemplate = "模板"))
        assertTrue("实力保底=主角+助力>反派", prompt.contains("主角+助力 > 反派"))
        assertTrue("保底仅是结算层，非过程轻松（防赢得轻松泄张力）", prompt.contains("不是过程轻松"))
        assertTrue("反转/极限求生/反杀是默认张力装置", prompt.contains("反杀"))
    }

    @Test
    fun `system prompt requires world-born conflict and staged plan`() {
        val prompt = DungeonPromptBuilder.buildSystemPrompt(DungeonPromptBuilder.DungeonDesignInput(genreGoalTemplate = "模板"))
        assertTrue("副本矛盾必须世界内生（禁随机关卡模板）", prompt.contains("自然长出"))
        assertTrue("阶段规划 3-5 个（伏笔子副本锚点）", prompt.contains("3-5 个阶段"))
        assertTrue("条目式 brief 不要求通顺（高信息密度）", prompt.contains("不要求通顺"))
        assertTrue("轮数预算声明", prompt.contains("round_budget"))
    }

    @Test
    fun `system prompt declares json output contract`() {
        val prompt = DungeonPromptBuilder.buildSystemPrompt(DungeonPromptBuilder.DungeonDesignInput(genreGoalTemplate = "模板"))
        assertTrue("必须声明 JSON 输出格式", prompt.contains("\"dungeon\"") && prompt.contains("final_goal"))
        assertTrue("引子必须与最近剧情衔接（防进场生硬）", prompt.contains("entry_hook"))
    }

    @Test
    fun `system prompt contains no emoji`() {
        val prompt = DungeonPromptBuilder.buildSystemPrompt(DungeonPromptBuilder.DungeonDesignInput(genreGoalTemplate = "模板内容"))
        assertTrue("注入外部 LLM 的提示词禁止 emoji（外部系统对 emoji 报错）", prompt.hasNoEmoji())
    }

    // ==================== 题材目标模板分流 ====================

    @Test
    fun `supernatural template anchors realm breakthrough`() {
        val template = GenrePromptConfig.getDungeonGoalTemplate("仙侠,冒险")
        assertTrue("超凡流派=境界跃迁副本", template.contains("境界") && template.contains("跃迁"))
        assertTrue("禁一步登天（禁止跨多档）", template.contains("禁止跨多档"))
        assertTrue("助力按主角+助力>反派对账", template.contains("主角+助力 > 反派"))
    }

    @Test
    fun `modern template anchors concrete emotional milestone`() {
        val template = GenrePromptConfig.getDungeonGoalTemplate("都市,言情")
        assertTrue("现代流派=情感/事业事件副本", template.contains("落地事件"))
        assertTrue("完成条件必须有在场者/事实结果（防感情更好式空话）", template.contains("有在场者"))
    }

    @Test
    fun `null tags fall back to supernatural template`() {
        // 无标签默认超凡口径（与 resolve 的 DEFAULT 归超凡叙事规则一致）
        val template = GenrePromptConfig.getDungeonGoalTemplate(null)
        assertTrue(template.contains("境界"))
    }

    // ==================== 导演注入节 ====================

    private fun dungeon(
        activatedRound: Long? = 100L,
        stageIndex: Int = 1,
        roundBudget: Int = 20
    ) = AdventureDungeonEntity(
        dungeonId = "d1",
        roomId = "r1",
        sceneId = "s1",
        userId = "u1",
        title = "筑基之路",
        finalGoal = "成长到筑基期",
        completionCriteria = "当众突破至筑基",
        powerGuarantee = "主角+师兄 > 楼主",
        entryHook = "坊市偶遇师兄",
        stagesJson = """["练气圆满:拿下大比资格","筑基前夕:夺筑基丹","筑基:大比夺魁突破"]""",
        currentStageIndex = stageIndex,
        dungeonBrief = "总纲全文",
        roundBudget = roundBudget,
        activatedRound = activatedRound,
        status = "ACTIVE"
    )

    @Test
    fun `director section marks current stage`() {
        val section = DungeonPromptBuilder.buildDirectorDungeonSection(dungeon(stageIndex = 1), currentRound = 102L)
        assertTrue("当前阶段须有标记", section.contains("←当前"))
        assertTrue("阶段序号基于 index+1", section.contains("第 2/3 阶段"))
        assertTrue("弧线/指导须服务当前阶段子目标", section.contains("服务当前阶段子目标"))
    }

    @Test
    fun `director section computes rounds used from activation`() {
        val section = DungeonPromptBuilder.buildDirectorDungeonSection(dungeon(activatedRound = 100L), currentRound = 105L)
        assertTrue("已用轮数=当前轮-激活轮（差值口径，不依赖持久化累加）", section.contains("已用约 5 轮"))
    }

    @Test
    fun `director section adds fuse text near budget end`() {
        // roundBudget=8, 已用 6（activatedRound=100, currentRound=106）→ 剩 2 → 触发保险丝
        val section = DungeonPromptBuilder.buildDirectorDungeonSection(
            dungeon(activatedRound = 100L, roundBudget = 8), currentRound = 106L
        )
        assertTrue("剩余≤2轮必须注入硬收敛保险丝", section.contains("副本预算保险丝"))
        assertTrue("保险丝要求向完成条件收敛", section.contains("完成条件"))
    }

    @Test
    fun `director section without fuse when budget is healthy`() {
        val section = DungeonPromptBuilder.buildDirectorDungeonSection(
            dungeon(activatedRound = 100L, roundBudget = 20), currentRound = 106L
        )
        assertFalse("预算充裕时不得注入保险丝（防导演提前收束）", section.contains("副本预算保险丝"))
    }

    @Test
    fun `director section forbids leaking finale to prose`() {
        val section = DungeonPromptBuilder.buildDirectorDungeonSection(dungeon(), currentRound = 102L)
        assertTrue("须写明正文与角色禁止提前泄露终局（主 LLM 不注入本节的双保险）", section.contains("禁止提前泄露"))
    }

    @Test
    fun `director section contains no emoji`() {
        val section = DungeonPromptBuilder.buildDirectorDungeonSection(dungeon(), currentRound = 102L)
        assertTrue("导演注入节同样禁止 emoji", section.hasNoEmoji())
    }

    // ==================== 实体阶段解析 ====================

    @Test
    fun `stageList parses stages json`() {
        val d = dungeon()
        assertEquals(3, d.stageList().size)
        assertEquals("筑基前夕:夺筑基丹", d.stageList()[1])
    }

    @Test
    fun `currentStage returns null when index out of range`() {
        assertEquals("筑基前夕:夺筑基丹", dungeon(stageIndex = 1).currentStage())
        assertNull("越界降级为 null（阶段已全部完成）", dungeon(stageIndex = 3).currentStage())
    }

    @Test
    fun `stageList degrades to empty on broken json`() {
        val broken = dungeon().copy(stagesJson = "not json")
        assertEquals("损坏 JSON 返回空列表（注入降级，不崩溃）", 0, broken.stageList().size)
    }

    /** 注入外部 LLM 的提示词禁止 emoji：检查 emoji 主区与符号区（中文/全角标点不在检查区） */
    private fun String.hasNoEmoji(): Boolean =
        codePoints().noneMatch { cp -> (cp in 0x1F300..0x1FAFF) || (cp in 0x2600..0x27BF) }
}
