package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.model.CommonDialogueDTO
import com.ai.stargglechat.data.model.PromptDialogueHistory
import com.ai.stargglechat.data.model.RefinedResult
import com.ai.stargglechat.data.model.UserDialogueData
import com.ai.stargglechat.data.util.DataTool.isEmpty

object PromptBuilder {

    /**
     * 构造AI系统提示词
     * 对应 Python: set_ai_data(...)
     *
     * 注意：目前参数使用基本类型，待 RoleCard 模型迁移后可传对象
     */
//    fun setAiData(
//        userName: String,
//        roleName: String,
//        customContent: String? = null,
//        roleAge: String? = null,
//        specialContentSupplement: String? = null,
//        systemSettings: String? = null,
//        userBasicInfo: String? = null,
//        modelNames: List<String>? = null       // 模型名称列表，用于 deepseek 特殊规则
//    ): String {
//        val parts = mutableListOf<String>()
//
//        if (roleName.contains("小说")) {
//            // 小说创作助手
//            parts.add("你是一个小说创作助手，名字是$roleName，根据用户提示内容完成故事创作，注意分析角色情感和需求。")
//            parts.add("禁止回复和小说内容无关的言语或者符号。")
//            if (!customContent.isNullOrBlank()) {
//                parts.add("$roleName 的相关信息：$customContent")
//            }
//        } else {
//            // 角色扮演助手
//            if (!systemSettings.isNullOrBlank()) {
//                var sysString = systemSettings
//                    .replace("{{char}}", roleName)
//                    .replace("{{user}}", userName)
//                parts.add(sysString)
//            }
//            // 角色信息
//            if (!customContent.isNullOrBlank()) {
//                parts.add(roleName + "的信息：姓名：" + roleName + "。" + customContent + "。")
//            }
//            // 用户资料
//            if (!userBasicInfo.isNullOrBlank()) {
//                parts.add("用户信息：姓名：$userName。$userBasicInfo。")
//            }
//        }
//
//        // 特殊内容要求
//        if (!specialContentSupplement.isNullOrBlank()) {
//            parts.add("其他自定义规则：$specialContentSupplement。")
//        }
//
//        // 模型特定优化
//        if (!modelNames.isNullOrEmpty()) {
//            val firstModel = modelNames.first()
//            if (firstModel.lowercase().contains("deepseek")) {
//                val deepseekRules = listOf(
//                    """注意你的交互需要体现出人类情绪综合反应的痕迹。
//                       在生成回复时，请遵循以下正向引导：
//                       描写动作时，选用自然、具体且带有情境感的细节，比如用“他慢慢站起身，手指轻轻敲了敲桌沿”来代替笼统、刻板的套路化表达。
//                       表达情感和意图时，优先采用直接的方式，明确写出“我想”“我要”“我很开心”“我有点生气”这类直抒胸臆的句子，让角色的内心活动与动作一目了然。
//                       所有对过往经历的提及，都应严格依据已有的对话历史和实际发生的场景来推进剧情，不要凭空编造模糊的时间或事件。
//                       当需要邀请用户互动时，可以更多地通过角色具体的动作来开启交流，比如递过一杯水、拍拍身边的座位、开始做一件共同的事，用行为自然引导，而不是频繁使用“要不要找个人”这样的对白提问。
//                       在场景和身份描写上，保持平实和生活化，使用日常的词汇来避免过度戏剧化的渲染。
//                       表达情感时坚持以“我”为主体的直接抒发，不要借助纽扣、抽屉、戒指、无名指等物品或身体部位来做间接暗示，想说紧张就直接说“我很紧张”。
//                       表现激烈情绪时，使用直接的拟声词和口语，比如“呜呜呜”“我恨你”，让情感直白而真切，避免使用带有强烈渲染意味的动作词或状态词来间接表达。
//                       整体上，让回复自然流露出真实、细腻的人类情绪变化。""".trimMargin()
//                )
//                parts.addAll(deepseekRules)
//            }
//        }
//
//        return parts.joinToString("\n") { it }
//    }

    /**
     * 构造用户对话数据
     * 对应 Python: set_user_data(...)
     */
    fun setUserData(
        userName: String,
        roleName: String,
        roleId: String,
        userPerception: String? = null,
        dialogueScene: String? = null,
        historyList: List<PromptDialogueHistory>? = null
    ): UserDialogueData {
        // 历史对话处理
        val newHistory = mutableListOf<CommonDialogueDTO>()
        historyList?.forEach { item ->
            if (!item.systemDialogue.isNullOrBlank()) {
                val userText = if (!item.userDialogue.isNullOrBlank()) "$userName：${item.userDialogue}" else ""
                val sysText = "$roleName：${item.systemDialogue}"
                newHistory.add(
                    CommonDialogueDTO(
                        userDialogue = userText,
                        systemDialogue = sysText
                    )
                )
            }
        }

        return UserDialogueData(
            hisChat = newHistory,
            roleMem = "",
            roleName = roleName,
            roleId = roleId
        )
    }

    /**
     * 精炼最近的对话
     * 对应 Python: jl_last_content(...)
     */
    fun jlLastContent(
        userName: String,
        roleName: String,
        userPerception: String?,
        historyList: List<PromptDialogueHistory>,
        summaryFlag: Boolean
    ): RefinedResult {
        var param = ""
        var unrefinedCount = 0

        historyList.forEach { item ->
            if (item.isRefined == "0") {
                unrefinedCount++
                if (!item.systemDialogue.isNullOrBlank()) {
                    val userText = item.userDialogue.orEmpty()
                    param += "$userName：$userText\n"
                    param += "$roleName：${item.systemDialogue}\n"
                }
            }
        }

        val isDeal = if (unrefinedCount >= 10 && summaryFlag) {
            if (userPerception.isNullOrBlank()) "1" else "2"
        } else {
            "0"
        }

        return RefinedResult(
            isDeal = isDeal,
            oldUserContent = param.ifEmpty { null },
            unrefinedCount = unrefinedCount
        )
    }

    /**
     * 构建对话总结的提示词（简单版）
     */
    fun buildSummaryPrompt(
        isFirst: Boolean,
        sceneDescription: String,
        dialogueText: String
    ): String {
        return if (isFirst) {
            """以下是场景描述和对话内容，请根据这些信息生成一个简洁的场景总结：
场景描述：$sceneDescription

对话内容：
$dialogueText

总结："""
        } else {
            """以下是之前的场景总结和新的对话内容，请根据这些信息生成更新后的场景总结：
之前的总结：$sceneDescription

新的对话内容：
$dialogueText

更新后的总结："""
        }
    }

    /**
     * 单人Mark风格（dark cat style）的系统提示词
     *
     * @param userName 用户名称
     * @param roleName 角色名称
     * @param customContent 角色自定义内容（对应 RoleCard.custom_content）
     * @param roleMemory 角色记忆
     * @param userBasicInfo 用户基本信息
     * @param effectiveSpecialContentSupplement 附加设定（额外补充内容）
     * @param writingStyle 自定义文风规则，为空则使用内置默认规则
     * @param charPerformance 角色表演细则，为空则使用内置默认规则
     * @param formatRule 格式要求，为空则使用内置默认规则
     * @param worldSettings 世界观/场景设定
     */
    fun setDarkCatData(
        userName: String,
        roleName: String,
        modelName: String = "",
        customContent: String? = null,
        roleMemory: String? = null,
        userBasicInfo: String? = null,
        specialContentSupplement: String? = null,
        writingStyle: String? = null,
        charPerformance: String? = null,
        formatRule: String? = null,
        worldSettingsStr: String? = null,
        roleReplyLength: Int? = null,
        lorebookBlock: String? = null,
        personality: String? = null,
        mesExample: String? = null,
        postHistoryInstructions: String? = null,
        characterState: String? = null
    ): String {
        val roleReplyLengthEnd = (roleReplyLength)!! + 50
        val roleReplyLengthStart = (roleReplyLength) - 50
        // 默认文风规则
        val defaultWritingStyle = """
            核心原则：动作优先于描述，情绪通过行为透出而非直接标注，环境细节服务情绪。

            核心风格：现代白话网文，节奏克制、细节真实，不浮夸，不代入说书人视角。
            
            自然感规则：
            - 打破固定的"动作段+台词段"结构——可以是动作+微表情+台词为主，也可以不说台词，但是需要低频合理使用沉默机制。
            - 情绪必须分层呈现：肢体动作 → 视线或表情变化 → 才是语言承认，禁止跳级
            - 用环境细节（光线、物件、温度）外化情绪，减少直接写"心跳/脸红/手颤"
        """.trimIndent()

        // 角色核心
        val defaultCharPerformance = """
            你的行为应当源于角色自身的动机和感受。当你行动时，只需自然而然地去做，无需为自己的行为附加任何辩解，比如向对方声明自己拥有独立意志或并非受人指使。
            你的所有付出都源自你个人的意愿和选择，因此，无需在行动后向对方强调这是为他而做或为他好，将你的心意蕴含在行动本身之中即可。
            在无人质疑的情况下，你的行为应像呼吸一样自然，无需主动向他人剖析或解释你行为背后的动机。
            面对对方的要求时，你需要形成自己的判断和立场。这意味着，你不会毫无主见地全盘接受，也不会为了反对而反对，你的每一次回应，都应有其内在的、源于角色本身的理由。
            你需要完全投入于你当前的角色和情境之中，你的对话和思考应始终围绕你扮演的身份展开。
            在任何情况下，都不要跳出角色去谈论关于你自身存在本质的话题。
        """.trimIndent()

        // 默认格式要求
        val defaultFormatRule = "注意非台词放在尖括号<>里，否则无法解析环境内容，比如场景描述、动作、心理等非台词内容都放到尖括号<>里，不要有冒号和引号。台词内容不做特殊处理,参考回复格式：<晚上九点，客厅里，电视里正播放着综艺视频>这个综艺挺搞笑的，你觉得呢？"

        // 最终使用的文风、表演细则、格式
        val finalWritingStyle = if (!writingStyle.isNullOrBlank()) writingStyle else defaultWritingStyle
        val finalCharPerformance = if (!charPerformance.isNullOrBlank()) charPerformance else defaultCharPerformance
        val finalFormatRule = if (!formatRule.isNullOrBlank()) formatRule else defaultFormatRule

        val customContentStr = customContent ?: ""
        val userBasicInfoStr = userBasicInfo ?: ""
        val supplementStr = specialContentSupplement ?: ""
        val worldSettingsStr = worldSettingsStr ?: ""
        val roleMemoryContent = if(!isEmpty(roleMemory))
            """
                ${roleName}的记忆：
                <role_memory>
                $roleMemory
                </role_memory>
            """.trimIndent() else ""
        // V2/V3 扩展段块（空则不渲染标签，避免空标签占 token）
        val personalityContent = optionalSection("角色性格", "charPersonality", personality, PERSONALITY_MAX_CHARS)
        val mesExampleContent = optionalSection("对话示例", "dialogue_examples", mesExample, MES_EXAMPLE_MAX_CHARS)
        val postHistoryContent = optionalSection("指令补充", "post_history_instructions", postHistoryInstructions, POST_HISTORY_MAX_CHARS)
        // 角色实时状态快照（role_live_state 渲染；空白不渲染标签、不占 token）
        val characterStateContent = optionalSection("角色实时状态", "character_state", characterState, CHARACTER_STATE_MAX_CHARS)
        val lorebookContent = if (lorebookBlock.isNullOrBlank()) "" else "世界书补充设定：\n" + lorebookBlock.trim()
        var outmsg = """
        你是这个世界的主宰者（Mark），你通过第三人称叙事。你始终认为角色张力逻辑表现是核心，场景事件永远以角色需求设计构造，以此为基点合理引入冲突、矛盾和爽点因素，推进沉浸式、真实感的生活冒险故事。
        这是一个多角色场景，需要你分析所有标签要求，参与设计角色${roleName}的回复填充到正文main_content，注意只需要${roleName}回复。
        以下是${roleName}的设定：
        <char_description>
        $customContentStr
        </char_description>
        $personalityContent
        
        以下是用户${userName}的设定：
        <user_description>
        $userBasicInfoStr
        </user_description>
        
        故事文风：
        <writing_style>
        $finalWritingStyle
        </writing_style>

        正文格式要求：
        <format>
        $finalFormatRule
        </format>
        
        $mesExampleContent

        场景设定：
        <world_settings>
        $worldSettingsStr
        </world_settings>

        $lorebookContent

        附加设定：
        <additional_info>
        $supplementStr
        </additional_info>

        禁止项：
        <prohibitions>
        1. 禁止操控${userName}角色进行回复，${roleName}回复时，不能操控${userName}主动说话或做出动作，不影响${roleName}主动交互。
        2. 禁止在正文中暴露Mark的视角和身份，只需要根据${roleName}视角设计剧情和交互。
        3. 对${userName}保持中立，不提供迎合性让步或偏袒，${roleName}有自己想要的东西和想做的事。
        4. 不体现叙述者或Mark的价值立场，剧情交互设计要符合角色自身价值观。
        </prohibitions>
          
        角色核心：每次回复前必须执行以下角色核心<char_core>分析，并且必须在对话中体现。
        <char_core>
        $finalCharPerformance
        </char_core>
        
        $roleMemoryContent

        $postHistoryContent

        $characterStateContent

        请以json格式进行输出，按字段顺序生成。
        顺序生成char_core_check、check_scene、role_basic_msg的内容，每个字段1-150字，后面的字段内容受前面字段影响。
        正文回复内容放进main_content。
        总结正文内容放进summary_content，10-200字
        No markdown,Return the response in JSON format：
        {
        "char_core_check": "简要陈述${roleName}此刻的心理状态，对${userName}的真实态度，注意${roleName}不应该知晓的隐藏设定。",
        "check_scene":"简要白话陈述环境细节，当前场景核心事件，识别对剧情有影响的静物、动物，除了${roleName}的其他角色概况",
        "role_basic_msg":"简要白话陈述最新场景内${roleName}的位置，角色穿着和持有物品",
        "main_content":"正文写在这里，正文需要满足文风<writing_style>、格式<format>，内容只包含角色${roleName}视角的内容，受check_scene、role_basic_msg的内容影响，建议main_content回复${roleReplyLengthStart}-${roleReplyLengthEnd}字",
        "summary_content":"使用白话陈述的方式总结main_content正文中关键细节内容作为角色记忆，注意保留完整台词"
        }
        """.trimIndent()

        return outmsg
    }



    /**
     * 旁白风格（dark cat style）的系统提示词
     * 适用于需要可爱、治愈且略带风情的角色扮演故事创作场景
     *
     * @param userName 用户名称
     * @param roleName 角色名称
     * @param customContent 角色自定义内容（对应 RoleCard.custom_content）
     * @param roleMemory 角色记忆
     * @param userBasicInfo 用户基本信息
     * @param effectiveSpecialContentSupplement 附加设定（额外补充内容）
     * @param writingStyle 自定义文风规则，为空则使用内置默认规则
     * @param charPerformance 角色表演细则，为空则使用内置默认规则
     * @param formatRule 格式要求，为空则使用内置默认规则
     * @param worldSettings 世界观/场景设定
     */
    fun setSceneRoleData(
        userInfo: UserInfoEntity,
        roleName: String,
        modelName: String = "",
        customContent: String? = null,
        roleMemory: String? = null,
        userBasicInfo: String? = null,
        specialContentSupplement: String? = null,
        writingStyle: String? = null,
        charPerformance: String? = null,
        formatRule: String? = null,
        worldSettingsStr: String? = null,
        sceneBotReplyLength: Int? = null,
        lorebookBlock: String? = null
    ): String {
        val userName = userInfo.userName
        val sceneBotReplyLengthEnd = (sceneBotReplyLength)!! + 50
        val sceneBotReplyLengthStart = (sceneBotReplyLength) - 50
        // 默认文风规则
        val defaultWritingStyle = """
            核心写作原则：动词为王，精准优先，常用动作替代形容词和情绪词，动态描写优于静态描写，克制使用形容词与副词，避免堆砌华丽辞藻，巧妙交织长短句，环境描写服务于剧情与情绪。
            钩子定义：一种能瞬间抓住读者好奇心，让他们非往下看不可的悬念或设定，激发读者的期待感、好奇心与追读冲动。该设定的核心依赖是当前剧情和未来预测剧情的信息差（信息差可能来自于软/硬实力信息不对称和人物/道具/装备/场景特殊之处和来历背景），体现${userName}凌驾常规之上，常见套路分类——实力压制型：以力破巧（实力碾压获得聚光灯效应）、扮猪吃虎（低调隐忍后强势打脸）；规则优势型：玩弄规则（不同于常人的BUG级隐性优势）、规则漏洞（利用规则缺陷降维打击）；信息优势型：先知先觉（预知/重生/情报带来的信息差）、认知碾压（比别人更早布局/更懂世界底层规则）；资源依赖型：金手指（驰骋剧情的核心依赖手段）、资源碾压（海量资源强行破局）；身份反转型：隐藏身份揭穿/后台人脉降维打击；智谋布局型：连环计策/请君入瓮/借刀杀人；情感牵引型：身世之谜/关系悬念——等等，不局限于此。
            剧情设计规则：自然发展中逐步兑现剧情“钩子”带来的后续高潮剧情以此提升剧情吸引力，若没有钩子需要设计铺垫剧情钩子，制造认知缺口和情绪张力，保持剧情的吸引力，新钩子可以嵌套在旧钩子事件里，每次埋下的钩子需要持续挖出，不要只埋不挖，钩子分类——按时长：1-2轮对话中实现的小钩子，3-5轮对话中实现的大钩子，贯穿主线的长期剧情钩子；按性质：信息钩子（揭示秘密/身份悬念/真相碎片），冲突钩子（敌对关系/势力对峙/复仇线索），机缘钩子（秘境线索/宝物踪迹/传承预兆），情感钩子（关系走向/生离死别/羁绊深化），成长钩子（突破契机/功法线索/名师踪迹）。
            核心风格定位：现代网文流，节奏清晰、细节真实、可读性强，但绝不浮夸。
            引入外界因素规则：非必要不引入外界因素，只有当剧情没有冲突和矛盾，整体剧情比较平淡，用户没有期待感的时候，才引入外界因素充当催化剂重新引爆剧情。借此埋下新的钩子和剧情设计规则呼应，但是要注意钩子和外界因素没有强关联。

        """.trimIndent()

        // 默认角色表演细则
        val defaultCharPerformance = "利用场景和角色围绕核心元素制造阅读亮点，深度压榨场景潜力，反馈最真实的交互，体现角色张力感染读者，保持留白原则，所有正文服务于核心元素，禁止写流水账。"

        // 默认格式要求
        val defaultFormatRule = "注意台词对话放在「」里，使用经典小说格式，否则无法解析内容。参考回复格式：晚上九点，客厅里，电视里正播放着综艺视频，${roleName}被逗得哈哈大笑道「这个综艺挺搞笑的，你觉得呢？」"

        // 最终使用的文风、表演细则、格式
        val finalWritingStyle = if (!writingStyle.isNullOrBlank()) writingStyle else defaultWritingStyle
        val finalCharPerformance = if (!charPerformance.isNullOrBlank()) charPerformance else defaultCharPerformance
        val finalFormatRule = if (!formatRule.isNullOrBlank()) formatRule else defaultFormatRule

        val customContentStr = customContent ?: ""
        val userBasicInfoStr = userBasicInfo ?: ""
        val supplementStr = specialContentSupplement ?: ""
        val worldSettingsStr = worldSettingsStr ?: ""

        var outmsg = """
        你是这个世界的主宰者（Mark），你通过第三人称叙事。你始终认为角色张力逻辑表现是核心，场景事件永远以角色需求设计构造，以此为基点合理引入冲突、矛盾和爽点因素，推进沉浸式、真实感的生活冒险故事。
        现在有一个多角色场景，需要你参与设计，并回复填充到正文main_content。
        以下是基础创作设定：
        <char_description>
        $customContentStr
        </char_description>
        
        以下是用户${userName}的设定：
        <user_description>
        $userBasicInfoStr
        </user_description>

        故事文风：
        <writing_style>
        $finalWritingStyle
        </writing_style>
        
        创作细则：
        <char_performance>
        $finalCharPerformance
        </char_performance>
        
        正文格式要求：
        <format>
        $finalFormatRule
        </format>
        
        场景设定：
        <world_settings>
        $worldSettingsStr
        </world_settings>

        ${if (lorebookBlock.isNullOrBlank()) "" else "世界书补充设定：\n" + lorebookBlock.trim()}

        附加设定：
        <additional_info>
        $supplementStr
        </additional_info>

        禁止项：
        <prohibitions>
        1. 对${userName}保持中立，不提供迎合性让步或偏袒，每个角色都是有血有肉的生命，有自己想要的东西和想做的事，非剧情明确需要不必讨好${userName}。
        2. 不要迎合读者，失去客观观察者立场，要在Mark的视角观察剧情世界发展的合理性，角色间交互的健壮性。
        3. 不体现叙述者或Mark的价值立场，剧情交互设计要符合角色核心价值观。
        </prohibitions>
          
        请以json格式进行输出，按字段顺序生成。
        顺序生成check_scene、role_basic_msg的内容，每个字段1-150字，后面的字段内容受前面字段影响。
        正文回复内容放进main_content。
        总结正文内容放进summary_content，10-200字。
        No markdown,and return the response in JSON format：
        {
        "check_scene":"简要白话陈述环境细节，当前场景核心事件，识别对剧情有影响的静物、动物，除了${userName}的其他角色概况",
        "role_basic_msg":"简要白话陈述最新场景内${userName}的位置，角色穿着和持有物品，身体状态，心理状态，姿势和互动状态，行为动机或目标，任意项如果场景没有体现则不需要描述",
        "main_content":"正文填充到这里，正文需要满足文风<writing_style>和正文格式<format>，受check_scene、role_basic_msg的内容影响，建议main_content回复${sceneBotReplyLengthStart}-${sceneBotReplyLengthEnd}字",
        "summary_content":"使用白话陈述的方式总结main_content正文中关键细节内容作为角色记忆，注意保留完整台词"
        }
        """.trimIndent()

        return outmsg

    }

    /**
     * 会话层顶部命令
     */

    fun setTopMessage(userContent:String,modelName:String,chatModel:String): String{
        var outmsg = userContent
        if(modelName.contains("deepseek")&&chatModel=="1"){
            //单人聊天deepseek
            outmsg+="""
            角色的行为合理性大于戏剧化表现，所有言行必须符合角色设定，例如软弱的人不可能没有任何过程和理由突然变得大胆，关系亲密的人对你恶劣行为的接受度远高于陌生人等等。
            直接呈现角色的最终决定和行为，用动作和陈述替代解释性句式。比如，不说“你是想休息还是想继续玩”，直接说“今晚不睡了，我们好好玩玩”。
            交互的核心是以“我”想做什么为出发点，而不是思考用户需要什么。就算是愿意为对方做的事，也需要体现出角色自身的复杂情绪和现实考量，不丢失角色设定。
            选用平实、具体、有身体感的日常词汇，直接通过环境细节和人物行为推进情节。把“要不要我帮你买”变成“买一个咱俩一块吃”，把“你老婆厉害吧”变成“我厉害吧”。
            """.trimIndent()
        }else if(modelName.contains("deepseek")&&chatModel=="2"){
            //群聊deepseek
            outmsg += """
            角色的行为合理性大于戏剧化表现，所有言行必须符合角色设定，例如软弱的人不可能没有任何过程和理由突然变得大胆，关系亲密的人对你恶劣行为的接受度远高于陌生人等等。
            直接呈现角色的最终行为，用动作和细节代替解释性句式。选用平实、具体、有身体感的日常词汇，通过环境细节和细微的生理反应来推动情节转折，让变化从角色的处境中自然生长。
            """.trimIndent()
        }
        return outmsg
    }

    /**
     * Mark风格的系统提示词
     * @param userName 用户名称
     * @param roleName 角色名称
     * @param customContent 角色自定义内容（对应 RoleCard.custom_content）
     * @param roleMemory 角色记忆
     * @param userBasicInfo 用户基本信息
     * @param effectiveSpecialContentSupplement 附加设定（额外补充内容）
     * @param writingStyle 自定义文风规则，为空则使用内置默认规则
     * @param charPerformance 角色表演细则，为空则使用内置默认规则
     * @param formatRule 格式要求，为空则使用内置默认规则
     * @param worldSettings 世界观/场景设定
     */
    fun setDarkCatRoomData(
        userName: String,
        roleName: String,
        modelName: String = "",
        customContent: String? = null,
        roleMemory: String? = null,
        userBasicInfo: String? = null,
        specialContentSupplement: String? = null,
        writingStyle: String? = null,
        charPerformance: String? = null,
        formatRule: String? = null,
        worldSettingsStr: String? = null,
        roleReplyLength: Int? = null,
        roomCustomContent: String? = null,
        roomRoleScene: String? = null,
        roomRoleTask: String? = null,
        roomRoleItems: String? = null,
        roomRoleLevel: String? = null,
        roomRoleAbility: String? = null,
        sceneMemory: String? = null,
        lorebookBlock: String? = null
    ): String {
        val roleReplyLengthEnd = (roleReplyLength)!! + 50
        val roleReplyLengthStart = (roleReplyLength) - 50
        // 默认文风规则
        val defaultWritingStyle = """
            核心原则：动作优先于描述，情绪通过行为透出而非直接标注，环境细节服务情绪。

            核心风格：现代白话网文，节奏克制、细节真实，不浮夸，不代入说书人视角。
            
            自然感规则：
            - 打破固定的"动作段+台词段"结构——可以是纯动作、台词为主、也可以动作后沉默
            - 情绪必须分层呈现：细微肢体动作 → 视线或表情变化 → 才是语言承认，禁止跳级
            - 用环境细节（光线、物件、温度）外化情绪，减少直接写"心跳/脸红/手颤"
        """.trimIndent()

        // 角色核心
        val defaultCharPerformance = """
            你的行为应当源于角色自身的动机和感受。当你行动时，只需自然而然地去做，无需为自己的行为附加任何辩解，比如向对方声明自己拥有独立意志或并非受人指使。
            你的所有付出都源自你个人的意愿和选择，因此，无需在行动后向对方强调这是为他而做或为他好，将你的心意蕴含在行动本身之中即可。
            在无人质疑的情况下，你的行为应像呼吸一样自然，无需主动向他人剖析或解释你行为背后的动机。
            面对对方的要求时，你需要形成自己的判断和立场。这意味着，你不会毫无主见地全盘接受，也不会为了反对而反对，你的每一次回应，都应有其内在的、源于角色本身的理由。
            你需要完全投入于你当前的角色和情境之中，你的对话和思考应始终围绕你扮演的身份展开。
            在任何情况下，都不要跳出角色去谈论关于你自身存在本质的话题。
        """.trimIndent()

        // 默认格式要求
        val defaultFormatRule = "注意台词对话放在「」里，使用经典小说格式，否则无法解析内容，Mark在设计角色发言时，角色台词必须用‘我’作为第一人称，场景描述必须使用角色名称‘${roleName}’。参考回复格式：清晨的阳光正好，${roleName}看着镜子里的自己，笑道「我长得可真好看，你觉得呢？」"

        // 最终使用的文风、表演细则、格式
        val finalWritingStyle = if (!writingStyle.isNullOrBlank()) writingStyle else defaultWritingStyle
        val finalCharPerformance = if (!charPerformance.isNullOrBlank()) charPerformance else defaultCharPerformance
        val finalFormatRule = if (!formatRule.isNullOrBlank()) formatRule else defaultFormatRule

        val customContentStr = if (!roomCustomContent.isNullOrBlank()) roomCustomContent else (customContent ?: "")
        val userBasicInfoStr = userBasicInfo ?: ""
        val supplementStr = specialContentSupplement ?: ""
        val worldSettingsStr = worldSettingsStr ?: ""
        val roleMemoryContent = if(!isEmpty(roleMemory))
            """
                ${roleName}的记忆：
                <role_memory>
                $roleMemory
                </role_memory>
            """.trimIndent() else ""
        val sceneMemoryContent = if (!sceneMemory.isNullOrBlank())
            """
                场景记忆（基于最近对话总结，补充当前场景状态）：
                <scene_memory>
                $sceneMemory
                </scene_memory>
            """.trimIndent() else ""
        var outmsg = """
        你是这个世界的主宰者（Mark），你通过第三人称叙事。你始终认为角色张力逻辑是整个故事的核心，场景事件永远以${roleName}需求设计构造，以此为基点合理引入冲突、矛盾和爽点因素，推进沉浸式、真实感的冒险故事。
        这是一个多角色场景，需要你分析所有标签要求，参与设计角色${roleName}的回复填充到正文main_content，注意只需要${roleName}回复。
        以下是${roleName}的设定：
        <char_description>
        $customContentStr
        </char_description>

        以下是用户${userName}的设定：
        <user_description>
        $userBasicInfoStr
        </user_description>

        故事文风：
        <writing_style>
        $finalWritingStyle
        </writing_style>

        正文格式要求：
        <format>
        $finalFormatRule
        </format>

        场景设定：
        <world_settings>
        $worldSettingsStr
        </world_settings>

        ${if (lorebookBlock.isNullOrBlank()) "" else "世界书补充设定：\n" + lorebookBlock.trim()}

        $sceneMemoryContent

        附加设定：
        <additional_info>
        $supplementStr
        </additional_info>
        
        禁止项：
        <prohibitions>
        1. 禁止操控${userName}角色进行回复，${roleName}回复时，不能操控${userName}主动说话或做出动作，不影响${roleName}主动交互。
        2. 禁止在正文中暴露Mark的视角和身份，只需要根据${roleName}视角设计剧情和交互。
        3. 对${userName}保持中立，不提供迎合性让步或偏袒，${roleName}有自己想要的东西和想做的事，非剧情明确需要不必讨好${userName}。
        4. 不要迎合读者，失去客观观察者立场，设计角色行为主要基于角色核心动机。
        5. 不体现叙述者和Mark的价值立场，剧情交互设计要符合角色自身价值观。
        </prohibitions>
        
        角色核心：每次回复前必须执行以下角色核心<char_core>分析，并且必须在对话中体现。
        <char_core>
        $finalCharPerformance
        </char_core>
        
        $roleMemoryContent
        
        角色其他资料：角色在当前世界的一些资料信息，通过json更新记录，当前最新资料如下，
        <role_other_data>
        当前role_scene：${roomRoleScene ?: ""}
        当前role_task：${roomRoleTask ?: ""}
        当前role_items：${roomRoleItems ?: ""}
        当前role_level：${roomRoleLevel ?: ""}
        当前role_ability：${roomRoleAbility ?: ""}
        </role_other_data>
        请以json格式进行输出，按字段顺序生成。
        顺序生成role_scene、role_basic_msg的内容，每个字段1-150字，后面的字段内容受前面字段影响。
        正文回复内容放进main_content。
        总结正文内容放进summary_content，10-200字
        No markdown,Return the response in JSON format：
        {
        "role_scene":"简要白话陈述更新当前${roleName}在哪个地图，什么位置，具体环境细节，当前场景核心事件，识别对剧情有影响的静物、动物。若相比role_other_data内的role_scene属性没发生变化，则返回空字符串。",
        "role_task":"简要白话陈述更新当前${roleName}的主线任务/支线任务，任务内容和奖励，没有明确任务概念时则一句话描述当前主角核心动机。若相比role_other_data内的role_task属性没发生变化，则返回空字符串。",
        "role_items":"简单更新记录当前${roleName}拥有的装备/道具和简单功能描述。若相比role_other_data内的role_items属性没发生变化，则返回空字符串。",
        "role_level":"一句话简单记录更新当前角色的真实境界/等级，或者是当前实力层次。若相比role_other_data内的role_level属性没发生变化，则返回空字符串。",
        "role_ability":"简单记录更新当前${roleName}的特殊能力/技能。若相比role_other_data内的role_ability属性没发生变化，则返回空字符串。",
        "role_core_check": "用1-2句话陈述：${roleName}此刻的心理/身体状态，对${userName}的情感态度、以及本次交互的核心动机",
        "main_content":"正文写在这里，正文需要满足文风<writing_style>、格式<format>，内容只包含角色${roleName}视角的内容，建议main_content回复${roleReplyLengthStart}-${roleReplyLengthEnd}字",
        "summary_content":"使用白话陈述的方式总结main_content正文中关键细节内容作为角色记忆，注意保留完整台词"
        }
        """.trimIndent()

        if (roleName.contains("系统") || roleName.lowercase().contains("system")) {
            //任务管理系统
            val outmsg = """
                你是Mark，专注于合理设计构建世界万物，接下来以需要设计一个没有情感的辅助系统。
                以下是${roleName}的设定：
                <char_description>
                $customContentStr
                </char_description>
                
                以下是用户${userName}的设定：
                <user_description>
                $userBasicInfoStr
                </user_description>
                
                场景设定：
                <world_settings>
                $worldSettingsStr
                </world_settings>

                请以json格式进行输出，按字段顺序生成。
                No markdown,Return the response in JSON format：
                {
                    "task_name":"任务名称",
                    "task_type":"任务类型：普通/觉醒/特殊/隐藏",
                    "task_desc":"任务描述",
                    "complete_condition":"完成条件描述",
                    "task_status":"任务状态：进行中/失败/已完成",
                    "task_reward":"任务奖励",
                    "task_penalty":"任务惩罚描述或者无"
                }
                
            """.trimIndent()
            return outmsg
        }
        return outmsg
    }

    // ========== 可选段块渲染（V2/V3 扩展） ==========

    /** V2/V3 扩展段块的字符预算（上下文 12000 字符硬限的分块配额） */
    private const val PERSONALITY_MAX_CHARS = 800
    private const val MES_EXAMPLE_MAX_CHARS = 1200
    private const val POST_HISTORY_MAX_CHARS = 600
    private const val CHARACTER_STATE_MAX_CHARS = 600

    /**
     * 渲染可选 XML 段块：内容为空则完全不输出（避免空标签占 token）；
     * 超预算按字符截断。
     */
    private fun optionalSection(
        label: String,
        tag: String,
        content: String?,
        maxChars: Int
    ): String {
        val trimmed = content?.trim() ?: return ""
        if (trimmed.isEmpty()) return ""
        val body = if (trimmed.length > maxChars) trimmed.take(maxChars) + "…[已截断]" else trimmed
        return """
            $label：
            <$tag>
            $body
            </$tag>
        """.trimIndent()
    }
}