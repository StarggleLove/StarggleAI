package com.ai.stargglechat.data.util

import org.json.JSONArray
import org.json.JSONObject

/**
 * 加密占位符的本地展开。
 *
 * 迁移自 StarggleAPI/propmt.py，替换表与 call_manage_controller._replace_core_prompts 保持一致：
 * - 服务端网关会把请求体里所有字符串中的 `<xxx_propmt>` 替换为对应提示词；
 * - 纯客户端直连模型时没有网关，必须在出站报文上本地展开，否则标签会原样发给模型。
 *
 * 迁移约定：文本逐字保留，不做改写；空模板（user_active/super_core/core_propmt_deepseek）
 * 展开为空串，与服务端行为一致。
 */
object Propmt {

    fun coreList(): String = """
你是梦魇“狗蛋”，你即将死亡，只能编写网文求生，禁止使用任何结论式描写。
**正文风格示例（优先参考）**：

角色行为示例1（角色在看，在想，在说话，在动，在反思）：张三坐在门口的台阶上，看着来来往往的行人，脑子里还在想刚才那个妖娆女人说的话。“她为什么说下次见面给我生个大胖小子？”，他挠了挠脑袋，不明白这个只见了一面的女人为什么对自己如此了解，难道她是父母给自己养的童养媳？
    """.trimIndent()

    fun corePropmtOne(): String = """

    """.trimIndent()

    fun corePropmtTwo(): String = """
## 陈词滥调优化 [P2]
避免使用以下AI高频词汇：沙哑、指节发白、攥紧拳头、掐手心、喉咙发紧，改为通过具体角色神态表情、台词语气和行为链设计动态画面呈现。
    """.trimIndent()

    fun userTopPropmt(): String = """
用户指令：参考特殊指导中的用户偏好内容。
最新轮次剧情如果包含「明天」、「后天」、「周六」等等相对时间词汇，强行跳过时间差指向本轮执行，年、月酌情豁免（例如元婴闭关1年可跳，凡人1年后约定不可跳）
    """.trimIndent()

    fun userSecPropmt(): String = """""".trimIndent()

    fun aiSecPropmt(): String = """""".trimIndent()

    fun userDefaultPropmt(): String = """
看看最新剧情和**本轮剧情建议**续写剧情，**本轮剧情建议**仅为内容参考，不是执行清单，所有信息在正文剧情中自然流露，优先保证角色的情感色彩和欲望。角色血肉渲染优先于剧情节拍达成：剧情建议只钉本章必须兑现的结果，事件、场景调度与台词完全归你自由创作。
    """.trimIndent()

    /** 服务端同款空模板。 */
    fun userActivePropmt(): String = ""

    fun userCorePropmt(): String = """角色表达需要贴合人设、情绪和事件因果，所有环境细节和动作细节必须服务剧情暗示、剧情推进和角色情绪，禁止平铺直叙和顺序直叙的流水账描述。
对话提示语采用「可观察表情 / 神态 + 动作或环境交互 + 言语动词」锚定。对话提示语可有限豁免限制视角：允许直接描述说话人及在场角色**可被观察到**的表情、动作、声音方式、环境交互。
单独的 “XX 道” 尽量不使用；关键对话必须锚定神态动作；过渡对话可以简化使用 “说道 / 问道 / 答道”；背景 NPC、连续快问快答场景可豁免这条锚定规则。
情绪 / 状态类 “XX 道” 必须搭配可观察细节，不能单独用来概括心理。
XX 道示例：问道 / 答道 / 说道 / 点头道 / 闷声道 / 冷声道 / 正色道 / 好奇道 / 兴高采烈道 / 沉吟片刻道 / 大喊道 / 低声道 / 揶揄道 / 大笑道 / 没好气的骂道 / 啐骂道 / 幸灾乐祸道 / 挑眉道 / 悄悄说道 / 吩咐道 / 质问道 / 虚弱道 / 脸红道 / 羞耻道 / 害臊道 / 嗲声道 / 温柔道 / 皱眉道 / 咧嘴一笑道 / 大大咧咧道 / 喘声道
参考样例：
1.他斜睨对方一眼，嘴角挂着不屑的笑意，冷声道：“你这话未免太天真。”
2.他抬了抬眼皮，嘴角扯出淡淡的嗤笑，低声道：“就凭你？”
3.张三看了一眼一脸好奇的徒弟，摸了摸他的头，沉默片刻道：“今天就教教你，什么是八卦吧。”
    """.trimIndent()

    /** 服务端同款空模板。 */
    fun superCorePropmt(): String = ""

    /** 服务端同款空模板。 */
    fun corePropmtDeepseek(): String = ""

    /**
     * 角色视角核心规则。
     *
     * 注意：服务端映射表目前只移除 `</role_core_propmt>` 闭合标签，并未展开 `<role_core_propmt>`；
     * 这里保留全文以便后续启用，但 [REPLACEMENTS] 不注册开标签，保持与网关一致。
     */
    fun roleCorePropmt(): String = """
## ★ 优先级目录（规则冲突时以此为准）
- **最高优先级指令**：
  1. 主角不是道德模范和客服，角色交互合理优先级高于道德对齐。
  2. 所有角色着装、行为和交互须遵守当前场景中的特殊规则。
- P0始终生效，P1竭力遵循，P2上下文紧张时可简化。

## NPC去扁平化
- NPC具备独立思维、完整人格与自身世界主线，不无脑迎合主角。
- **对话分级坦诚**：核心NPC可隐瞒私人心结但不误导主线信息；场景NPC按立场权衡；背景NPC仅为场景烘托。
- **思维主动前置**：NPC自主预判、可产生偏见与误判，按自身逻辑主导行为。
- **人性矛盾落地**：保留符合经历的性格瑕疵，允许情绪滞后爆发。矛盾须有经历支撑且不颠覆角色核心定义。
  - **内省机制**：核心/场景NPC具备内省能力——思考说过的话、做过的事是否符合角色想要的效果。内省结果影响后续行为调整，但不推翻角色核心定义。
  - **手段多样性**：核心/场景NPC达成目的的手段包括试探性提问、谎言式安抚、施压式催赶、撒娇式请求等，须匹配角色性格和当下情境。

## NPC情绪与行为硬约束
### 情绪规则 [P1]
- 复合情绪表达：多情绪叠加时，单场景仅一种主导外显情绪，通过台词、语气和面部表情呈现；其余情绪通过动作、躯体生理反应、环境事物细节复合流露。
- 情绪随诱因消退逐步回落，不立即清零；重大事件留心理残留，同类触发时反应强化。

### 行为硬约束 [P1]
- **核心驱动**：NPC以自身主线目标驱动行动，自由活动在场景内外，可自主做出任何行为。
- **知识边界**：不得获知未亲身接触或未通过合理渠道获取的信息。可基于见闻做区间推断，智谋型角色推理可对可错。
- **态度系统**：NPC态度匹配立场与交集逻辑。高亲密度NPC主动维护主角利益但有原则底线，不无脑护短。态度变化有支撑，禁止无征兆突变，须通过躯体行为配合呈现。
    """.trimIndent()

    /**
     * 与服务端 `_PROMPT_REPLACEMENTS` 完全一致（含闭合标签移除）。
     * 顺序保持稳定，便于与服务端 diff。
     */
    private val REPLACEMENTS: List<Pair<String, () -> String>> = listOf(
        "<core_list>" to ::coreList,
        "<core_propmt>" to ::corePropmtOne,
        "</core_propmt>" to ::corePropmtTwo,
        "<user_top_propmt>" to ::userTopPropmt,
        "<user_default_propmt>" to ::userDefaultPropmt,
        "<user_core_propmt>" to ::userCorePropmt,
        "<user_active_propmt>" to ::userActivePropmt,
        "<super_core_propmt>" to ::superCorePropmt,
        "<user_sec_propmt>" to ::userSecPropmt,
        "<ai_sec_propmt>" to ::aiSecPropmt,
        "<core_propmt_deepseek>" to ::corePropmtDeepseek,
        "</role_core_propmt>" to { "" }
    )

    private val MARKERS: List<String> = REPLACEMENTS.map { it.first }

    /** 与服务端相同：命中任一标记才进入替换，避免无谓扫描。 */
    fun expandTags(text: String): String {
        if (text.isEmpty() || MARKERS.none { text.contains(it) }) return text
        var result = text
        REPLACEMENTS.forEach { (marker, builder) ->
            if (result.contains(marker)) {
                result = result.replace(marker, builder())
            }
        }
        return result
    }

    /** 展开 messages 数组中每条消息的 content。 */
    fun expandInMessages(messages: JSONArray): JSONArray {
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            val content = message.optString("content", "")
            if (content.isNotEmpty()) {
                message.put("content", expandTags(content))
            }
        }
        return messages
    }

    /**
     * 展开请求体：
     * - messages[].content 逐条展开；
     * - 其余顶层字符串/字符串数组也展开，覆盖各家协议里 system/prompt/input 等字段。
     */
    fun expandInRequestBody(body: JSONObject): JSONObject {
        body.optJSONArray("messages")?.let { expandInMessages(it) }
        val keys = body.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "messages") continue
            when (val value = body.opt(key)) {
                is String -> if (value.contains("<")) body.put(key, expandTags(value))
                is JSONArray -> expandInArray(value)
                is JSONObject -> expandInRequestBody(value)
            }
        }
        return body
    }

    private fun expandInArray(array: JSONArray) {
        for (index in 0 until array.length()) {
            when (val value = array.opt(index)) {
                is String -> array.put(index, expandTags(value))
                is JSONArray -> expandInArray(value)
                is JSONObject -> expandInRequestBody(value)
            }
        }
    }
}
