package com.ai.stargglechat.data.util

/**
 * 用于处理请求大模型报文和大模型返回的数据
 */
object DealJsonSchema {
    //在用户消息user_content中增加 json 提示命令
    fun userContentAddJson(roleName: String,userContent: String,replyLength: Int,dealMode: String): String {
        val replyLengthEnd = (replyLength) + 50
        val replyLengthStart = (replyLength) - 50
        var userContentTmp = userContent
        if(dealMode=="1"){
            //角色请求
            userContentTmp = userContentTmp+
                    "\n\n请以json格式进行输出，按字段顺序生成，" +
//                    "顺序生成scene_info、scene_other_roles、scene_task、role_basic_msg、role_get_msg的内容，每个字段1-150字，后面的字段内容受前面字段影响。\n"+
//                    "回忆\n"+
                    "正文回复内容放进main_content，main_content字数独立计算，不要过度参考上文篇幅，建议正文回复 $replyLengthStart~$replyLengthEnd 字。\n"+
                    "总结正文内容放进summary_content，10-150字\n" +
//                    "Return the response in JSON format：\n" +
//                    "{" +
//                    "\"scene_info\":\"简要白话陈述环境细节，识别对剧情有影响的静物、动物...\",\n" +
//                    "\"scene_other_roles\":\"简要白话陈述场景中除了${roleName}的其他角色概况...\",\n" +
//                    "\"scene_task\":\"简要白话陈述当前场景核心事件...\",\n" +
//                    "\"role_basic_msg\":\"简要白话陈述${roleName}所处地点和详细位置，角色穿着和持有物品，身体状态，心理状态，姿势和互动状态，行为动机或目标，任意项如果场景没有体现则不需要描述。\",\n" +
//                    "\"role_get_msg\":\"简要白话陈述最新场景内${roleName}通过五感中某些感知获得的剧情信息\",\n" +
//                    "\"main_content\":\"正文内容...\",\n" +
//                    "\"summary_content\":\"使用白话陈述的方式总结正文中关键细节内容作为角色记忆，注意保留完整台词\"\n" +
                    "}"
        }else if(dealMode=="2"){
            //旁白请求，暂时和角色请求一样，后续会优化文案
            userContentTmp = userContentTmp+
                    "\n\n请以json格式进行输出，按字段顺序生成，" +
//                    "顺序生成scene_info、scene_other_roles、scene_task、role_basic_msg、role_get_msg的内容，每个字段1-150字，后面的字段内容受前面字段影响。\n"+
                    "正文回复内容放进main_content，main_content字数独立计算，不要过度参考上文篇幅，建议正文回复 $replyLengthStart~$replyLengthEnd 字。\n"+
                    "总结正文内容放进summary_content，10-150字\n" +
//                    "Return the response in JSON format：\n" +
//                    "{" +
//                    "\"scene_info\":\"简要白话陈述环境细节，识别对剧情有影响的静物、动物...\",\n" +
//                    "\"scene_other_roles\":\"简要白话陈述场景中除了${roleName}的其他角色概况...\",\n" +
//                    "\"scene_task\":\"简要白话陈述当前场景核心事件...\",\n" +
//                    "\"role_basic_msg\":\"简要白话陈述${roleName}所处地点和详细位置，角色穿着和持有物品，身体状态，心理状态，姿势和互动状态，行为动机或目标，任意项如果场景没有体现则不需要描述。\",\n" +
//                    "\"role_get_msg\":\"简要白话陈述最新场景内${roleName}通过五感中某些感知获得的剧情信息\",\n" +
//                    "\"main_content\":\"正文内容...\",\n" +
//                    "\"summary_content\":\"使用白话陈述的方式总结正文中关键细节内容作为角色记忆，注意保留完整台词\"\n" +
                    "}"
        }

        return userContentTmp
    }
    /**
     * 解析大模型返回的json转换为map，非deepseek大模型不用调用本方法
     * system_content格式为：
     * {"scene_info":"","scene_other_roles":"","scene_task":"","role_basic_msg":"","role_get_msg":"","main_content":"","summary_content":""}
     */
    fun systemContentJsonToMap(systemContent: String): Map<String, String> {
        return try {
            val jsonObject = org.json.JSONObject(systemContent)
            mapOf(
                "check_rule" to jsonObject.optString("check_rule", ""),
                "scene_info" to jsonObject.optString("scene_info", ""),
                "scene_other_roles" to jsonObject.optString("scene_other_roles", ""),
                "scene_task" to jsonObject.optString("scene_task", ""),
                "role_basic_msg" to jsonObject.optString("role_basic_msg", ""),
                "role_get_msg" to jsonObject.optString("role_get_msg", ""),
                "main_content" to jsonObject.optString("main_content", ""),
                "summary_content" to jsonObject.optString("summary_content", ""),
                "custom_content" to jsonObject.optString("custom_content", ""),
                "role_scene" to jsonObject.optString("role_scene", ""),
                "role_task" to jsonObject.optString("role_task", ""),
                "role_items" to jsonObject.optString("role_items", ""),
                "role_level" to jsonObject.optString("role_level", ""),
                "role_ability" to jsonObject.optString("role_ability", ""),
                "task_name" to jsonObject.optString("task_name", ""),
                "task_type" to jsonObject.optString("task_type", ""),
                "task_desc" to jsonObject.optString("task_desc", ""),
                "task_status" to jsonObject.optString("task_status", ""),
                "complete_condition" to jsonObject.optString("complete_condition", ""),
                "task_reward" to jsonObject.optString("task_reward", ""),
                "task_penalty" to jsonObject.optString("task_penalty", "")
            )
        } catch (e: Exception) {
            emptyMap()
        }
    }
}