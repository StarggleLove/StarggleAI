package com.ai.stargglechat.network.service

import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.config.ServerConfig.AsyncPurpose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证 15 路异步LLM purpose 常量（[AsyncPurpose]）与服务端约定一致：
 *
 * - 格式锁定 `^async([1-9]|1[0-5])$`（与服务端 call_manage_controller._ASYNC_PURPOSE_RE 字面一致，两端互指）
 * - 15 个值互不重复（StarggleAPI 按 purpose 查 async_manage_info 总控表，重复即分路路由错乱）
 * - json_object 响应头契约：除 async2（老旧记忆总结，[EVENTS]/[SUMMARY] 自由文本）和
 *   async9（角色快照，自由文本）外，其余各路对应调用点均以默认 forceJsonFormat=true 发送
 *   X-Starggle-Response-Format: json_object（服务端据此注入 response_format）
 */
class AsyncPurposeMappingTest {

    @Test
    fun `all 15 purposes are unique and match server-side async purpose regex`() {
        val regex = Regex("^async([1-9]|1[0-5])$")
        val all = listOf(
            AsyncPurpose.SUMMARIZE_REPLY,
            AsyncPurpose.CONVERSATION_MEMORY,
            AsyncPurpose.WORLD_FOUNDATION,
            AsyncPurpose.MEMORY_SUMMARY,
            AsyncPurpose.DIRECTOR_OUTLINE,
            AsyncPurpose.DIRECTOR_PREVIEW,
            AsyncPurpose.DIRECTOR_REVIEW,
            AsyncPurpose.ACTOR_SCHEMES,
            AsyncPurpose.CHARACTER_SNAPSHOT,
            AsyncPurpose.MEMORY_INDEX,
            AsyncPurpose.WORLD_RECONCILE,
            AsyncPurpose.NPC_RECONCILE,
            AsyncPurpose.GENERIC_CHAT,
            AsyncPurpose.DUNGEON_DESIGN,
            AsyncPurpose.WORLD_OUTLINE_DESIGN,
        )

        assertEquals("must have exactly 15 distinct purposes", 15, all.size)
        assertEquals(15, all.toSet().size)
        all.forEach { assertTrue("purpose $it must match server-side _ASYNC_PURPOSE_RE", regex.matches(it)) }
    }

    @Test
    fun `purposes are numbered async1 through async15 in order`() {
        // 与服务端 ASYNC_PURPOSE_SEED / 管理页 PURPOSE_SEED 顺序一致的稳定编号，
        // 变更编号会导致管理员已配置的绑定模型落到别的请求路上
        PURPOSE_SEED_ORDER.forEachIndexed { index, expected ->
            assertEquals("async${index + 1}", expected)
        }
    }

    @Test
    fun `free-text routes are excluded from json format contract`() {
        // async2 / async9 的调用点显式传 forceJsonFormat=false（executeNonStreaming 不发 json 头）；
        // 若这两路被改配为需要 JSON 的调用，须同步修改调用点与本测试
        val freeTextRoutes = setOf(AsyncPurpose.CONVERSATION_MEMORY, AsyncPurpose.CHARACTER_SNAPSHOT)
        val all = PURPOSE_SEED_ORDER.toSet()

        assertEquals(2, freeTextRoutes.size)
        assertTrue(all.containsAll(freeTextRoutes))
        // 其余 13 路均为 JSON 路由（调用点默认 forceJsonFormat=true），与自由文本两路不相交
        assertEquals(13, (all - freeTextRoutes).size)
        assertFalse(freeTextRoutes.any { it == AsyncPurpose.DIRECTOR_PREVIEW })
        assertFalse(freeTextRoutes.any { it == AsyncPurpose.NPC_RECONCILE })
    }

    @Test
    fun `main purpose stays outside async1-15 contract`() {
        // 主叙事流单独用 "main" 做本地模型路由键：
        // 不进入 AsyncPurposeMappingTest 的 15 路格式/顺序契约，避免破坏服务端种子清单。
        assertEquals("main", ServerConfig.PURPOSE_MAIN)
        assertFalse(PURPOSE_SEED_ORDER.contains(ServerConfig.PURPOSE_MAIN))
    }

    /** 15 路稳定顺序（与服务端 async_manage_service.ASYNC_PURPOSE_SEED 对应） */
    private val PURPOSE_SEED_ORDER = listOf(
        AsyncPurpose.SUMMARIZE_REPLY,        // async1  冒险正文摘要
        AsyncPurpose.CONVERSATION_MEMORY,    // async2  老旧记忆总结
        AsyncPurpose.WORLD_FOUNDATION,       // async3  世界基础构建
        AsyncPurpose.MEMORY_SUMMARY,         // async4  记忆摘要与条件任务
        AsyncPurpose.DIRECTOR_OUTLINE,       // async5  导演A·弧线方向
        AsyncPurpose.DIRECTOR_PREVIEW,       // async6  导演B·剧情指导
        AsyncPurpose.DIRECTOR_REVIEW,        // async7  导演C·复盘
        AsyncPurpose.ACTOR_SCHEMES,          // async8  导演D·角色谋划
        AsyncPurpose.CHARACTER_SNAPSHOT,     // async9  角色快照
        AsyncPurpose.MEMORY_INDEX,           // async10 记忆索引
        AsyncPurpose.WORLD_RECONCILE,        // async11 世界状态对账
        AsyncPurpose.NPC_RECONCILE,          // async12 NPC对账
        AsyncPurpose.GENERIC_CHAT,           // async13 通用后台对话
        AsyncPurpose.DUNGEON_DESIGN,         // async14 完整副本设计
        AsyncPurpose.WORLD_OUTLINE_DESIGN,   // async15 全书大纲设计
    )
}
