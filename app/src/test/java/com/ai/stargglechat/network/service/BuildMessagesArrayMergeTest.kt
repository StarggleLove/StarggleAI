package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.AgentPromptBuilder
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 固化 buildMessagesArray 的「当前用户消息 [N]」合并/独立判定：
 *
 * - 最新历史消息为 user 记录（如撤回 AI 后遗留的用户消息、或旁白触发前的一次用户输入）
 *   → 最终集成串追加到该条 content 末尾（合并，不产生两条相邻 user 会话）
 * - 否则（最新历史为 assistant / 无历史）→ 单独新增一条最新用户会话
 *
 * 另固化 assistant 消息 speaker 前缀规则（2026-08-31）：
 * 旁白记录（Mark/旧版"旁白"）与开场白不加前缀（叙事者非故事内角色，
 * 防"Mark："与"角色名："并列成 speaker 列表后主LLM把 Mark 写进故事）；
 * 点名角色发言保留"角色名："前缀。
 *
 * 注意：固定 [1]（<user_top_propmt>）永不参与合并。
 */
class BuildMessagesArrayMergeTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    private val userInfo = UserInfoEntity(
        userId = "u1",
        userName = "陈让",
        userHeadImg = "",
        loginId = "login1",
        email = "chenrang@example.com"
    )

    /** 旁白触发语（章节名由服务端补全，见 ContinueNextChapter.kt / AdventureAgentService Phase 5） */
    private val NARRATOR_PROMPT = "续写下一章《风起云涌》"

    private fun userRecord(dialogue: String, id: Int = 0) = RoomDialogueHistoryEntity(
        roomHistoryId = id,
        roomId = "r1",
        userId = "u1",
        roleName = "陈让",
        roleHeadImg = "",
        chatNo = "c1",
        userDialogue = dialogue,
        systemDialogue = null
    )

    private fun assistantRecord(dialogue: String, id: Int = 0, roleName: String = "Mark") =
        RoomDialogueHistoryEntity(
            roomHistoryId = id,
            roomId = "r1",
            userId = "u1",
            roleName = roleName,
            roleHeadImg = "",
            chatNo = "c1",
            userDialogue = null,
            systemDialogue = dialogue
        )

    private fun build(
        userMessage: String,
        history: List<RoomDialogueHistoryEntity>,
        openingLine: String? = null,
        plotPreviewSection: String? = null
    ): JSONArray = service.buildMessagesArray(
        systemPrompt = "SYSTEM_PROMPT",
        userMessage = userMessage,
        history = history,
        userInfo = userInfo,
        userName = userInfo.userName,
        openingLine = openingLine,
        plotPreviewSection = plotPreviewSection
    )

    private fun userMessages(messages: JSONArray): List<JSONObject> =
        (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .filter { it.optString("role") == "user" }

    private fun assistantMessages(messages: JSONArray): List<JSONObject> =
        (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .filter { it.optString("role") == "assistant" }

    // ==================== 合并分支：最新历史是 user 记录 ====================

    @Test
    fun `narration after user record merges into that user message with trigger text`() {
        // 场景：用户"开始剧情"后 AI 未接上（如撤回），再触发旁白 →
        // 真实用户文本保留，触发语本体（承载具体章节名）并入同一条 content
        val history = listOf(userRecord("开始剧情", id = 1))
        val messages = build(userMessage = NARRATOR_PROMPT, history = history)

        val users = userMessages(messages)
        // 固定 [1] + 合并条，仅两条 user，无两条相邻独立会话
        assertEquals(2, users.size)

        val merged = users.last().getString("content")
        assertTrue("应保留真实用户文本: $merged", merged.startsWith("陈让：开始剧情\n"))
        assertTrue("触发语本体应注入（承载具体章节名）: $merged", merged.contains(NARRATOR_PROMPT))
        assertFalse(
            "点名旁白不加'用户即时指令（最高优先级）'前缀（会把紧随其后的指导读成逐条清单）: $merged",
            merged.contains("用户即时指令（最高优先级）：")
        )
        assertTrue("应含旁白默认指令: $merged", merged.contains("<user_active_propmt>"))
    }

    @Test
    fun `narration after consecutive user records merges all into one content`() {
        // 场景：撤回 AI 后遗留多条连续 user 记录，再触发旁白 → history 内部先合并，[N] 再并入
        val history = listOf(
            userRecord("第一次提问", id = 1),
            userRecord("第二次追问", id = 2)
        )
        val messages = build(userMessage = NARRATOR_PROMPT, history = history)

        val users = userMessages(messages)
        assertEquals(2, users.size)

        val merged = users.last().getString("content")
        assertTrue(
            "连续 user 应全部并入同一条 content: $merged",
            merged.startsWith("陈让：第一次提问\n第二次追问\n")
        )
        assertTrue("触发语本体应注入: $merged", merged.contains(NARRATOR_PROMPT))
        assertFalse("点名旁白不加'用户即时指令'前缀: $merged", merged.contains("用户即时指令（最高优先级）："))
    }

    @Test
    fun `narration after previous narration trigger strips all leftover trigger records`() {
        // 场景：前一次旁白触发遗留的 user 记录（AI 未接上/已撤回），再次触发旁白 →
        // 历史遗留触发记录（带 userName 前缀）被孤儿剔除，当前触发语本体单独注入
        val history = listOf(userRecord(NARRATOR_PROMPT, id = 1))
        val messages = build(userMessage = NARRATOR_PROMPT, history = history)

        val users = userMessages(messages)
        assertEquals(2, users.size)

        val merged = users.last().getString("content")
        assertFalse("遗留触发记录不得以历史 user 消息形态注入: $merged", merged.startsWith("陈让："))
        assertTrue("当前触发语本体应注入: $merged", merged.startsWith(NARRATOR_PROMPT))
        assertTrue("应含默认指令标记: $merged", merged.contains("<user_active_propmt>"))
        assertTrue("应含字数指令: $merged", merged.contains("建议回复"))
    }

    @Test
    fun `orphan narration triggers removed but completed rounds keep user turn`() {
        // 场景：用户频繁终止 AI 回复遗留的孤儿触发记录（紧随其后无 AI 回复）剔除；
        // 但已完成回合的触发语（其后有 AI 回复）是真实用户回合，必须保留，避免历史丢 user
        val history = listOf(
            userRecord("开始剧情", id = 1),
            userRecord(NARRATOR_PROMPT, id = 2),   // 孤儿：其后仍是 user 记录（被终止）
            userRecord(NARRATOR_PROMPT, id = 3),   // 完整回合：其后是 assistant
            assistantRecord("主角踏入城门……", id = 4)
        )
        val messages = build(userMessage = NARRATOR_PROMPT, history = history)

        val users = userMessages(messages)
        // 固定 [1] + 历史合并条（含完整回合触发）+ 当前 [N]
        assertEquals(3, users.size)

        // 历史条：孤儿触发（id=2）被剔除，完整回合触发（id=3）保留并入，真实用户文本保留
        val historyMsg = users[1].getString("content")
        assertEquals(
            "孤儿触发应剔除、完整回合触发应保留: $historyMsg",
            "陈让：开始剧情\n$NARRATOR_PROMPT",
            historyMsg
        )

        // 当前 [N]：触发语本体注入且不带历史 userName 前缀（不与历史用户文本混淆）
        val last = users.last().getString("content")
        assertTrue("当前触发语本体应注入: $last", last.startsWith(NARRATOR_PROMPT))
        assertFalse("当前条不得混入历史用户文本: $last", last.contains("开始剧情"))
        assertTrue("应含默认旁白指令: $last", last.contains("<user_active_propmt>"))
    }

    @Test
    fun `completed continue round is kept in history`() {
        // 场景：用户点旁白触发 AI 成功回复（完整回合）→ 该用户回合保留，
        // 历史报文仍有 user 信息，不会变成全 assistant
        val history = listOf(
            userRecord(NARRATOR_PROMPT, id = 1),
            assistantRecord("主角继续向前，城门在望……", id = 2)
        )
        val messages = build(userMessage = "我走向城门", history = history)

        val users = userMessages(messages)
        // 固定 [1] + 完整回合 user + 当前 [N]
        assertEquals(3, users.size)

        assertTrue(
            "完整回合的触发语回合应保留: ${users[1].getString("content")}",
            users[1].getString("content").startsWith("陈让：$NARRATOR_PROMPT")
        )
        assertTrue("新用户消息应完整保留: ${users.last().getString("content")}", users.last().getString("content").contains("我走向城门"))
    }

    @Test
    fun `bare continue prefix without chapter name is still injected`() {
        // 场景：服务端未拿到本章章节名（B 漏 chapterName）→ 触发语退化为纯前缀，仍须注入报文
        val messages = build(userMessage = "续写下一章", history = emptyList())

        val users = userMessages(messages)
        assertEquals(2, users.size)

        val last = users.last().getString("content")
        assertTrue("无章节名时触发语本体仍注入: $last", last.startsWith("续写下一章<user_active_propmt>"))
        assertFalse("点名旁白不加'用户即时指令'前缀: $last", last.contains("用户即时指令（最高优先级）："))
    }

    @Test
    fun `continue command with extra story text is treated as user input`() {
        // 场景：用户输入"续写下一章《风起云涌》，我要去城门"→ 含剧情内容，非纯控制指令，
        // 走真实用户输入路径（保留"用户即时指令（最高优先级）："前缀），不得被当触发语剔除
        val userText = "续写下一章《风起云涌》，我要去城门"
        val messages = build(userMessage = userText, history = emptyList())

        val users = userMessages(messages)
        assertEquals(2, users.size)

        val last = users.last().getString("content")
        assertTrue("含剧情文字的输入应完整保留: $last", last.contains(userText))
        assertTrue("应走真实用户输入路径（带指令前缀）: $last", last.startsWith("用户即时指令（最高优先级）：$userText"))
    }

    @Test
    fun `new user input after leftover narration trigger is not polluted by control text`() {
        // 场景：最新历史为遗留的旁白触发 user 记录（AI 未接上/已撤回），用户随后主动输入新消息 →
        // 遗留控制指令一律剔除，真实用户消息完整保留（独立成条并带"用户即时指令（最高优先级）："前缀）
        val history = listOf(userRecord(NARRATOR_PROMPT, id = 1))
        val messages = build(userMessage = "我走向城门", history = history)

        val users = userMessages(messages)
        assertEquals(2, users.size)

        val last = users.last().getString("content")
        assertTrue("新用户消息应被完整保留: $last", last.contains("我走向城门"))
        assertFalse("遗留旁白触发记录不得注入报文: $last", last.contains(NARRATOR_PROMPT))
        assertTrue("控制指令剔除后独立成条且带指令前缀: $last", last.startsWith("用户即时指令（最高优先级）：我走向城门"))
        assertTrue("应含引导指令: $last", last.contains("Mark，以上指令和"))
    }

    @Test
    fun `repeat message after user record does not duplicate the repeated text`() {
        // 场景：最新历史为 user 记录（如撤回 AI 后遗留），当前再次输入相同文本 → 不重复追加
        val history = listOf(userRecord("继续", id = 1))
        val messages = build(userMessage = "继续", history = history)

        val users = userMessages(messages)
        assertEquals(2, users.size)

        val merged = users.last().getString("content")
        assertEquals(
            "重复输入文本不得重复: $merged",
            1,
            merged.split("继续").size - 1
        )
        assertTrue("应保留历史输入: $merged", merged.startsWith("陈让：继续"))
    }

    @Test
    fun `new different user input after retracted user record merges and keeps instruction prefix`() {
        // 场景：撤回 AI 后遗留一条 user 记录（最新历史为 user），用户随后输入新的不同消息 →
        // 最新 [N] 合并到该条 content 末尾；历史 user 消息带 userName 前缀，最新会话带"用户即时指令（最高优先级）："前缀
        val history = listOf(userRecord("走向城门口", id = 1))
        val messages = build(userMessage = "我推门进去", history = history)

        val users = userMessages(messages)
        assertEquals(2, users.size)

        val merged = users.last().getString("content")
        assertTrue(
            "新旧用户消息应并入同一条 content 且统一带指令前缀: $merged",
            merged.startsWith("陈让：走向城门口\n用户即时指令（最高优先级）：我推门进去\n")
        )
        assertTrue("应含引导指令: $merged", merged.contains("Mark，以上指令和"))
    }

    // ==================== 独立分支：最新历史是 assistant / 无历史 ====================

    @Test
    fun `narration after assistant record stays a separate user message`() {
        val history = listOf(
            userRecord("开始剧情", id = 1),
            assistantRecord("正文回复……", id = 2)
        )
        val messages = build(userMessage = NARRATOR_PROMPT, history = history)

        val users = userMessages(messages)
        // 固定 [1] + history user + 独立 [N]
        assertEquals(3, users.size)

        val last = users.last().getString("content")
        assertTrue("应独立成条且以触发语开头（不带动历史文本）: $last", last.startsWith(NARRATOR_PROMPT))
        assertTrue("应含默认旁白指令: $last", last.contains("<user_active_propmt>"))
        assertFalse("独立条不应混入历史用户文本: $last", last.contains("开始剧情"))
    }

    @Test
    fun `no history and no opening line - separate user message, fixed slot untouched`() {
        val messages = build(userMessage = NARRATOR_PROMPT, history = emptyList())

        val users = userMessages(messages)
        assertEquals(2, users.size)

        // 固定 [1] 保持原样，不被误并
        assertEquals("<user_top_propmt>", users.first().getString("content"))
        // 末尾独立一条：触发语本体（含章节名）+ 默认旁白指令
        val last = users.last().getString("content")
        assertTrue("应带触发语本体与默认旁白指令: $last", last.startsWith(NARRATOR_PROMPT))
        assertTrue("应含默认旁白指令: $last", last.contains("<user_active_propmt>"))
    }

    @Test
    fun `no history with opening line - separate user message after assistant opening`() {
        val messages = build(
            userMessage = NARRATOR_PROMPT,
            history = emptyList(),
            openingLine = "夜幕降临，你站在城门口。"
        )

        // [2] 应为 assistant 开场白（纯场景叙事，不带旁白 speaker 前缀——防 Mark 被主LLM当成故事内角色）
        assertEquals("assistant", messages.getJSONObject(2).getString("role"))
        assertEquals("夜幕降临，你站在城门口。", messages.getJSONObject(2).getString("content"))

        val last = messages.getJSONObject(messages.length() - 1)
        assertEquals("user", last.getString("role"))
        assertTrue("应以触发语本体开头并含默认旁白指令: $last", last.getString("content").startsWith(NARRATOR_PROMPT))
        assertTrue("应含默认旁白指令", last.getString("content").contains("<user_active_propmt>"))
    }

    // ==================== 旁白无 speaker 前缀（防 Mark 被主LLM当成故事内角色） ====================

    @Test
    fun `narrator history assistant message has no speaker prefix`() {
        val history = listOf(assistantRecord("夜色渐深，城门缓缓关闭。", id = 2))
        val messages = build(userMessage = "我抬头看城门", history = history)

        val assistants = assistantMessages(messages)
        assertEquals(1, assistants.size)
        assertEquals(
            "旁白记录不得带 Mark： 前缀: ${assistants[0].getString("content")}",
            "夜色渐深，城门缓缓关闭。",
            assistants[0].getString("content")
        )
    }

    @Test
    fun `named role history assistant keeps role name prefix`() {
        // 点名角色的发言保留前缀：多角色历史唯一的说话人区分信息
        val history = listOf(assistantRecord("「阁下留步。」", id = 2, roleName = "叶尘"))
        val messages = build(userMessage = "我转身", history = history)

        val assistants = assistantMessages(messages)
        assertEquals(1, assistants.size)
        assertEquals(
            "点名角色发言应保留角色名前缀: ${assistants[0].getString("content")}",
            "叶尘：「阁下留步。」",
            assistants[0].getString("content")
        )
    }

    @Test
    fun `legacy narrator name also skips prefix`() {
        // 存量记录：旧版本旁白落库曾用名"旁白"，同样识别为旁白
        val history = listOf(assistantRecord("风雪停了。", id = 2, roleName = "旁白"))
        val messages = build(userMessage = "我继续赶路", history = history)

        val assistants = assistantMessages(messages)
        assertEquals(1, assistants.size)
        assertEquals("风雪停了。", assistants[0].getString("content"))
    }

    @Test
    fun `blank role name keeps fallback prefix`() {
        // roleName 为空的存量记录维持原兜底："正文："前缀（中性元信息，非角色名）
        val history = listOf(assistantRecord("一段没有署名的历史正文。", id = 2, roleName = ""))
        val messages = build(userMessage = "我翻开记忆", history = history)

        val assistants = assistantMessages(messages)
        assertEquals(1, assistants.size)
        assertEquals(
            "空 roleName 应保留正文兜底前缀: ${assistants[0].getString("content")}",
            "正文：一段没有署名的历史正文。",
            assistants[0].getString("content")
        )
    }

    @Test
    fun `narrator speaker predicate matches current and legacy names only`() {
        assertTrue(RoomAdventureCallService.isNarratorSpeaker("Mark"))
        assertTrue(RoomAdventureCallService.isNarratorSpeaker("旁白"))
        assertFalse("点名角色不是旁白", RoomAdventureCallService.isNarratorSpeaker("叶尘"))
        assertFalse("用户名不是旁白", RoomAdventureCallService.isNarratorSpeaker("陈让"))
        assertFalse("空名不是旁白（走正文兜底）", RoomAdventureCallService.isNarratorSpeaker(""))
        assertFalse("null 不是旁白", RoomAdventureCallService.isNarratorSpeaker(null))
    }

    // ==================== 角色发言模式（skipGuidance，无指令前缀） ====================

    @Test
    fun `role speech after user record merges raw message without prefix`() {
        val history = listOf(userRecord("开始剧情", id = 1))
        val messages = service.buildMessagesArray(
            systemPrompt = "SYSTEM_PROMPT",
            userMessage = "请以李四的身份进行发言。",
            history = history,
            userInfo = userInfo,
            userName = userInfo.userName,
            skipGuidance = true
        )

        val users = userMessages(messages)
        assertEquals(2, users.size)
        val merged = users.last().getString("content")
        assertTrue("合并条应含历史用户消息+角色指令: $merged", merged.startsWith("陈让：开始剧情\n请以李四的身份进行发言。"))
    }

    // ==================== 超凡侧指令注入（tagList） ====================

    @Test
    fun `super core prompt injected only when taglist contains supernatural tag`() {
        fun lastContent(tagList: String?): String {
            val messages = service.buildMessagesArray(
                systemPrompt = "SYSTEM_PROMPT",
                userMessage = NARRATOR_PROMPT,
                history = emptyList(),
                userInfo = userInfo,
                userName = userInfo.userName,
                tagList = tagList
            )
            return messages.getJSONObject(messages.length() - 1).getString("content")
        }

        assertTrue("含超凡标签应注入: ${lastContent("玄幻")}", lastContent("玄幻").contains("<super_core_propmt>"))
        assertTrue("都市+超凡组合应注入: ${lastContent("都市,玄幻")}", lastContent("都市,玄幻").contains("<super_core_propmt>"))
        assertFalse("纯言情不注入: ${lastContent("言情")}", lastContent("言情").contains("<super_core_propmt>"))
        assertFalse("纯都市不注入: ${lastContent("都市")}", lastContent("都市").contains("<super_core_propmt>"))
        assertFalse("言情+都市不注入: ${lastContent("都市,言情")}", lastContent("都市,言情").contains("<super_core_propmt>"))
        assertFalse("缺省tagList不注入: ${lastContent(null)}", lastContent(null).contains("<super_core_propmt>"))
    }

    // ==================== 点名旁白：剧情建议注入用户最新会话层 ====================

    @Test
    fun `narration mode injects plot preview below reply length instruction`() {
        // 点名旁白（继续下一章）：剧情建议从 system prompt 迁至用户最新会话层，
        // 置于「不参考上下文篇幅，正文需要回复 X字-Y字。」正下方
        val preview = "### 本轮剧情建议（剧情参考，以用户指令为主） [P1]\n剧情指导正文"
        val messages = build(userMessage = NARRATOR_PROMPT, history = emptyList(), plotPreviewSection = preview)

        val users = userMessages(messages)
        assertEquals(2, users.size) // 固定 [1] + 当前 [N]

        val last = users.last().getString("content")
        assertTrue("应含默认旁白指令: $last", last.contains("<user_active_propmt>"))
        assertTrue("应含篇幅指令: $last", last.contains("建议回复"))
        assertTrue("应注入本轮剧情建议: $last", last.contains("### 本轮剧情建议"))
        assertTrue("应含剧情指导正文: $last", last.contains("剧情指导正文"))
        // 剧情建议位于篇幅指令正下方（之后）
        val lengthIdx = last.indexOf("建议回复")
        val previewIdx = last.indexOf("### 本轮剧情建议")
        assertTrue("剧情建议应位于篇幅指令之后（下方）: $last", previewIdx > lengthIdx)
        // 剧情建议之后仍有关键 prompt 标签与回合上下文区
        assertTrue("剧情建议后应仍含 core prompt 标签: $last", last.contains("<user_core_propmt>"))
    }

    @Test
    fun `normal user input with real preview in system prompt stays out of user layer`() {
        // 用户直接输入 + 预告有值：预告走 system prompt 注入，Phase 5 此处传 null，用户层不重复
        val messages = build(userMessage = "我走向城门", history = emptyList(), plotPreviewSection = null)

        val users = userMessages(messages)
        val last = users.last().getString("content")
        assertTrue("用户输入应保留: $last", last.contains("我走向城门"))
        assertFalse("主动发言+有值不得在用户层注入剧情建议: $last", last.contains("### 本轮剧情建议"))
    }

    @Test
    fun `normal user input with missing preview injects fallback into user layer`() {
        // 用户直接输入 + 预告缺失（10s 等待超时）：结构兜底注入用户最新会话层（篇幅指令正下方）
        val fallback = AgentPromptBuilder.buildPreviewMissingFallback()
        val messages = build(userMessage = "我走向城门", history = emptyList(), plotPreviewSection = fallback)

        val users = userMessages(messages)
        val last = users.last().getString("content")
        assertTrue("用户输入应保留: $last", last.contains("我走向城门"))
        assertTrue("主动发言缺预告应在用户层注入兜底: $last", last.contains("### 本轮剧情建议"))
        assertTrue("兜底应在篇幅指令之后（下方）: $last", last.indexOf("### 本轮剧情建议") > last.indexOf("建议回复"))
        assertTrue("兜底后仍含 core prompt 标签: $last", last.contains("<user_core_propmt>"))
    }

    @Test
    fun `narration after user record merges plot preview into that user message`() {
        // 点名旁白 + 最新历史为 user 记录 → 剧情建议随集成串并入该条 content 末尾（不产生两条相邻 user 会话）
        val history = listOf(userRecord("开始剧情", id = 1))
        val preview = "### 本轮剧情建议（剧情参考，以用户指令为主） [P1]\n剧情指导正文"
        val messages = build(userMessage = NARRATOR_PROMPT, history = history, plotPreviewSection = preview)

        val users = userMessages(messages)
        assertEquals(2, users.size) // 固定 [1] + 合并条
        val merged = users.last().getString("content")
        assertTrue("合并条应保留真实用户文本: $merged", merged.startsWith("陈让：开始剧情\n"))
        assertTrue("合并条应注入剧情建议: $merged", merged.contains("### 本轮剧情建议"))
        assertTrue("剧情建议应在篇幅指令之后: $merged", merged.indexOf("### 本轮剧情建议") > merged.indexOf("建议回复"))
        assertTrue("合并条应仍含 core prompt 标签: $merged", merged.contains("<user_core_propmt>"))
    }

    @Test
    fun `role speech continue does not inject plot preview`() {
        // 角色发言模式（skipGuidance=true）：即便点名旁白 + 传入剧情建议节，也禁止注入（meta 层信息与角色第四面墙 P0 冲突）
        val preview = "### 本轮剧情建议（剧情参考，以用户指令为主） [P1]\n剧情指导正文"
        val messages = service.buildMessagesArray(
            systemPrompt = "SYSTEM_PROMPT",
            userMessage = NARRATOR_PROMPT,
            history = emptyList(),
            userInfo = userInfo,
            userName = userInfo.userName,
            skipGuidance = true,
            plotPreviewSection = preview
        )

        val last = messages.getJSONObject(messages.length() - 1).getString("content")
        assertFalse("角色发言模式不得注入剧情建议: $last", last.contains("### 本轮剧情建议"))
        assertFalse("角色发言模式不得注入篇幅指令: $last", last.contains("建议回复"))
    }
}
