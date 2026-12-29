// data/util/RoleStateSchema.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.RoleCardEntity
import org.json.JSONObject

/**
 * 角色实时状态（role_live_state.fields_json）的字段表与纯逻辑编解码。
 *
 * 约定：
 * - roleName 是只读锚点（来自角色卡，不参与 LLM patch）；其余字段全部可随剧情改写。
 * - 更新任务只输出「有证据变化」的 patch（白名单键）；空字符串表示显式清空字段。
 * - 值统一 trim + 按字段上限截断；toJson 按固定字段顺序序列化，保证 old/new 比较稳定。
 */
object RoleStateSchema {

    data class FieldSpec(
        val key: String,
        val label: String,
        val maxChars: Int,
        val patchable: Boolean
    )

    const val KEY_ROLE_NAME = "roleName"

    /** 固定字段顺序（toJson / renderForPrompt 均按此顺序） */
    val FIELDS: List<FieldSpec> = listOf(
        FieldSpec(KEY_ROLE_NAME, "角色名", 50, patchable = false),
        FieldSpec("currentName", "现用名/别名", 30, patchable = true),
        FieldSpec("coreProfile", "核心资料", 120, patchable = true),
        FieldSpec("identityTags", "身份标签", 60, patchable = true),
        FieldSpec("temperament", "性情风格", 60, patchable = true),
        FieldSpec("physicalState", "身心状态", 60, patchable = true),
        FieldSpec("inventory", "持有物品", 80, patchable = true),
        FieldSpec("locationAction", "所在位置与动作", 60, patchable = true),
        FieldSpec("impressionOfUser", "对用户印象", 80, patchable = true),
        FieldSpec("relationship", "与用户关系", 60, patchable = true),
        FieldSpec("worriesPlans", "心事及计划", 80, patchable = true),
        FieldSpec("arcSummary", "主线记忆摘要", 100, patchable = true)
    )

    private val specByKey: Map<String, FieldSpec> = FIELDS.associateBy { it.key }

    /** 注入 prompt 的总字符上限（<character_state> 段） */
    const val MAX_INJECT_CHARS = 400

    /** 首轮无状态行时的初值：由角色卡静态字段生成 */
    fun initialFields(roleCard: RoleCardEntity): Map<String, String> = mapOf(
        KEY_ROLE_NAME to roleCard.roleName,
        "coreProfile" to (roleCard.customContent ?: ""),
        "temperament" to (roleCard.personality ?: "")
    ).filterValues { it.isNotBlank() }

    fun isPatchable(key: String): Boolean = specByKey[key]?.patchable == true

    /**
     * 解析 LLM 输出的 JSON patch。
     * 兼容 `{"patch":{...}}` 与扁平对象；白名单外键（含 roleName）丢弃；
     * 只接受字符串值；超长截断；空字符串保留（表示清空字段）；解析失败返回空 map。
     */
    fun parsePatch(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyMap()
        val json = try {
            JSONObject(raw.substring(start, end + 1))
        } catch (_: Exception) {
            return emptyMap()
        }
        val body = json.opt("patch").let { it as? JSONObject } ?: json
        val result = mutableMapOf<String, String>()
        for (key in body.keys()) {
            val spec = specByKey[key] ?: continue
            if (!spec.patchable) continue
            val value = body.opt(key) as? String ?: continue
            result[key] = value.trim().take(spec.maxChars)
        }
        return result
    }

    /** 宽松解析已落库的 fields_json（含 roleName；未知键忽略） */
    fun decode(fieldsJson: String?): Map<String, String> {
        if (fieldsJson.isNullOrBlank()) return emptyMap()
        val json = try {
            JSONObject(fieldsJson)
        } catch (_: Exception) {
            return emptyMap()
        }
        val result = mutableMapOf<String, String>()
        for (spec in FIELDS) {
            val value = json.opt(spec.key) as? String ?: continue
            val trimmed = value.trim()
            if (trimmed.isNotEmpty()) result[spec.key] = trimmed.take(spec.maxChars)
        }
        return result
    }

    /**
     * 不可变合并 patch：白名单外键丢弃；空值表示清空该字段（移出 map）；
     * 非空值 trim + 截断。
     */
    fun applyPatch(current: Map<String, String>, patch: Map<String, String>): Map<String, String> {
        val result = LinkedHashMap(current)
        for ((key, rawValue) in patch) {
            val spec = specByKey[key] ?: continue
            if (!spec.patchable) continue
            val cleaned = rawValue.trim().take(spec.maxChars)
            if (cleaned.isEmpty()) {
                result.remove(key)
            } else {
                result[key] = cleaned
            }
        }
        return result
    }

    /** 按固定字段顺序序列化，跳过空值（保证相同内容得到相同字符串） */
    fun toJson(fields: Map<String, String>): String {
        val json = JSONObject()
        for (spec in FIELDS) {
            val value = fields[spec.key]?.trim()?.take(spec.maxChars)
            if (!value.isNullOrEmpty()) {
                json.put(spec.key, value)
            }
        }
        return json.toString()
    }

    /**
     * 渲染为 prompt 注入文本：中文标签逐行，跳过空字段与 roleName（系统提示已有角色名），
     * 总长超过 MAX_INJECT_CHARS 截断并加省略号；全空返回空串（调用方据此省略整段）。
     */
    fun renderForPrompt(fields: Map<String, String>): String {
        val lines = mutableListOf<String>()
        for (spec in FIELDS) {
            if (spec.key == KEY_ROLE_NAME) continue
            val value = fields[spec.key]?.trim()?.take(spec.maxChars)
            if (!value.isNullOrEmpty()) {
                lines.add("${spec.label}：$value")
            }
        }
        if (lines.isEmpty()) return ""
        val text = lines.joinToString("\n")
        return if (text.length <= MAX_INJECT_CHARS) text else text.take(MAX_INJECT_CHARS) + "…"
    }
}
