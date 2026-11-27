package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.service.DeepSeekService
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/**
 * 角色人设提取服务
 *
 * 将面向 1v1 私聊的 role_card.customContent（动辄上千字，含大量群聊不适用的内容）
 * 提炼为适合冒险模式群聊场景的核心角色画像、关系描述、代号/别名、常驻地图、身份标签和实力等级。
 *
 * 关系相关设定（如"你是XX的主人"、"XX视你为挚友"等）不再丢弃，而是转换为第三人称叙事
 * 存入 relationDesc，供旁白在群聊中引用角色间的关系背景。
 *
 * 一次提取，种子写入 RoomMapRoleInfoEntity，后续旁白通过 buildSceneNpcSummary 复用。
 */
class PersonaExtractionService(
    private val deepSeekService: DeepSeekService,
    private val llmConfigResolver: LlmConfigResolver
) {
    companion object {
        private const val TAG = "PersonaExtractionService"

        /** 清洗 LLM 响应中的 <think> 标签 */
        fun cleanThinkTags(content: String): String =
            Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(content, "").trim()
    }

    /**
     * 角色人设提取结果
     * @param roleDesc 核心角色画像描述文本（~200-350 字）
     * @param relationDesc 角色与用户的关系描述（第三人称叙事，如"曾与冒险者并肩作战的伙伴""视冒险者为值得培养的后辈"），无则为 null
     * @param codeName 角色小名/别名/称号/绰号，多个逗号分隔，无则为空字符串
     * @param homeMapName 常驻地图名称（自然语言），从角色设定+场景开场白推断，无则为 null
     * @param identity 身份标签（≤100字），多个逗号分隔，无则为 null
     * @param powerDesc 实力描述文本（自由文本），设定中明确提及时提取，否则为 null
     */
    data class ExtractedPersona(
        val roleDesc: String,
        val relationDesc: String? = null,
        val codeName: String,
        val homeMapName: String? = null,
        val identity: String? = null,
        val powerDesc: String? = null,
        val secretPlan: String? = null,  // NPC秘密/计划/战略布局，无则为 null
        val martialArt: String? = null   // NPC功法/修炼体系描述（纯背景文本），无则为 null
    )

    /**
     * 从角色原始设定中提取适合冒险模式的核心角色画像、代号/别名、常驻地图、身份标签和实力等级
     *
     * @param rawCustomContent 原始 role_card.customContent（可能很长，1v1 向）
     * @param roleName 角色名称
     * @param userId 用户 ID（用于解析活跃模型和 API Key）
     * @param openingLine 场景开场白（可选），用于辅助推断角色的常驻地图和身份
     * @return 提取结果，失败时返回 null
     */
    suspend fun extractPersona(
        rawCustomContent: String,
        roleName: String,
        userId: String,
        openingLine: String? = null
    ): ExtractedPersona? {
        // 1. 快速返回：无内容时不需要调 LLM
        if (rawCustomContent.isBlank()) {
            AppLogger.d(TAG, "角色 $roleName 无原始设定内容，跳过提取")
            return null
        }

        // 2. 调用 LLM 提取（使用本地启用的文本模型）
        val systemPrompt = buildExtractionSystemPrompt()
        val userPrompt = buildExtractionUserPrompt(roleName, rawCustomContent, openingLine)

        return try {
            AppLogger.d(TAG, "开始提取角色 $roleName 的人设 (rawLen=${rawCustomContent.length})...")
            val endpoint = llmConfigResolver.resolveText(userId)
            val response = deepSeekService.getModelResponse(
                systemContent = systemPrompt,
                userContent = userPrompt,
                length = 4096,  // 推理模型（如MiMo）会将部分 token 消耗在 reasoning_content 上，需要足够预算
                endpoint = endpoint,
                hisChat = emptyList(),
                chatModel = "0",
                roleName = roleName,
                userName = "",
                compulsorySettings = "",
                isThinking = "0"  // 简单提取任务不需要思考模式
            )

            if (!response.success) {
                AppLogger.w(TAG, "角色 $roleName 人设提取失败: ${response.errorMessage}")
                return null
            }

            val rawResponse = response.content
            if (rawResponse.isNullOrBlank()) {
                AppLogger.w(TAG, "角色 $roleName 人设提取返回空内容")
                return null
            }

            // 4. 清洗并解析 JSON 响应
            val cleaned = cleanThinkTags(rawResponse).trim()
            val result = parseExtractionResult(cleaned, roleName)
            AppLogger.d(TAG, "角色 $roleName 人设提取完成: descLen=${result.roleDesc.length}, relationDesc=${result.relationDesc?.take(30) ?: "(无)"}, codeName=${result.codeName.ifBlank { "(无)" }}, homeMap=${result.homeMapName ?: "(无)"}, identity=${result.identity ?: "(无)"}, powerDesc=${result.powerDesc ?: "(无)"}, secretPlan=${result.secretPlan?.take(30) ?: "(无)"}, martialArt=${result.martialArt?.take(30) ?: "(无)"}")
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "角色 $roleName 人设提取异常: ${e.message}")
            null
        }
    }

    // ==================== JSON 解析 ====================

    /**
     * 解析 LLM 返回的 JSON，兼容纯文本降级。
     *
     * 多级解析策略：
     * 1. 直接解析整个响应文本
     * 2. 从响应中提取最外层 JSON 对象（处理 LLM 返回额外文本的情况）
     * 3. 修复常见 JSON 格式问题（未转义内嵌引号等）后重试
     * 4. 以上均失败时回退为纯文本模式，整段作为 roleDesc
     *
     * 注意：步骤 1-3 全部失败时，raw 内容会被完整存入 roleDesc。
     * 如果 raw 本身就是 JSON（LLM 正常输出但解析失败），会导致 DB 中 roleDesc
     * 存成 JSON 字符串而非纯文本描述。因此需要尽可能在步骤 1-3 中成功解析。
     */
    private fun parseExtractionResult(raw: String, roleName: String): ExtractedPersona {
        // 清洗 LLM 响应：去除 <think> 外部的 markdown 代码块包装
        val cleaned = raw
            .replace(Regex("```json\\s*"), "")
            .replace(Regex("```\\s*"), "")
            .trim()

        // 策略 1：直接解析
        try {
            return buildPersonaFromJson(JSONObject(cleaned), raw)
        } catch (e: Exception) {
            AppLogger.d(TAG, "角色 $roleName 策略1(直接解析)失败: ${e.javaClass.simpleName}: ${e.message}")
        }

        // 策略 2：从响应中提取最外层 JSON 对象（处理 LLM 在 JSON 前后附加额外文本）
        val extractedJson = extractJsonObject(cleaned)
        if (extractedJson != null) {
            try {
                val json = JSONObject(extractedJson)
                AppLogger.d(TAG, "角色 $roleName JSON从文本中提取成功（策略2）")
                return buildPersonaFromJson(json, raw)
            } catch (e: Exception) {
                AppLogger.d(TAG, "角色 $roleName 策略2(提取JSON对象)失败: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        // 策略 3：修复常见的 JSON 格式问题后重试
        val target = extractedJson ?: cleaned
        val repaired = repairCommonJsonIssues(target)
        if (repaired != target) {
            try {
                val json = JSONObject(repaired)
                AppLogger.d(TAG, "角色 $roleName JSON修复后解析成功（策略3）")
                return buildPersonaFromJson(json, raw)
            } catch (e: Exception) {
                AppLogger.d(TAG, "角色 $roleName 策略3(正则修复)失败: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        // 全部策略失败：检查 raw 是否看起来像 JSON（如果是则说明解析器不够鲁棒）
        if (cleaned.startsWith("{") || cleaned.contains("\"role_desc\"") || cleaned.contains("\"roleDesc\"")) {
            AppLogger.w(TAG, "角色 $roleName LLM 返回了 JSON 格式但所有解析策略均失败，" +
                "raw 将被完整存入 roleDesc！raw 预览(前200字): ${raw.take(200)}")
        }

        // 回退：整段作为 roleDesc（兼容旧版纯文本输出），codeName 为空
        AppLogger.d(TAG, "角色 $roleName JSON解析失败，回退纯文本模式")
        return ExtractedPersona(roleDesc = raw, codeName = "")
    }

    /**
     * 从文本中提取最外层的 JSON 对象 `{...}`。
     * 处理 LLM 在 JSON 前后附加额外文本（如解释性语句）的情况。
     *
     * @return 提取到的 JSON 字符串，未找到则返回 null
     */
    private fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null

        // 从最外层 { 开始匹配，跟踪大括号深度
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            when {
                c == '"' -> {
                    // 切换字符串状态（忽略中文引号 "" 的干扰）
                    if (!inString) {
                        inString = true
                    } else {
                        // 检查下一个非空白字符是否为 JSON 结构字符，判断此 " 是否为字符串结束
                        // 保守策略：仅当遇到明确的 JSON 分隔符时才认为字符串结束
                        inString = false  // 简化处理：遇到 " 就切换状态
                    }
                }
                c == '\\' && inString -> escaped = true
                c == '{' && !inString -> depth++
                c == '}' && !inString -> {
                    depth--
                    if (depth == 0) {
                        return text.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    /**
     * 修复 LLM 输出的 JSON 中的常见格式问题：
     * 1. 内容中的未转义引号导致 JSON 解析失败
     * 2. 字符串值内的未转义换行符
     *
     * 策略：用正则分别提取各字段的原始值（保留 JSON 转义序列），重新拼装为合法 JSON。
     * 由于正则从已有 "fieldName":"value" 结构中提取，捕获的值已包含正确的 JSON 转义序列，
     * 直接复用即可，无需 unescape → re-escape 的 round-trip（避免转义序列被错误解译）。
     *
     * 注意：此方法仅用于策略3（标准 JSON 解析失败且 extractJsonObject 也失败时），是最后一道防线。
     *
     * @return 修复后的 JSON 字符串，如果连正则提取也失败则返回原字符串
     */
    private fun repairCommonJsonIssues(text: String): String {
        // 仅在文本包含 JSON 对象标记时尝试修复
        if (!text.trimStart().startsWith("{")) return text

        val sb = StringBuilder()
        sb.append("{")

        // 仅遍历字段名列表，不再使用冗余 Pair
        val stringFields = listOf(
            "role_desc", "relation_desc", "code_name", "home_map_name",
            "identity", "power_desc", "secret_plan", "martial_art"
        )

        var fieldsExtracted = 0
        for (jsonKey in stringFields) {
            // extractJsonFieldValue 返回原始 JSON 值（含正确的转义序列），直接复用即可
            val rawValue = extractJsonFieldValue(text, jsonKey)
            if (rawValue != null) {
                if (fieldsExtracted > 0) sb.append(",")
                sb.append("\"$jsonKey\":\"$rawValue\"")
                fieldsExtracted++
            }
        }

        sb.append("}")

        return if (fieldsExtracted > 0) sb.toString() else text
        // 注：fieldsExtracted 作为显式计数器，替代了原来脆弱的 sb.length > 2 检查
    }

    /**
     * 用正则从 JSON 文本中提取指定字段的原始字符串值（保留 JSON 转义序列）。
     *
     * 重要：返回的字符串是原始 JSON 值内容，已包含正确的 JSON 转义序列（如 `\"`、`\\`、`\n`）。
     * 调用方可直接将其插入到重建的 JSON 字符串中，无需再做转义处理。
     *
     * 匹配模式：`"fieldName": "value"` 或 `"fieldName": null` 或 `"fieldName": 123`
     */
    private fun extractJsonFieldValue(jsonText: String, fieldName: String): String? {
        val escapedFieldName = Regex.escape(fieldName)

        // 匹配 "fieldName": "..."  —— 捕获值内容（保留 JSON 转义序列如 \" \\ \n \r \t）
        val stringPattern = Regex("\"$escapedFieldName\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\s*[,}]")
        val stringMatch = stringPattern.find(jsonText)
        if (stringMatch != null) {
            // 直接返回捕获组原始内容，不做 unescape（避免 round-trip 丢数据）
            return stringMatch.groupValues[1]
        }

        return null
    }

    /**
     * 检查 JSON 文本中是否存在指定字段（包括值为 null 的情况）。
     * 用于区分"字段不存在"和"字段存在但值为 null"。
     */
    private fun extractJsonFieldExists(jsonText: String, fieldName: String): Boolean {
        val escapedFieldName = Regex.escape(fieldName)
        // 匹配 "fieldName": null 或 "fieldName": "..." 或 "fieldName": 123
        val pattern = Regex("\"$escapedFieldName\"\\s*:\\s*(null|\"[^\"]*\"|-?\\d+)\\s*[,}]")
        return pattern.containsMatchIn(jsonText)
    }

    /** 从已解析的 JSONObject 构建 ExtractedPersona */
    private fun buildPersonaFromJson(json: JSONObject, raw: String): ExtractedPersona {
        return ExtractedPersona(
            roleDesc = json.optString("role_desc", "").takeIf { it.isNotBlank() }
                ?: json.optString("roleDesc", "").takeIf { it.isNotBlank() }
                ?: raw,
            relationDesc = json.optString("relation_desc", "").takeIf { it.isNotBlank() }
                ?: json.optString("relationDesc", "").takeIf { it.isNotBlank() },
            codeName = json.optString("code_name", "").takeIf { it.isNotBlank() }
                ?: json.optString("codeName", "").takeIf { it.isNotBlank() }
                ?: "",
            homeMapName = json.optString("home_map_name", "").takeIf { it.isNotBlank() }
                ?: json.optString("homeMapName", "").takeIf { it.isNotBlank() },
            identity = json.optString("identity", "").takeIf { it.isNotBlank() },
            powerDesc = json.optString("power_desc", "").takeIf { it.isNotBlank() }
                ?: json.optString("powerDesc", "").takeIf { it.isNotBlank() },
            secretPlan = json.optString("secret_plan", "").takeIf { it.isNotBlank() }
                ?: json.optString("secretPlan", "").takeIf { it.isNotBlank() },
            martialArt = json.optString("martial_art", "").takeIf { it.isNotBlank() }
                ?: json.optString("martialArt", "").takeIf { it.isNotBlank() }
        )
    }

    // ==================== Prompt 构建 ====================

    private fun buildExtractionSystemPrompt(): String = """
你是一个角色设定提炼专家。请从给定的角色完整设定和场景开场白中，提炼出适合冒险模式群聊场景的核心角色画像、关系描述、代号/别名、常驻地图、身份标签和实力等级，供系统提示词直接使用。

核心原则：用表现性描述勾勒角色的行为倾向和内在驱动力，而不是给角色贴标签。好的角色画像是一段自然流畅的文字，融合外貌、性格和行为线索，留出诠释空间，让角色在不同情境下能展现出不同面向——这些面向之间即使有张力，也应该让人觉得"同一个人确实可能这样"，而不是"这像两个不同的人"。

## 提取要求

### 1. 角色画像 (role_desc)
输出一段150-250字的自然叙述文本，像小说中的人物出场描写一样流畅。
内容需自然融合以下要素（不要求每条独立，而是有机地串联）：
- 外貌特征：年龄感、体型、标志性外貌、穿着风格等视觉印象
- 性格行为倾向：用表现性描述而非抽象标签。例如：
  不说"她温柔"，而说"她说话时习惯微微侧头，听完别人的烦恼会沉默几秒再开口"
  不说"他固执"，而说"他会为一个细节反复查证多遍，别人劝他差不多就行了他只是笑笑"
- 性格层次：角色在不同情境下可能展现不同面向，但这些面向应该像一个真实的人——它们有内在的因果联系，而不是对立的两个极端。比如一个随和的人，在原则问题上也会坚持，但这种坚持源自他随和背后的价值体系，而不是"他突然变了一个人"。留白不是刻意制造矛盾，而是不把一切都说死
- 关键背景：与世界观相关的身份/经历，只需一两句话交代

忽略过于具体的私聊场景指令（如"开场白"、"欢迎语"、"请用温柔的语气回应"等纯格式/语气指令）。

### 2. 关系描述 (relation_desc)
从角色设定中提取该角色与用户的关系信息，转换为第三人称叙事（一段 ≤80 字的自然语言）。
转换规则：
- 原文"你是我的主人，我发誓永远效忠于你" → "视用户为誓死效忠的主人"
- 原文"我们是青梅竹马" → "与用户是青梅竹马"
- 将第二人称"你"替换为"用户"，第一人称"我"替换为角色自身
- 只提取明确的、持续性的关系设定，不要从单次对话场景中推断
- 如果设定中完全没有涉及与用户的关系描述，返回空字符串 ""
- 注意：角色对其他 NPC 的关系（如"XX是我的宿敌"）不属于此字段，不要填入

### 3. 代号/别名 (code_name)
从角色设定中提取所有小名、别名、绰号、称号、代号等。提取规则：
- 只提取人设中明确出现的别名/小名/称号，不要自行编造
- 多个代号用逗号分隔，如"疾风剑圣,阿风,小风"
- 不包括角色的正式名称本身（roleName）
- 不包括泛称（如"那位大人""这家伙"等）
- 无别名则返回空字符串 ""
- 重要：如果人设中从头到尾没有出现任何别名/小名/绰号/称号，code_name 必须返回空字符串 ""，绝对不要从关系描述中提取

### 4. 常驻地图 (home_map_name)
从角色设定和场景开场白中推断角色常驻/归属的地图名称（自然语言，格式：城市/区域-具体地点，如"王城-铁匠铺""北境雪原-冰风谷""王都-神殿"）。
提取规则：
- **必须包含城市/区域前缀**：确保能定位到城市级别，不要只填子地点名（如不要只填"铁匠铺"而应填"王城-铁匠铺"）
- 优先从角色背景故事中提取明确的归属地/活动区域
- 其次参考场景开场白中提到的地图/区域名称，判断角色是否常驻于该地
- 如果场景开场白中明确提到了角色当前所在地图，而设定中也暗示角色长期在此活动，则取该地图名（带城市前缀）
- 允许为空：如果角色设定和开场白中都未提及常驻地点，返回空字符串 ""
- 注意区分"当前所在地"和"常驻地图"：除非能推断角色长期在此，否则不要随意填写

### 5. 身份标签 (identity)
提取角色的身份/职业/所属组织/社会角色等标签，多个标签用逗号分隔（≤100字）。
如"王城铁匠铺老板,锻造大师,冒险者公会成员"。
提取规则：
- 从角色设定中提取明确的身份/职业信息
- 场景开场白中提及的角色身份可辅助确认
- 无则返回空字符串 ""

### 6. 实力描述 (power_desc)
如果角色设定中明确提到了实力/等级/战力/段位等信息，提取为自然语言描述字符串。
提取规则：
- 保留原文中的完整实力描述，不做数值化转换
- 适配任意世界观：修仙（如"筑基期三层"）、科幻（如"精神阈值65，综合评价C级中阶机甲师"）、武侠（如"后天武者，内力初成"）、奇幻（如"见习魔法师，掌握火系初阶魔法"）等
- 无明确实力信息则返回空字符串 ""

### 7. 秘密/计划/战略布局 (secret_plan)
从角色设定中提取该角色可能隐藏的秘密、未完成的计划、或（高级NPC）涉及世界格局的长期战略布局。
提取规则：
- 普通NPC：可能是不可告人的小秘密、个人目标或短期计划（如"想攒够钱离开这座城""暗中帮助某个势力"）
- 高级NPC（领主、教宗、大法师、王室成员等）：可能是涉及世界格局的长期战略或权谋（如"计划推翻现任国王""暗中操控冒险者公会""寻找失落的古代神器以复活某个存在"）
- 只提取设定中明确暗示或揭露的秘密动机/隐藏计划，不要凭空编造
- 无则返回空字符串 ""
- 注意：日常琐事（如"今天想去钓鱼"）不算秘密计划，必须是驱动角色深层行为的隐秘动机

### 8. 功法/修炼体系 (martial_art)（重要）
从角色设定中提取该角色的功法或修炼体系描述。功法是 NPC 战斗力的核心体现，每个有战斗力的 NPC 都应填写。

**核心设计——三个独立维度**：
1. **功法品级** = 功法的理论上限，满层可达的威力天花板。品级名称由世界自定（如黄阶/玄阶/地阶/天阶/仙阶，或普通/稀有/史诗/传说/神话），请根据世界背景自行判定品级名称
2. **当前层数/总层数**（3-9层）

**功法描述格式**：
"功法名（世界品级名，第X层/共Y层）—效果描述，弱点/克制关系，修炼速度倍数"
- 效果要点：主动/被动效果、数值化加成（如"防御力+100%""火属性攻击+90%"）、属性类型（金木水火土风雷光暗等）
- 必须有弱点和克制关系（如"被水属性克制""对精神攻击无效""消耗体力巨大""有冷却时间""有走火入魔风险"等）
- 修炼速度倍数：参照上表，按功法品级填写

**示例**：
- "铁布衫（黄阶，第五层/共七层）—被动强化肉身，防御力+120%，可力抗3级物理攻击，修炼速度为基础1倍，怕属性攻击和精神攻击，对元素伤害无抵抗，满层威力等同power_level=2"
- "烈焰焚天诀（天阶，第三层/共九层）—火属性攻击+90%，附带灼烧和破甲效果，修炼速度为基础8倍，被水属性功法克制，消耗体力巨大，满层威力等同power_level=8"
- "残破的合欢诀（地阶，第二层/共五层）—双修时修炼速度+230%，有坠入情欲迷失的风险，精神防御-50%，修炼速度为基础4倍，对无情道修士完全无效"
- "欲神诀（仙阶，第一层/共九层）—通过七情六欲无视亲和度共鸣汲取欲神之力，修炼无瓶颈，修炼速度为基础16倍，但有天谴风险，每次突破需渡心魔劫，满层威力等同power_level=10"

无则返回空字符串 ""

### 9. 一致性原则
角色画像描述的是一个人，而不是两个对立人格的拼贴。要求：
- 不同面向之间要有可理解的过渡和因果，不能像两个人共享一个身体
- 禁止使用"……一旦..."、"...实则..."、"...表面..."这类隐性对比的句式，即使源文本中有这些句式，也必须用自己的语言改写
- 禁止照搬源文本中的割裂感表述，你需要重新组织语言来展现角色的多面性，而不是复制原文的对立结构
- 如果一个角色同时有活泼和沉稳的特质，说清楚她为什么这样——是阅历带来的分寸感？是场景驱动的自然切换？而不是"她时而A时而B"

严格按以下 JSON 格式输出，不要输出其他内容：
{"role_desc":"...","relation_desc":"...","code_name":"...","home_map_name":"...","identity":"...","power_desc":"","secret_plan":"...","martial_art":"..."}
    """.trimIndent()

    private fun buildExtractionUserPrompt(roleName: String, rawCustomContent: String, openingLine: String? = null): String = buildString {
        append("角色名称：$roleName\n")
        // 场景开场白（辅助推断常驻地图和身份）
        if (!openingLine.isNullOrBlank()) {
            append("\n以下是当前场景的开场白，供参考场景背景和地图信息：\n")
            append("<opening_line>\n")
            append(openingLine)
            append("\n</opening_line>\n")
        }
        append("\n以下是该角色的完整设定内容，请提取核心角色画像、关系描述、代号/别名、常驻地图、身份标签和实力等级：\n")
        append("\n<raw_settings>\n")
        append(rawCustomContent)
        append("\n</raw_settings>\n")
        append("\n========== 输出前请自查（重要） ==========\n")
        append("1. relation_desc 必须用第三人称叙事，将\"你\"替换为\"用户\"，将\"我\"替换为角色自身。如果没有涉及与用户的关系描述，返回空字符串 \"\"。\n")
        append("2. code_name 只能填人设中明确出现的别名/小名/绰号/称号，关系描述（如\"XX的老婆\"\"XX的丈夫\"）不是代号，不能填入。如果人设中没有别名/小名/绰号/称号，code_name 必须是空字符串 \"\"。\n")
        append("3. role_desc 中禁止使用\"一旦...就瞬间...\"这类割裂感句式，用自己的话重新组织。\n")
        append("4. home_map_name / identity / relation_desc / secret_plan / martial_art / power_desc 允许为空字符串 \"\"，不要强行编造。\n")
        append("5. 严格输出 JSON：{\"role_desc\":\"...\",\"relation_desc\":\"...\",\"code_name\":\"...\",\"home_map_name\":\"...\",\"identity\":\"...\",\"power_desc\":\"\",\"secret_plan\":\"...\",\"martial_art\":\"...\"}，不要输出其他内容。\n")
    }
}
