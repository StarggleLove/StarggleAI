package com.ai.stargglechat.data.service

import android.content.Context
import android.util.Log
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 内置预设角色初始化。
 *
 * 当本地 role_card 表为空时，解析 assets/preset/roles.json 写入 6 个基础角色，
 * 并把 assets/preset/avatars 下的头像拷贝到 filesDir/avatars/。
 * 必须拷贝到 filesDir/avatars/：ImagePathResolver 只认 http、绝对路径和
 * filesDir/avatars/<文件名>，assets 里的图片无法被 Coil 直接加载。
 */
class PresetRoleSeeder(
    private val context: Context,
    private val roleCardRepo: RoleCardRepository
) {

    /**
     * 仅在本地没有任何角色时注入预设角色。
     * @return 实际写入的角色数量；无需注入或解析失败返回 0
     */
    suspend fun seedIfEmpty(): Int {
        if (roleCardRepo.countRoles() > 0) return 0
        return withContext(Dispatchers.IO) { seed() }
    }

    private suspend fun seed(): Int {
        val roles = try {
            val json = context.assets.open(ROLES_ASSET).bufferedReader().use { it.readText() }
            JsonParser.parseString(json).asJsonArray
        } catch (e: Exception) {
            Log.e(TAG, "load preset roles failed: $ROLES_ASSET", e)
            return 0
        }
        if (roles.size() == 0) return 0

        val now = System.currentTimeMillis()
        var inserted = 0
        for (i in 0 until roles.size()) {
            val obj = roles[i].asJsonObject
            val roleId = obj.str("roleId")
            val headImg = obj.str("roleHeadImg")
            if (roleId.isBlank() || headImg.isBlank()) continue

            copyAvatar(headImg)

            val entity = RoleCardEntity(
                roleId = roleId,
                userId = PRESET_USER_ID,
                roleName = obj.str("roleName"),
                roleSex = obj.str("roleSex"),
                roleAge = obj.str("roleAge"),
                roleHeadImg = headImg,
                roleBackImg = obj.nullableStr("roleBackImg"),
                customContent = obj.nullableStr("customContent"),
                dialogueScene = obj.nullableStr("dialogueScene"),
                openingLine = obj.nullableStr("openingLine"),
                userPerception = obj.nullableStr("userPerception"),
                sceneType = obj.str("sceneType").ifBlank { "public" },
                sceneSummary = obj.nullableStr("sceneSummary"),
                specialContentSupplement = obj.nullableStr("specialContentSupplement"),
                personality = obj.nullableStr("personality"),
                mesExample = obj.nullableStr("mesExample"),
                postHistoryInstructions = obj.nullableStr("postHistoryInstructions"),
                voiceType = obj.nullableStr("voiceType"),
                createdAt = now,
                // 探索页按 updated_at DESC 排序，让 01 排在 06 前面
                updatedAt = now + (roles.size() - i)
            )
            roleCardRepo.createRole(entity)
            inserted++
        }
        Log.i(TAG, "preset roles seeded: $inserted")
        return inserted
    }

    /** 将 assets/preset/avatars/xxx.png 拷贝到 filesDir/avatars/xxx.png */
    private fun copyAvatar(relativePath: String) {
        val avatarsDir = File(context.filesDir, "avatars").also {
            if (!it.exists()) it.mkdirs()
        }
        val dest = File(avatarsDir, File(relativePath).name)
        try {
            context.assets.open("$PRESET_DIR/$relativePath").use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            // 头像缺失不阻断角色写入，列表会回退到默认头像
            Log.w(TAG, "copy preset avatar failed: $relativePath", e)
        }
    }

    private fun JsonObject.str(key: String): String =
        get(key)?.takeIf { !it.isJsonNull }?.asString ?: ""

    private fun JsonObject.nullableStr(key: String): String? =
        str(key).takeIf { it.isNotBlank() }

    companion object {
        private const val TAG = "PresetRoleSeeder"
        private const val PRESET_DIR = "preset"
        private const val ROLES_ASSET = "$PRESET_DIR/roles.json"
        /** 预设角色的固定归属者，不挂在本地用户下，避免出现在「我的角色」 */
        private const val PRESET_USER_ID = "preset"
    }
}
