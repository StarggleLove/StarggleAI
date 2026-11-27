//package com.ai.stargglechat.network.service
//
//fun buildChatCompletionsUrl(baseUrl: String, companyId: String): String {
//    // 1. 基础清理：去末尾斜杠
//    var cleanUrl = baseUrl.trimEnd('/')
//
//    // 2. 保护协议部分的 "://"，只对路径（scheme之后的部分）合并连续斜杠
//    val schemeEndIndex = cleanUrl.indexOf("://")
//    if (schemeEndIndex != -1) {
//        val schemePart = cleanUrl.substring(0, schemeEndIndex + 3)  // 包含 "://"
//        var rest = cleanUrl.substring(schemeEndIndex + 3)
//        rest = rest.replace(Regex("/{2,}"), "/")
//        cleanUrl = schemePart + rest
//    } else {
//        // 没有协议则直接合并
//        cleanUrl = cleanUrl.replace(Regex("/{2,}"), "/")
//    }
//
//    // 3. 移除可能已存在的聊天补全端点后缀（兼容多种写法）
//    val possibleEndpoints = listOf(
//        "/chat/completions",
//        "/v1/chat/completions",
//        "/v2/chat/completions",
//        "/completions"
//    )
//    for (endpoint in possibleEndpoints) {
//        if (cleanUrl.endsWith(endpoint)) {
//            cleanUrl = cleanUrl.substringBeforeLast(endpoint)
//            break
//        }
//    }
//    cleanUrl = cleanUrl.trimEnd('/')
//
//    // 4. 根据公司标识决定最终拼接方式
//    val isDeepSeek = companyId.lowercase().contains("deepseek")
//
//    return if (isDeepSeek) {
//        // DeepSeek 不需要 /v1 前缀，但如果 URL 里带了就移除
//        if (cleanUrl.endsWith("/v1")) {
//            cleanUrl = cleanUrl.substringBeforeLast("/v1")
//        } else if (cleanUrl.endsWith("/v1/")) {
//            cleanUrl = cleanUrl.substringBeforeLast("/v1/").trimEnd('/')
//        }
//        "$cleanUrl/chat/completions"
//    } else {
//        // OpenAI 及兼容接口，补齐 /v1/chat/completions
//        val endpoint = if (cleanUrl.endsWith("/v1")) "/chat/completions" else "/v1/chat/completions"
//        "$cleanUrl$endpoint"
//    }
//}