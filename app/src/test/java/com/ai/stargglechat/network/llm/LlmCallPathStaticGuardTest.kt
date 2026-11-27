package com.ai.stargglechat.network.llm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 防回归闸：LLM 调用链不得再出现云端 router 地址或服务端专用请求头。
 *
 * 提交 78e7ea1 曾把 33 处调用硬编码到 DEFAULT_LLM_URL；本测试锁死“本地接管”的成果。
 *
 * 2026-11 契约升级：online 开关恢复网关出站，但网关 token（X-Starggle-* 头 /
 * DEFAULT_LLM_URL 引用）只允许收口在 [StarggleGateway] 一个文件里，服务文件永远
 * 零字面量——由 gatewayTokensLiveOnlyInGatewayOwnerFiles 全仓白名单锁定，由
 * gatewayOwnerFileDeclaresTheFullLegacyContract 防止收口文件被搬空。
 */
class LlmCallPathStaticGuardTest {

    companion object {
        /** 网关契约头/URL 的唯一合法居所（相对 app/src/main/java/com/ai/stargglechat）。 */
        private const val GATEWAY_OWNER = "network/llm/StarggleGateway.kt"

        /** DEFAULT_LLM_URL 的合法居所：常量定义处 + 网关收口文件。 */
        private val LLM_URL_OWNERS = setOf(
            "config/ServerConfig.kt",
            GATEWAY_OWNER
        )

        /** 收口文件必须声明完整旧契约，缺一即失败。 */
        private val FULL_CONTRACT_TOKENS = listOf(
            "X-Starggle-Purpose",
            "X-Starggle-Response-Format",
            "X-Starggle-Thinking",
            "X-Starggle-User-Id",
            "DEFAULT_LLM_URL"
        )
    }

    private val files = listOf(
        "network/service/CallModelStreamService.kt",
        "network/service/DeepSeekService.kt",
        "network/service/RoomAdventureCallService.kt",
        "network/service/RoomAIService.kt",
        "network/service/RoleContentSummaryService.kt",
        "data/service/ChatStreamService.kt",
        "data/service/PersonaExtractionService.kt",
        "data/service/RoomPossibleDialogueService.kt",
        "data/service/UserPossibleDialogueService.kt",
        "network/service/tts/TTSManager.kt"
    )

    private val forbidden = listOf(
        "DEFAULT_LLM_URL",
        "X-Starggle",
        "put(\"model\", \"\")",
        "\"Authorization\", \"\""
    )

    @Test
    fun `live llm call paths do not reference cloud router`() {
        val root = projectRoot()
        val violations = mutableListOf<String>()

        files.forEach { relative ->
            val file = File(root, "app/src/main/java/com/ai/stargglechat/$relative")
            assertTrue("missing file: ${file.path}", file.exists())

            file.readLines().forEachIndexed { index, raw ->
                val line = raw.trim()
                if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) return@forEachIndexed
                forbidden.forEach { token ->
                    if (line.contains(token)) {
                        violations += "${file.name}:${index + 1} contains $token"
                    }
                }
            }
        }

        assertTrue("cloud-router leftovers:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun `gateway tokens live only in the gateway owner files`() {
        val root = File(projectRoot(), "app/src/main/java/com/ai/stargglechat")
        val violations = mutableListOf<String>()

        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val relative = file.relativeTo(root).normalizedPath()
            file.readLines().forEachIndexed { index, raw ->
                val line = raw.trim()
                if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) return@forEachIndexed
                if (line.contains("X-Starggle") && relative != GATEWAY_OWNER) {
                    violations += "${file.name}:${index + 1} contains X-Starggle (owner=$GATEWAY_OWNER)"
                }
                if (line.contains("DEFAULT_LLM_URL") && relative !in LLM_URL_OWNERS) {
                    violations += "${file.name}:${index + 1} contains DEFAULT_LLM_URL (owners=$LLM_URL_OWNERS)"
                }
            }
        }

        assertTrue(
            "gateway tokens escaped the owner file:\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    @Test
    fun `gateway owner file declares the full legacy contract`() {
        val owner = File(projectRoot(), "app/src/main/java/com/ai/stargglechat/$GATEWAY_OWNER")
        assertTrue("missing gateway owner file: ${owner.path}", owner.exists())
        val source = owner.readText()
        val missing = FULL_CONTRACT_TOKENS.filter { !source.contains(it) }
        assertTrue(
            "gateway owner file lost contract tokens: $missing",
            missing.isEmpty()
        )
    }

    private fun projectRoot(): File {
        // Gradle 单测工作目录可能是仓库根目录，也可能是 app/ 模块目录
        val candidates = listOf(File("."), File(".."))
        return candidates.firstOrNull {
            File(it, "app/src/main/java/com/ai/stargglechat").isDirectory
        }?.canonicalFile ?: File(".").canonicalFile
    }
}

/** Windows/Unix 路径分隔符统一为 '/'，保证白名单匹配与平台无关。 */
private fun File.normalizedPath(): String = path.replace(File.separatorChar, '/')
