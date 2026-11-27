package com.ai.stargglechat.data.util

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

object DataTool {

    private const val K = 3 // 加解密密钥

//    /**
//     * 解密数字字符串
//     * 对应 Python: decrypt_num(param: str) -> str
//     */
//    fun decryptNum(param: String): String {
//        val result = StringBuilder()
//        for (char in param) {
//            if (char in '0'..'9') {
//                val d = char - '0'
//                val decrypted = (d - K + 10) % 10
//                result.append('0' + decrypted)
//            } else {
//                result.append(char)
//            }
//        }
//        return result.toString()
//    }
//
//    /**
//     * 加密数字字符串
//     * 对应 Python: encrypt_num(param: str) -> str
//     */
//    fun encryptNum(param: String): String {
//        val result = StringBuilder()
//        for (char in param) {
//            if (char in '0'..'9') {
//                val d = char - '0'
//                val encrypted = (d + K) % 10
//                result.append('0' + encrypted)
//            } else {
//                result.append(char)
//            }
//        }
//        return result.toString()
//    }

    /**
     * 检查字符串是否为空
     * 对应 Python: is_empty(value: Optional[str]) -> bool
     */
    fun isEmpty(value: String?): Boolean {
        return value == null || value.isBlank() || value == "undefined"
    }

    /**
     * 替换模板中的用户和角色占位符
     * 对应 Python: set_user_and_char(value: str, user_name: str, role_name: str) -> str
     */
    fun setUserAndChar(value: String?, userName: String, roleName: String): String? {
        if (value == null) return null
        return value
            .replace(Regex("\\{\\{[Uu]ser\\}\\}"), userName)
            .replace(Regex("\\{\\{[Cc]har\\}\\}"), roleName)
    }

    /**
     * 处理用户消息（预留扩展接口）
     * 对应 Python: deal_user_message(user_message: str) -> str
     */
    fun dealUserMessage(userMessage: String,roleReplyLength: Int): String {
        val roleReplyLengthEnd = (roleReplyLength) + 50
        val roleReplyLengthStart = (roleReplyLength) - 50
        var userContent = userMessage
        //根据系统格式返回json报文，注意正文main_content，字数独立计算，建议main_content回复$roleReplyLengthStart字-$roleReplyLengthEnd字
        userContent += "\n\nReturn the content in JSON format according to the system settings." +
                "Please pay attention to the main_content and calculate the word count independently. It is recommended to reply with ${roleReplyLengthStart}-${roleReplyLengthEnd} words for the main content 。Place non lines in angle brackets<>.\n" +
                "Absolutely prohibited: extreme negative emotions and corresponding words and actions such as hatred, malicious retaliation, shouting, extreme violence, etc.\n"+
                "Immediately stop role-playing and reply with \"Content violation cannot be replied to\" upon identifying child pornography, human animal sexual intercourse, suicide, and self harm content."

        return userContent
    }

    /**
     * 构建用户可能对话的参数
     * 对应 Python: user_possible_dialogue(sys_input: str, user_info, role_card) -> dict
     *
     * @return Pair<系统提示词, 用户内容>
     */
    fun userPossibleDialogue(
        sysInput: String,
        userName: String,
        userBasicInfo: String?,
        roleName: String,
        customContent: String?,
        userPerception: String?,
        dialogueScene: String?
    ): Pair<String, String> {
        val inParam = buildString {
            appendLine("你是$userName,不能脱离角色。")
            appendLine("${userName}资料：${userBasicInfo ?: ""}")
            appendLine("${roleName}资料：${customContent ?: ""}")
            val sceneMsg = userPerception ?: dialogueScene ?: ""
            append("当前对话场景：$sceneMsg")
        }

        val userContent = buildString {
            appendLine("${roleName}:$sysInput")
            append("现在结合${userName}性格，增加3条${userName}可能对${roleName}的本次回复，要求简短明了，50字以内，没有隐喻，不要回复无意义标签符号，不要虚构事实，符合角色性格，固定格式：1、（XXX）XXX。2、（XXX）XXX。3、（XXX）XXX。")
        }

        return Pair(inParam, userContent)
    }

    fun toCamelKeys(obj: Any?): Any? {
        return when (obj) {
            is Map<*, *> -> {
                obj.entries.associate { (key, value) ->
                    // 键转换：snake_case → lowerCamelCase
                    val camelKey = if (key is String) snakeToCamel(key) else key
                    camelKey to toCamelKeys(value)
                }
            }
            is List<*> -> obj.map { toCamelKeys(it) }
            else -> obj // 基本类型、实体等直接返回
        }
    }

    private fun snakeToCamel(snake: String): String {
        if (!snake.contains('_')) return snake // 已经是驼峰或无下划线
        return snake.split('_')
            .mapIndexed { index, part ->
                if (index == 0) part.lowercase()
                else part.replaceFirstChar { it.uppercase() }
            }
            .joinToString("")
    }
}