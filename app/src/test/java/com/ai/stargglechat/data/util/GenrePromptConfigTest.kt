package com.ai.stargglechat.data.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证超凡流派叙事合理性规则 [GenrePromptConfig.FANTASY_NARRATIVE_COHERENCE] 的
 * 「弱肉强食·怀璧其罪」小节（实力差距下敌/中NPC默认劫杀携宝主角）与
 * 「修炼优先·资源最大化」小节（生存压力/实力需求时优先修炼提升，资源不足才转探索）。
 * 两者均只注入超凡流派、不注入现代非超凡流派（都市/言情无修炼/劫杀生态）。
 */
class GenrePromptConfigTest {

    @Test
    fun `fantasy coherence enforces strong-eats-weak robbery at power gap`() {
        val fantasy = GenrePromptConfig.resolve("玄幻").narrativeCoherenceRules

        assertTrue("must enforce 弱肉强食 for transcendent worlds", fantasy.contains("弱肉强食·怀璧其罪"))
        assertTrue("must default hostile/neutral NPCs to robbery at power gap", fantasy.contains("默认反应是劫杀"))
        assertTrue("must forbid dumbing down for the protagonist's trade", fantasy.contains("禁止降智迁就主角"))
        assertTrue("must treat dungeons as competitive arena not theme park", fantasy.contains("竞争场而非主题乐园"))
        assertTrue("must require escape path per 麻烦 (not pure punishment)", fantasy.contains("危险与脱困并存"))
        assertTrue("must forbid a mortal commanding a high-realm cultivator", fantasy.contains("禁止凭空指使强者"))
        assertTrue("must enforce NPC realm×role self-consistency", fantasy.contains("境界/身份须与职能自洽"))
        // 2026-08-30 弱化：三选一合规检查 → 威胁默认真实落地 + 豁免须现场挣得（代价结算制）
        assertTrue("threat must land as real action by default", fantasy.contains("默认出手或按真实烈度威胁"))
        assertTrue("exemption must be earned in-plot, not declared", fantasy.contains("豁免须有现场经营的构建过程"))
        assertTrue("must forbid fake threats (suspicious but calm)", fantasy.contains("怀疑但风平浪静"))
        assertTrue("flaw must trigger NPC reaction (disguise vs probe)", fantasy.contains("破绽藏不住时NPC须有反应"))
    }

    @Test
    fun `fantasy coherence anchors plot core to genre experience with cost-based exploration`() {
        // 背景：实测超凡冒险连续三章以硬核线索推理为核心（探查解密接力），无成长/无压力/无冒险；
        // 三修曾「绝对禁止探查」；2026-08-30 四修弱化为「代价结算制」——探查是合法冒险引擎，
        // 但必须带实质碰撞/危险，越级按实力差距结算，收获与风险对账（危险免费，收获有价）
        val fantasy = GenrePromptConfig.resolve("玄幻").narrativeCoherenceRules

        assertTrue("must carry genre core anchor section", fantasy.contains("题材核心锚定（纵向成长主线）"))
        assertTrue("must define main axis as vertical self-revolution", fantasy.contains("主线剧情=主角的纵向自我革命"))
        assertTrue("must frame exploration as strength proof, not clue hunting", fantasy.contains("不是线索"))
        assertTrue("exploration is a legal and encouraged plot engine", fantasy.contains("是合法且鼓励的剧情引擎"))
        assertTrue("exploration must carry real collision/danger (no risk-free deduction)", fantasy.contains("探查/解密必须带实质碰撞或危险"))
        assertTrue("must forbid risk-free deduction filler", fantasy.contains("禁止无险解密水文"))
        assertTrue("clue gain alone is not a round reward", fantasy.contains("本身不构成轮次收获"))
        assertTrue("must settle overreach consequences by real power gap", fantasy.contains("按实力差距结算代价"))
        assertTrue("must erase plot armor on overreach", fantasy.contains("抹除主角光环"))
        assertTrue("chase is routine tension not execution", fantasy.contains("追杀是常规剧情张力而非处刑"))
        assertTrue("must keep escape path per 麻烦 rule (not pure punishment)", fantasy.contains("预留脱困或反杀出路"))
        assertTrue("high risk high reward is the default pricing", fantasy.contains("高风险高回报是默认定价"))
        assertFalse("must not license deduction as node/side-line/companion", fantasy.contains("伴随元素"))
        assertFalse("must not license deduction as side-line", fantasy.contains("辅线"))
    }

    @Test
    fun `all supernatural tags receive the genre core anchor rule`() {
        listOf("玄幻", "奇幻", "仙侠", "武侠", "游戏", "末世", "异能", "科幻").forEach { tag ->
            val rules = GenrePromptConfig.resolve(tag).narrativeCoherenceRules
            assertTrue("tag=$tag must carry 题材核心锚定 rule", rules.contains("题材核心锚定（纵向成长主线）"))
        }
    }

    @Test
    fun `modern coherence does not inject transcendent robbery rules`() {
        val modern = GenrePromptConfig.resolve("都市").narrativeCoherenceRules

        assertFalse("must not inject 弱肉强食 into modern worlds", modern.contains("弱肉强食"))
        assertFalse("must not mention 副本/秘境 competition in modern worlds", modern.contains("竞争场而非主题乐园"))
    }

    @Test
    fun `all supernatural tags receive the strong-eats-weak rule`() {
        listOf("玄幻", "奇幻", "仙侠", "武侠", "游戏", "末世", "异能", "科幻").forEach { tag ->
            val rules = GenrePromptConfig.resolve(tag).narrativeCoherenceRules
            assertTrue("tag=$tag must carry 弱肉强食 rule", rules.contains("弱肉强食·怀璧其罪"))
        }
    }

    @Test
    fun `all supernatural tags receive the cultivation-first rule`() {
        listOf("玄幻", "奇幻", "仙侠", "武侠", "游戏", "末世", "异能", "科幻").forEach { tag ->
            val rules = GenrePromptConfig.resolve(tag).narrativeCoherenceRules
            assertTrue("tag=$tag must carry 修炼优先 rule", rules.contains("修炼优先·资源最大化"))
            assertTrue("tag=$tag must prioritize cultivation when survival pressure", rules.contains("优先安排其最大化利用现有资源修炼提升境界实力"))
            assertTrue("tag=$tag must allow cultivation in first 1-2 arc rounds", rules.contains("修炼内容允许占据弧线方向前1-2轮"))
        }
    }

    @Test
    fun `modern coherence does not inject cultivation-first rule`() {
        listOf("都市", "言情", "都市言情").forEach { tag ->
            val rules = GenrePromptConfig.resolve(tag).narrativeCoherenceRules
            assertFalse("tag=$tag must not carry 修炼优先 rule", rules.contains("修炼优先·资源最大化"))
            assertFalse("tag=$tag must not mention 修炼/闭关", rules.contains("修炼"))
        }
    }

    @Test
    fun `hasSupernaturalTag detects any transcendent tag`() {
        listOf("玄幻", "奇幻", "仙侠", "武侠", "游戏", "科幻", "末世", "异能").forEach { tag ->
            assertTrue("tag=$tag must be recognized as supernatural", GenrePromptConfig.hasSupernaturalTag(tag))
        }
        assertTrue("都市+玄幻 combo must be recognized", GenrePromptConfig.hasSupernaturalTag("都市,玄幻"))
        assertTrue("multiple tags with one supernatural must be recognized", GenrePromptConfig.hasSupernaturalTag("言情,仙侠,游戏"))
    }

    @Test
    fun `hasSupernaturalTag excludes pure modern combos`() {
        assertFalse("纯言情不注入", GenrePromptConfig.hasSupernaturalTag("言情"))
        assertFalse("纯都市不注入", GenrePromptConfig.hasSupernaturalTag("都市"))
        assertFalse("言情+都市不注入", GenrePromptConfig.hasSupernaturalTag("都市,言情"))
        assertFalse("都市言情单标签不注入", GenrePromptConfig.hasSupernaturalTag("都市言情"))
        assertFalse("空白串不注入", GenrePromptConfig.hasSupernaturalTag(""))
        assertFalse("null不注入", GenrePromptConfig.hasSupernaturalTag(null))
    }

    @Test
    fun `isNonConflictSatisfyingType flags suspense and investigation loops`() {
        listOf(
            "真相逼近的悬疑感", "悬疑", "试探", "铺垫", "拉扯",
            "调查", "情报获取", "线索收集", "打听消息"
        ).forEach { type ->
            assertTrue("type='$type' must be non-conflict (lubricant)", GenrePromptConfig.isNonConflictSatisfyingType(type))
        }
    }

    @Test
    fun `isNonConflictSatisfyingType flags soft-tension buildup loops`() {
        // 软张力型铺垫循环：模型把试衣/群聊/私聊/展示等准备类章节写成 satisfyingType，
        // 无事件性碰撞——须判为非冲突型以触发升级门禁（实测 log：性张力积累/主动展示/主动探索）
        listOf(
            "情感满足+性张力积累",
            "琴儿主动展示身体+主动探索派对细节的欲望满足",
            "琴儿主动展示与身体反应带来的性张力满足",
            "性张力", "主动展示", "主动探索", "欲望满足", "羞耻"
        ).forEach { type ->
            assertTrue("type='$type' must be non-conflict (soft-tension buildup)", GenrePromptConfig.isNonConflictSatisfyingType(type))
        }
    }

    @Test
    fun `isNonConflictSatisfyingType does not flag conflict and combat types`() {
        listOf(
            "生死对决", "反杀打脸", "境界突破", "实力碾压", "极限逃生",
            "渡劫飞升", "守护之战", "炼丹制器", "计划权谋", "势力博弈", "剧情反转"
        ).forEach { type ->
            assertFalse("type='$type' must be conflict/combat (not lubricant)", GenrePromptConfig.isNonConflictSatisfyingType(type))
        }
        assertFalse("空白串不判为非冲突", GenrePromptConfig.isNonConflictSatisfyingType(""))
        assertFalse("null不判为非冲突", GenrePromptConfig.isNonConflictSatisfyingType("  "))
    }

    @Test
    fun `isNonConflictSatisfyingType keeps real payoff despite soft-tension words`() {
        // 含实质碰撞/收获标记的爽点即使带软张力词也判冲突型——防误伤真实爽点
        listOf(
            "主动展示实力的碾压打脸", "当众出丑羞耻反杀", "击败宿敌后的欲望满足",
            "主动探索秘境获得传承", "性张力拉满的生死对决"
        ).forEach { type ->
            assertFalse("type='$type' must be conflict (real payoff, not lubricant)", GenrePromptConfig.isNonConflictSatisfyingType(type))
        }
    }

    @Test
    fun `fantasy coherence enforces onboarding-guidance baseline`() {
        // 用户痛点：实测主角天赋异禀到宗门却全是刁难——无师傅、无师兄庇护、无温情、无人引导修炼。
        // 入门引导是当下应有之事（非伏笔承诺未来），须在题材层默认落地
        val fantasy = GenrePromptConfig.resolve("玄幻").narrativeCoherenceRules

        assertTrue("must carry onboarding-guidance baseline section", fantasy.contains("入门引导标配"))
        assertTrue("must default basic help on entering new faction", fantasy.contains("入门引导者"))
        assertTrue("must forbid all-cold all-obstacle environment", fantasy.contains("禁止全员冷漠刁难"))
        assertTrue("guidance must carry helper value pivot (no free angel)", fantasy.contains("禁止无支点天降贵人"))
        assertTrue("obstacles and help must coexist (no pure hostility)", fantasy.contains("禁止整个环境纯敌意无出口"))
        assertTrue("exemption resumes after escape", fantasy.contains("脱险后1-2轮内补上"))
    }

    @Test
    fun `all supernatural tags receive the onboarding-guidance rule`() {
        listOf("玄幻", "奇幻", "仙侠", "武侠", "游戏", "末世", "异能", "科幻").forEach { tag ->
            val rules = GenrePromptConfig.resolve(tag).narrativeCoherenceRules
            assertTrue("tag=$tag must carry 入门引导标配 rule", rules.contains("入门引导标配"))
        }
    }

    @Test
    fun `modern coherence does not inject onboarding-guidance rule`() {
        listOf("都市", "言情", "都市言情").forEach { tag ->
            val rules = GenrePromptConfig.resolve(tag).narrativeCoherenceRules
            assertFalse("tag=$tag must not carry 入门引导标配 rule", rules.contains("入门引导标配"))
        }
    }
}
