package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导演B 消息分层结构契约（2026-09-11 提示词结构重排）。
 *
 * 布局：
 * ```
 * [system] 固定基础规则（稳定前缀，吃 prompt 缓存）
 *          → ## 背景资料（仅作参考，禁止重复抄袭）
 *          → ## 本轮任务输入（须执行）
 * [user]   硬指令 + JSON 输出契约（贴生成点）
 * ```
 *
 * 三条必须有测试兜住的理由：
 * 1. **输出契约必须在 user 层末尾**。原结构把模板放在 system 最末，但 system 之后还压着整个
 *    user message（2 万余字符素材），模板离生成点过远——实测模型丢掉 plot_preview 外壳、把内层
 *    字段平铺在根对象上，parser 判空报「重跑导演B产出为空」，且重跑复用同一 prompt 故连续失败。
 *    谁把模板挪回 system 必须让这条测试红。
 * 2. **user 层只能是硬指令 + 输出契约**，不得回流任何资料——资料塞进 user 会稀释硬指令。
 * 3. **背景资料区不得盖住任务输入区**。「仅作参考、禁止重复抄袭」只适用于背景资料；弧线方向/
 *    脑洞池/舞台清单/弧线标签/遗留赌注是**须执行**的输入，被套上「仅作参考」等于把强制项
 *    降级为可选项（B 会少激活脑洞、漏对账赌注、无视弧线方向）。
 */
class DirectorPreviewPromptLayoutTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    private val baseRules = "基础规则标记：指导定位/字段定义/终检清单"
    private val context = "背景资料标记：世界地图/NPC现状/上一轮AI回复"
    private val taskInput = "任务输入标记：弧线方向/脑洞池/遗留赌注"

    private fun systemContent() =
        service.buildDirectorPreviewSystemContent(baseRules, context, taskInput)

    private fun userContent() = service.buildDirectorPreviewUserContent()

    @Test
    fun `rules stay first so the stable prefix remains cacheable`() {
        val system = systemContent()

        // 前缀缓存按字节匹配：基础规则必须原封不动排在最前，可变资料一律在其后
        assertTrue("base rules must lead the system layer", system.startsWith(baseRules))
        assertTrue("base rules precede reference material",
            system.indexOf(baseRules) < system.indexOf(context))
        assertTrue("reference material precedes task input",
            system.indexOf(context) < system.indexOf(taskInput))
    }

    @Test
    fun `system layer splits reference material from task input`() {
        val system = systemContent()

        assertTrue("reference section header present", system.contains("## 背景资料"))
        assertTrue("task input section header present", system.contains("## 本轮任务输入"))
        assertTrue("reference material carried", system.contains(context))
        assertTrue("task input carried", system.contains(taskInput))
        // 资料区口径须落在资料区内，不能落到任务输入区去
        assertTrue("reference discipline present", system.contains("禁止重复抄袭"))
        assertTrue("reference discipline stays inside the reference section",
            system.indexOf("禁止重复抄袭") < system.indexOf("本轮任务输入"))
    }

    @Test
    fun `system layer carries no output contract`() {
        val system = systemContent()

        // 模板已迁出 system —— 挪回去就等于把契约重新埋远
        assertFalse("json template must not stay in system", system.contains("请严格按以下"))
        assertFalse("plot_preview wrapper must not stay in system", system.contains("\"plot_preview\""))
    }

    @Test
    fun `user layer carries only instruction and output contract`() {
        val user = userContent()

        assertTrue("hard instruction present", user.contains("Mark，锚定特殊指导"))
        assertTrue("json output contract present", user.contains("请严格按以下"))
        assertTrue("plot_preview wrapper present in user", user.contains("\"plot_preview\""))
        // user 层不得回流任何资料
        assertFalse("reference material must not leak back into user", user.contains(context))
        assertFalse("task input must not leak back into user", user.contains(taskInput))
        assertFalse("base rules must not leak back into user", user.contains(baseRules))
    }

    @Test
    fun `output contract sits at the generation point`() {
        // 契约必须收尾——生成前最后读到的应当是要输出的格式，而不是素材散文
        val user = userContent().trimEnd()

        assertTrue("template tail must be the last thing read", user.endsWith("至多3条]}}"))
        assertTrue("instruction order must be instruction then contract",
            user.indexOf("现在生成下一轮的剧情指导") < user.indexOf("请严格按以下"))
    }
}
