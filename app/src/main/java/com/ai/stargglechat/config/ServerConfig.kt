package com.ai.stargglechat.config

/**
 * 集中管理静态资源/认证服务器地址（图片、auth 端点等）。
 * 与 [com.ai.stargglechat.network.RetrofitClient] 的 API 服务器地址分离：
 * - 本地图片服务端口 9011（API 端口 8081）
 * - 云端统一域名 https://www.starggle.com
 */
object ServerConfig {
    /** 本地静态资源服务器默认端口 */
    private const val DEFAULT_LOCAL_PORT = 9011

    /** 云端静态资源服务器地址（不含末尾 /） */
    private const val DEFAULT_REMOTE_URL = "https://www.starggle.com" //国外官网,获取会员和角色数据以及LLM请求
    //private const val DEFAULT_REMOTE_URL = "http://10.0.2.2:9011"   //本地官网,获取会员和角色数据
    private const val DEFAULT_LLM_PRE_URL = "http://10.0.2.2:9010"   //本地LLM，转发大模型请求
    /** 默认 LLM 路由地址，未配置模型时使用 */
    const val DEFAULT_LLM_URL = "$DEFAULT_REMOTE_URL/router/call-manage/chat/completions"
    /**
     * 静态资源服务器 base URL（不含末尾 /）。
     * 本地示例: http://192.168.x.x:9011
     * 云端示例: https://www.starggle.com
     */
    var staticServerUrl: String = DEFAULT_REMOTE_URL
        private set

    /**
     * 根据连接模式初始化静态资源服务器地址。
     *
     * @param isRemote 是否远程连接（云端模式）
     * @param localIp 本地服务器 IP（仅本地模式使用）
     * @param port 本地静态资源服务器端口，默认 9011
     */
    fun init(isRemote: Boolean, localIp: String?, port: Int = DEFAULT_LOCAL_PORT) {
        staticServerUrl = if (!isRemote && !localIp.isNullOrBlank()) {
            "http://$localIp:$port"
        } else {
            DEFAULT_REMOTE_URL
        }
    }

    /**
     * 将相对路径或数据库路径转换为完整的服务器图片 URL。
     * - 已是 http/https 开头 → 直接返回
     * - 否则拼接 {staticServerUrl}/{path}（path 已包含子目录，如 avatars/xxx.png）
     */
    fun resolveImageUrl(path: String?): String {
        if (path.isNullOrBlank()) return ""
        if (path.startsWith("http")) return path
        val fullUrl = "$staticServerUrl/${path.trimStart('/')}"
        android.util.Log.d("ServerConfig", "resolveImageUrl base=$staticServerUrl path=$path → $fullUrl")
        return fullUrl
    }

    /**
     * 主叙事流（流式）的本地模型路由键。
     *
     * 不属于 [AsyncPurpose] 的 async1..async15 服务端契约——那 15 个值被
     * AsyncPurposeMappingTest 锁定格式与顺序，主叙事单独用 "main" 避免破坏契约。
     * 本地直连模式下由 [com.ai.stargglechat.network.llm.LlmConfigResolver] 按此键查分路绑定。
     */
    const val PURPOSE_MAIN = "main"

    /**
     * 15 路异步LLM请求的 purpose 标识，作为 X-Starggle-Purpose 头发给 StarggleAPI。
     *
     * 与服务端 async_manage_info.purpose（种子清单 ASYNC_PURPOSE_SEED，管理页 /async-manage）
     * 一一对应：每路可绑定独立模型并由服务端接管 思考/temperature/max_tokens；
     * 服务端未配置/停用该路时回落 is_base="1" 基础模型轮询（旧 "async" 行为）。
     * 修改这里的值必须同步服务端种子清单（安卓端有 AsyncPurposeMappingTest 锁格式）。
     */
    object AsyncPurpose {
        const val SUMMARIZE_REPLY = "async1"      // 冒险正文摘要（RoomAdventureCallService.summarizeReply）
        const val CONVERSATION_MEMORY = "async2"  // 老旧记忆总结（summarizeConversationMemory，自由文本无 json 头）
        const val WORLD_FOUNDATION = "async3"     // 世界基础构建（extractWorldFoundation）
        const val MEMORY_SUMMARY = "async4"       // 记忆摘要与条件任务（extractMemorySummary）
        const val DIRECTOR_OUTLINE = "async5"     // 导演A·弧线方向（extractDirectorOutline）
        const val DIRECTOR_PREVIEW = "async6"     // 导演B·剧情指导（extractDirectorPreview）
        const val DIRECTOR_REVIEW = "async7"      // 导演C·复盘（extractDirectorReview）
        const val ACTOR_SCHEMES = "async8"        // 导演D·角色谋划（extractActorSchemes）
        const val CHARACTER_SNAPSHOT = "async9"   // 角色快照（extractCharacterSnapshot，自由文本无 json 头）
        const val MEMORY_INDEX = "async10"        // 记忆索引（extractMemoryIndex）
        const val WORLD_RECONCILE = "async11"     // 世界状态对账（reconcileWorldState）
        const val NPC_RECONCILE = "async12"       // NPC对账（reconcileNpcInfo）
        const val GENERIC_CHAT = "async13"        // 通用后台对话（DeepSeekService：普通聊天/群聊/建议等）
        const val DUNGEON_DESIGN = "async14"      // 完整副本设计（extractDungeonBrief，一次生成一个完整副本总纲）
        const val WORLD_OUTLINE_DESIGN = "async15" // 全书大纲设计（extractWorldOutlineBrief，一次生成整局世界书：地区链/势力网/跨区主线）
    }
}
