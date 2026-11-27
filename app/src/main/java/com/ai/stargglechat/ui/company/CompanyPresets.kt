package com.ai.stargglechat.ui.company

/** 添加运营商时的常用预设：选择后自动填充名称与地址，字段仍可手动修改。 */
data class CompanyPreset(
    val name: String,
    val url: String
)

object CompanyPresets {
    val all: List<CompanyPreset> = listOf(
        CompanyPreset("DeepSeek", "https://api.deepseek.com"),
        CompanyPreset("OpenAI", "https://api.openai.com/v1"),
        CompanyPreset("OpenRouter", "https://openrouter.ai/api/v1"),
        CompanyPreset(
            "Gemini (OpenAI 兼容)",
            "https://generativelanguage.googleapis.com/v1beta/openai"
        ),
        CompanyPreset(
            "通义千问 DashScope",
            "https://dashscope.aliyuncs.com/compatible-mode/v1"
        ),
        CompanyPreset("Moonshot Kimi", "https://api.moonshot.cn/v1"),
        CompanyPreset("智谱 GLM", "https://open.bigmodel.cn/api/paas/v4"),
        CompanyPreset("硅基流动", "https://api.siliconflow.cn/v1"),
        CompanyPreset("MiniMax", "https://api.minimax.chat/v1"),
        CompanyPreset("本地 Ollama", "http://localhost:11434/v1")
    )

    /** 边输入边过滤：匹配名称或 URL；空查询返回全部。 */
    fun filter(query: String): List<CompanyPreset> {
        val q = query.trim()
        if (q.isBlank()) return all
        return all.filter {
            it.name.contains(q, ignoreCase = true) || it.url.contains(q, ignoreCase = true)
        }
    }
}
