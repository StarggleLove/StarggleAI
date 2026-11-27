package com.ai.stargglechat.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 防回归闸：国际化覆盖范围内的 UI 文件，非注释代码行不得再出现硬编码中文。
 *
 * 迁移约定（2026-11 全量迁移后）：
 * - Compose 组合期文本 → stringResource(R.string.x)
 * - ViewModel / 命令式 Toast / 回调体 → AppLocale.string(R.string.x)
 * - 资源文件按域拆分：values/strings*.xml = 中文，values-en/strings*.xml = 英文
 *
 * 注释豁免规则：整行注释（斜杠斜杠、星号、斜杠星开头）跳过；行内块注释与行尾
 * 斜杠斜杠注释剥离后再判——【新增 UI 文案必须走字符串资源】，
 * 直接写中文字符串字面量会让本测试变红。
 *
 * 协议字面量豁免（exemptions）：少数中文字面量是数据/协议而非文案——状态哨兵
 * （== 比较值）、DB 存储值、喂给 LLM 的模板、被反向解析的标签、落库预设名。
 * 这些字面量以「源码中带引号的完整字面量」形式登记，按最长优先做原文剔除。
 * 精确匹配意味着新增 `Text("全部已删除")` 不会被「全部」条目误豁免——
 * 仍会变红，这正是本测试的目的。
 *
 * 剥离策略的已知边界（维护约束）：
 * - 多行块注释的中间行必须以星号开头，否则会被当代码行误报（false positive）；
 * - 本策略不感知字符串字面量边界：若字符串里含「斜杠斜杠且其后跟中文」会被剥掉
 *   漏判（false negative），现行代码无此形态，勿引入。
 */
class AppI18nStaticGuardTest {

    /** 守卫范围文件（相对 app/src/main/java/com/ai/stargglechat）。 */
    private val guardedFiles = listOf(
        // 试点（2026-11-24 上午）
        "MainActivity.kt",
        "ui/aiuser/AIUserScreen.kt",
        "ui/aiuser/AIUserViewModel.kt",
        "ui/aiitem/PersonalItemsScreen.kt",
        "ui/aiitem/AuthDialog.kt",
        "ui/aiitem/MyChatsScreen.kt",
        "ui/common/OfflineBanner.kt",
        "ui/common/FullscreenEditOverlay.kt",
        // aiitem 入口 + 探索区
        "ui/aiitem/AIItemScreen.kt",
        "ui/aiitem/AIItemViewModel.kt",
        "ui/aiitem/RoleExploreScreen.kt",
        "ui/aiitem/RoomExploreScreen.kt",
        "ui/aiitem/StarryBackground.kt",
        "ui/aiitem/Theme.kt",
        // 角色列表
        "ui/ailist/AIListScreen.kt",
        "ui/ailist/AIListViewModel.kt",
        // 单聊
        "ui/chat/ChatScreen.kt",
        "ui/chat/ChatViewModel.kt",
        "ui/chat/ChatUtils.kt",
        "ui/chat/TTSPlayer.kt",
        // 聊天室
        "ui/airoom/AIRoomScreen.kt",
        "ui/airoom/AIRoomItemScreen.kt",
        "ui/airoom/AIRoomItemViewModel.kt",
        "ui/airoom/AIRoomRoleSettingScreen.kt",
        "ui/airoom/AIRoomRoleSettingViewModel.kt",
        "ui/airoom/AIRoomViewModel.kt",
        // 运营商 + 模型管理
        "ui/company/AICompanyScreen.kt",
        "ui/company/AICompanyViewModel.kt",
        "ui/company/CompanyPresets.kt",
        "ui/modelmanage/AIModelManageScreen.kt",
        "ui/modelmanage/AIModelManageViewModel.kt",
        // 备份 / 关于 / WebView / 工具
        "ui/backup/BackupRestoreScreen.kt",
        "ui/backup/BackupRestoreViewModel.kt",
        "ui/about/AboutScreen.kt",
        "ui/webview/WebViewFragment.kt",
        "ui/util/ImagePathResolver.kt",
        "ui/util/ContextExt.kt"
    )

    /**
     * 协议字面量豁免登记表：文件 → 源码中带引号的完整字面量（原文剔除）。
     * 只许登记数据/协议值，禁止拿它豁免 UI 文案；新增条目须注明原因。
     */
    private val exemptions: Map<String, List<String>> = mapOf(
        // 标签哨兵（与 DB tag_list 比较）+ 默认 systemSettings 模板（喂 LLM）
        "ui/aiitem/AIItemViewModel.kt" to listOf(
            "\"全部\"",
            "\"沉浸式角色扮演，你是{{char}}，用户是{{user}}。\""
        ),
        // 角色筛选预设：显示与搜索参数双用（入 DB 查询）
        "ui/aiitem/RoleExploreScreen.kt" to listOf(
            "\"男性\"", "\"女性\"", "\"可爱\"", "\"成熟\"", "\"冷酷\"", "\"病娇\""
        ),
        // 冒险标签预设：显示与 DB 过滤真值双用
        "ui/aiitem/RoomExploreScreen.kt" to listOf(
            "\"全部\"", "\"都市\"", "\"言情\"", "\"科幻\"", "\"奇幻\"", "\"玄幻\"",
            "\"仙侠\"", "\"末世\"", "\"游戏\"", "\"其他\""
        ),
        // roleSex 数据值（DB 存储，存量数据兼容）
        "ui/ailist/AIListScreen.kt" to listOf(
            "\"男\"", "\"女\"", "\"保密\""
        ),
        // 落库的失败/停止标记（ChatStreamService.markDialogueAsFailed 协议）+ 数据清洗模式
        "ui/chat/ChatViewModel.kt" to listOf(
            "\"（已停止生成）\"", "\"发送失败\"", "\"我：\"", "\"我:\""
        ),
        // 事件日志分组标签：展示与 parseEventSections 反向解析 DB 正文双用
        "ui/airoom/AIRoomScreen.kt" to listOf(
            "\"🤝 NPC交互\"", "\"⚡ 事件\"", "\"📍 位置变化\"", "\"🎒 物品变动\"", "\"💡 信息揭示\""
        ),
        // 房间标签预设：选中后 joinToString 原文落库
        "ui/airoom/AIRoomItemScreen.kt" to listOf(
            "\"都市\"", "\"言情\"", "\"科幻\"", "\"奇幻\"", "\"玄幻\"",
            "\"仙侠\"", "\"末世\"", "\"游戏\"", "\"其他\""
        ),
        // roleStatus 值域（LLM 对账 prompt 契约）、任务类型匹配、快照行 key、点名模板
        "ui/airoom/AIRoomViewModel.kt" to listOf(
            "\"请以\${roleName ?: \"角色\"}的身份进行发言。\"",
            "\"角色\"", "\"健康\"", "\"异能\"", "\"科幻\"", "\"奇幻\"", "\"玄幻\"",
            "\"仙侠\"", "\"末世\"", "\"游戏\"", "\"事件日志\"", "\"财富描述\"", "\"货币\"",
            "\"死亡\"", "\"重伤\"", "\"濒死\"", "\"轻伤\""
        ),
        // 导出文件名兜底：迁走会使导出文件名随 locale 变化
        "ui/backup/BackupRestoreViewModel.kt" to listOf(
            "\"未命名作品\""
        ),
        // 显示层匹配 ViewModel 侧 DB 兜底哨兵（文件名真源，显示侧走 backup_unnamed_work）
        "ui/backup/BackupRestoreScreen.kt" to listOf(
            "\"未命名作品\""
        ),
        // 预设名经 saveCompany 落库 + filter 字面比较（本地化会分叉 DB 值）
        "ui/company/CompanyPresets.kt" to listOf(
            "\"Gemini (OpenAI 兼容)\"", "\"通义千问 DashScope\"", "\"智谱 GLM\"",
            "\"硅基流动\"", "\"本地 Ollama\""
        )
    )

    /** 汉字区间（一-鿿）。 */
    private val cjkRegex = Regex("[\\u4e00-\\u9fff]")

    /** 行内块注释：斜杠星 ... 星斜杠（单行内）。 */
    private val inlineBlockComment = Regex("/\\*.*?\\*/")

    @Test
    fun `guarded files contain no hardcoded chinese outside comments`() {
        val root = projectRoot()
        val violations = mutableListOf<String>()

        guardedFiles.forEach { relative ->
            val file = File(root, "app/src/main/java/com/ai/stargglechat/$relative")
            assertTrue("missing file: ${file.path}", file.exists())
            // 豁免字面量按长度降序剔除，保证含嵌套引号的模板先于其中的短哨兵处理
            val exemptTokens = (exemptions[relative] ?: emptyList()).sortedByDescending { it.length }

            file.readLines().forEachIndexed { index, raw ->
                var line = raw.trim()
                if (line.isEmpty()) return@forEachIndexed
                // 整行注释（KDoc 主体行以星号开头）
                if (line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) return@forEachIndexed
                // 行内块注释与行尾斜杠斜杠注释剥离后再判
                line = inlineBlockComment.replace(line, "")
                line = line.substringBefore("//")
                // 协议字面量豁免：剔除登记表中带引号的原文
                exemptTokens.forEach { line = line.replace(it, "") }
                if (cjkRegex.containsMatchIn(line)) {
                    violations += "$relative:${index + 1} hardcoded chinese: ${line.take(60)}"
                }
            }
        }

        assertTrue(
            "i18n leftovers (extract to strings.xml or register protocol literal in exemptions):\n${violations.joinToString("\n")}",
            violations.isEmpty()
        )
    }

    /** 每个 values/strings*.xml 必须有同名英文文件且 key 集合一致，防止漏译回落中文。 */
    @Test
    fun `every strings resource file has matching key set in values-en`() {
        val resDir = File(projectRoot(), "app/src/main/res")
        val zhDir = File(resDir, "values")
        val enDir = File(resDir, "values-en")
        assertTrue("missing dir: ${zhDir.path}", zhDir.isDirectory)
        assertTrue("missing dir: ${enDir.path}", enDir.isDirectory)

        val keyRegex = Regex("<string name=\"([^\"]+)\"")
        val zhFiles = zhDir.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }
            ?.sortedBy { it.name } ?: emptyList()
        assertTrue("no strings files found under values/", zhFiles.isNotEmpty())

        val enFiles = enDir.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }
            ?.sortedBy { it.name } ?: emptyList()
        val zhNames = zhFiles.map { it.name }
        val enNames = enFiles.map { it.name }
        assertTrue(
            "values-en file set mismatch: onlyInZh=${zhNames - enNames} onlyInEn=${enNames - zhNames}",
            zhNames == enNames
        )

        val problems = mutableListOf<String>()
        zhFiles.forEach { zh ->
            val en = File(enDir, zh.name)
            val zhKeys = keyRegex.findAll(zh.readText()).map { it.groupValues[1] }.toSet()
            val enKeys = keyRegex.findAll(en.readText()).map { it.groupValues[1] }.toSet()
            val missingInEn = zhKeys - enKeys
            val missingInZh = enKeys - zhKeys
            if (missingInEn.isNotEmpty() || missingInZh.isNotEmpty()) {
                problems += "${zh.name}: missingInEn=$missingInEn missingInZh=$missingInZh"
            }
        }
        assertTrue("key mismatch:\n${problems.joinToString("\n")}", problems.isEmpty())
    }

    /** 同目录内 key 不得跨文件或文件内重复（aapt 会在构建期撞车，提前在测试期暴露）。 */
    @Test
    fun `string keys are unique within each resource directory`() {
        val resDir = File(projectRoot(), "app/src/main/res")
        val keyRegex = Regex("<string name=\"([^\"]+)\"")
        val duplicates = mutableListOf<String>()

        // 跨目录（values vs values-en）同名是合法的 locale 成对配置，只查同目录内
        listOf("values", "values-en").forEach { dirName ->
            val seen = mutableMapOf<String, String>()
            File(resDir, dirName)
                .listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }
                ?.sortedBy { it.name }
                ?.forEach { f ->
                    keyRegex.findAll(f.readText()).forEach { m ->
                        val key = m.groupValues[1]
                        val owner = f.name
                        val prev = seen.put(key, owner)
                        if (prev != null) duplicates += "$key declared in $dirName/$prev and $dirName/$owner"
                    }
                }
        }
        assertTrue("duplicate string keys:\n${duplicates.joinToString("\n")}", duplicates.isEmpty())
    }

    private fun projectRoot(): File {
        // Gradle 单测工作目录可能是仓库根目录，也可能是 app/ 模块目录
        val candidates = listOf(File("."), File(".."), File(".").parentFile ?: File("."))
        return candidates.firstOrNull {
            File(it, "app/src/main/java/com/ai/stargglechat").isDirectory
        }?.canonicalFile ?: File(".").canonicalFile
    }
}
