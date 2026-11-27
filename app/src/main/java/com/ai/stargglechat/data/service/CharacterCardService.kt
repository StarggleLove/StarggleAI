// data/service/CharacterCardService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Base64
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.LorebookEntryEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.util.DataTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * 设置页导入角色卡后的表单数据（只解析，不落库）。
 * [avatarPngBytes] 为首版头像 PNG 字节，保存角色后再上传。
 */
data class ImportedCharacterCard(
    val roleName: String,
    val roleSex: String,
    val roleAge: String,
    val customContent: String,
    val dialogueScene: String,
    val openingLine: String,
    val specialContentSupplement: String,
    val personality: String? = null,
    val mesExample: String? = null,
    val postHistoryInstructions: String? = null,
    val alternateGreetings: List<String> = emptyList(),
    val lorebook: LorebookImportPayload? = null,
    val avatarPngBytes: ByteArray? = null
)

/**
 * 解析出的世界书（不进 RoleCardEntity，由导入流程建书落库）。
 */
data class LorebookImportPayload(
    val name: String?,
    val entries: List<LorebookEntryEntity>
)

/**
 * convertFromCharacterData 的旁路产物：V2/V3 字段中不落在角色卡实体上的部分。
 */
internal data class CardExtras(
    val personality: String? = null,
    val mesExample: String? = null,
    val postHistoryInstructions: String? = null,
    val alternateGreetings: List<String> = emptyList(),
    val lorebook: LorebookImportPayload? = null
)

/**
 * 角色卡服务（对应原 character_card_controller.py 逻辑）
 * 处理角色卡的导入、导出、PNG/JSON 解析等。
 */
class CharacterCardService(
    private val context: Context,
    private val roleCardRepo: RoleCardRepository,
    private val sceneRepo: RoleCardSceneRepository,
    private val lorebookService: LorebookService? = null
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "CharacterCardService"

        /** PNG 文本块可携带角色卡的 keyword 全集 */
        private val CARD_CHUNK_KEYWORDS = setOf("chara", "character", "data", "tavernai", "ccv3")

        /** 角色 JSON 选取优先级：V3 卡（ccv3）优先，ST 导出同时写 chara + ccv3 */
        private val CARD_CHUNK_PRIORITY = listOf("ccv3", "chara", "character", "data", "tavernai")
    }

    /** 默认头像保存目录 */
    private val avatarsDir: File by lazy {
        File(context.filesDir, "avatars").also { if (!it.exists()) it.mkdirs() }
    }

    // ==================== 导入角色卡（PNG） ====================
    /**
     * 从PNG字节数组导入角色卡
     * @param pngBytes PNG文件内容
     * @param userId 加密的用户ID
     * @return 包含角色ID、名称等信息的Map
     */
    suspend fun importFromPng(pngBytes: ByteArray, userId: String): Result<Map<String, Any?>> {
        if (userId.isBlank()) {
            return Result.failure(IllegalArgumentException("用户ID无效"))
        }

        return withContext(Dispatchers.IO) {
            try {
                val (characterJson, avatarBitmap) = parsePngCard(pngBytes)
                    ?: return@withContext Result.failure(IllegalArgumentException("无法从PNG中提取角色数据"))

                val parsed = convertFromCharacterData(characterJson, userId)
                var roleCard = parsed.first
                val extras = parsed.second
                if (roleCard.roleName.isBlank()) {
                    return@withContext Result.failure(IllegalArgumentException("角色名称为空"))
                }

                // 处理角色ID冲突
                val existing = roleCardRepo.getByRoleId(roleCard.roleId)
                if (existing != null) {
                    roleCard = roleCard.copy(roleId = snowflakeIdGenerator.nextIdString())
                }

                // 保存头像
                val headImgPath = if (avatarBitmap != null) {
                    saveAvatarBitmap(avatarBitmap, roleCard.roleId)
                } else {
                    "avatars/default.png"
                }
                roleCard = roleCard.copy(roleHeadImg = headImgPath)

                // 保存角色
                roleCardRepo.createRole(roleCard)

                // 创建默认场景（备选开场白随场景落库）
                val scene = sceneRepo.createSceneFromRole(
                    userId = userId,
                    roleId = roleCard.roleId,
                    dialogueScene = roleCard.dialogueScene,
                    openingLine = roleCard.openingLine,
                    alternateGreetings = extras.alternateGreetings
                        .takeIf { it.isNotEmpty() }
                        ?.let { JSONArray(it).toString() },
                    userPerception = roleCard.userPerception,
                    sceneType = roleCard.sceneType,
                    specialContentSupplement = roleCard.specialContentSupplement,
                    roleBackImg = null
                )

                // 世界书：角色落库（roleId 已定型）后建书；失败不阻断角色导入
                extras.lorebook?.let { payload ->
                    try {
                        lorebookService?.createBookForRole(userId, roleCard.roleId, payload.name, payload.entries)
                    } catch (e: Exception) {
                        AppLogger.e(TAG, "导入世界书失败", e)
                    }
                }

                val resultMap = mapOf(
                    "success" to true,
                    "message" to "角色卡导入成功",
                    "role_id" to roleCard.roleId,
                    "scene_id" to scene.sceneId,
                    "role_name" to roleCard.roleName
                )

                Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
            } catch (e: Exception) {
                AppLogger.e(TAG, "从PNG导入角色卡失败", e)
                Result.failure(e)
            }
        }
    }


    // ==================== 导入角色卡（JSON） ====================
    /**
     * 从JSON字符串导入角色卡
     * @param jsonString 角色数据JSON
     * @param encryptedUserId 加密的用户ID
     */
    suspend fun importFromJson(jsonString: String, userId: String): Result<Map<String, Any?>> {
        if (userId.isBlank()) {
            return Result.failure(IllegalArgumentException("用户ID无效"))
        }

        return withContext(Dispatchers.IO) {
            try {
                val characterData = JSONObject(jsonString)
                val avatarBitmap = extractAvatarFromJson(characterData)?.let { decodeBase64Image(it) }

                val parsed = convertFromCharacterData(characterData, userId)
                var roleCard = parsed.first
                val extras = parsed.second
                if (roleCard.roleName.isBlank()) {
                    return@withContext Result.failure(IllegalArgumentException("角色名称为空"))
                }

                // 处理角色ID冲突
                val existing = roleCardRepo.getByRoleId(roleCard.roleId)
                if (existing != null) {
                    roleCard = roleCard.copy(roleId = snowflakeIdGenerator.nextIdString())
                }

                // 保存头像
                val headImgPath = if (avatarBitmap != null) {
                    saveAvatarBitmap(avatarBitmap, roleCard.roleId)
                } else {
                    "avatars/default.png"
                }
                roleCard = roleCard.copy(roleHeadImg = headImgPath)

                // 保存角色
                roleCardRepo.createRole(roleCard)

                // 创建默认场景（备选开场白随场景落库）
                val scene = sceneRepo.createSceneFromRole(
                    userId = userId,
                    roleId = roleCard.roleId,
                    dialogueScene = roleCard.dialogueScene,
                    openingLine = roleCard.openingLine,
                    alternateGreetings = extras.alternateGreetings
                        .takeIf { it.isNotEmpty() }
                        ?.let { JSONArray(it).toString() },
                    userPerception = roleCard.userPerception,
                    sceneType = roleCard.sceneType,
                    specialContentSupplement = roleCard.specialContentSupplement,
                    roleBackImg = null
                )

                // 世界书：角色落库（roleId 已定型）后建书；失败不阻断角色导入
                extras.lorebook?.let { payload ->
                    try {
                        lorebookService?.createBookForRole(userId, roleCard.roleId, payload.name, payload.entries)
                    } catch (e: Exception) {
                        AppLogger.e(TAG, "导入世界书失败", e)
                    }
                }

                val resultMap = mapOf(
                    "success" to true,
                    "message" to "角色卡导入成功",
                    "role_id" to roleCard.roleId,
                    "scene_id" to scene.sceneId,
                    "role_name" to roleCard.roleName
                )

                Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
            } catch (e: Exception) {
                AppLogger.e(TAG, "从JSON导入角色卡失败", e)
                Result.failure(e)
            }
        }
    }


    // ==================== 解析角色卡（不落库） ====================
    /**
     * 从本地文件字节解析角色卡，只返回表单数据，不写数据库。
     * 支持 PNG 角色卡（tEXt/zTXt/Base64/暴力搜索）与 JSON 角色卡（V2 / Tavern 格式）。
     */
    suspend fun parseCharacterCard(
        bytes: ByteArray,
        fileName: String? = null
    ): Result<ImportedCharacterCard> = withContext(Dispatchers.IO) {
        try {
            if (bytes.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("文件内容为空"))
            }
            val isPng = bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()

            val characterJson: JSONObject
            val avatarBitmap: Bitmap?
            if (isPng) {
                val parsed = parsePngCard(bytes)
                    ?: return@withContext Result.failure(IllegalArgumentException("无法从 PNG 中提取角色数据"))
                characterJson = parsed.first
                avatarBitmap = parsed.second
            } else {
                val text = String(bytes, Charsets.UTF_8)
                val start = text.indexOf('{')
                val end = text.lastIndexOf('}')
                if (start < 0 || end <= start) {
                    return@withContext Result.failure(IllegalArgumentException("文件内容不是有效的角色卡数据"))
                }
                characterJson = JSONObject(text.substring(start, end + 1))
                val base64Avatar = extractAvatarFromJson(characterJson)
                avatarBitmap = base64Avatar?.let { decodeBase64Image(it) }
            }

            val parsed = convertFromCharacterData(characterJson, "")
            val entity = parsed.first
            val extras = parsed.second
            if (entity.roleName.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("角色名称为空"))
            }
            val avatarBytes = avatarBitmap?.let { bitmap ->
                ByteArrayOutputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                }
            }
            Result.success(
                ImportedCharacterCard(
                    roleName = entity.roleName,
                    roleSex = entity.roleSex,
                    roleAge = entity.roleAge,
                    customContent = entity.customContent.orEmpty(),
                    dialogueScene = entity.dialogueScene.orEmpty(),
                    openingLine = entity.openingLine.orEmpty(),
                    specialContentSupplement = entity.specialContentSupplement.orEmpty(),
                    personality = extras.personality,
                    mesExample = extras.mesExample,
                    postHistoryInstructions = extras.postHistoryInstructions,
                    alternateGreetings = extras.alternateGreetings,
                    lorebook = extras.lorebook,
                    avatarPngBytes = avatarBytes
                )
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "解析角色卡失败: fileName=$fileName", e)
            Result.failure(e)
        }
    }

    // ==================== 生成角色卡PNG ====================
    /**
     * 生成角色卡PNG文件，返回字节数组
     * @param roleId 角色ID
     * @param userId 明文用户ID（用于权限验证）
     */
    suspend fun generatePng(roleId: String, userId: String, sceneId: String): Result<ByteArray> {
        return withContext(Dispatchers.IO) {
            try {
                val role = roleCardRepo.getByRoleId(roleId)
                    ?: return@withContext Result.failure(NoSuchElementException("角色不存在"))
                if (role.userId != userId) {
                    return@withContext Result.failure(SecurityException("无权操作该角色"))
                }

                // 查询场景数据
                val scene = sceneRepo.getSceneById(sceneId)
                    ?: return@withContext Result.failure(NoSuchElementException("场景不存在"))
                if (scene.roleId != roleId) {
                    return@withContext Result.failure(IllegalArgumentException("场景不属于该角色"))
                }

                val avatarBitmap = loadAvatarBitmap(role.roleHeadImg ?: "")
                val lorebookEntries = try {
                    lorebookService?.getEntriesForExport(roleId, userId) ?: emptyList()
                } catch (e: Exception) {
                    AppLogger.e(TAG, "查询世界书条目失败，导出将不含世界书", e)
                    emptyList()
                }
                val characterData = convertToCharacterData(role, scene, lorebookEntries)
                val characterJson = characterData.toString()
                val pngBytes = generatePngWithCharacterData(avatarBitmap, characterJson)
                Result.success(pngBytes)
            } catch (e: Exception) {
                AppLogger.e(TAG, "生成角色卡PNG失败", e)
                Result.failure(e)
            }
        }
    }

    // ==================== PNG 解析辅助方法 ====================
    /**
     * 解析PNG文件，提取角色JSON和头像
     * @return Pair<JSONObject, Bitmap?>? 角色数据与头像，失败返回null
     */
    private fun parsePngCard(pngBytes: ByteArray): Pair<JSONObject, Bitmap?>? {
        return try {
            val bitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
            val characterJson = extractCharacterCardFromPng(pngBytes)
            if (characterJson != null) {
                Pair(characterJson, bitmap)
            } else {
                AppLogger.e(TAG, "从PNG中未提取到角色数据")
                null
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "解析PNG角色卡失败", e)
            null
        }
    }

    /**
     * 从PNG字节中提取角色卡JSON数据
     */
    private fun extractCharacterCardFromPng(pngBytes: ByteArray): JSONObject? {
        // 方法1：标准tEXt/zTXt块解析（ccv3 优先，兼容 ST 双 chunk 导出）
        val textChunkContent = resolveCardJson(extractAllTextChunks(pngBytes))
        if (textChunkContent != null) {
            return try { JSONObject(textChunkContent) } catch (e: Exception) {
                AppLogger.e(TAG, "解析tEXt块JSON失败", e)
                null
            }
        }

        // 方法2：查找Base64并解码
        val base64Decoded = findAndDecodeBase64Robustly(pngBytes)
        if (base64Decoded != null) {
            return try { JSONObject(base64Decoded) } catch (e: Exception) {
                AppLogger.e(TAG, "解析Base64解码后JSON失败", e)
                null
            }
        }

        // 方法3：暴力搜索JSON
        val bruteJson = bruteForceFindJsonInBytes(pngBytes)
        return if (bruteJson != null) {
            try { JSONObject(bruteJson) } catch (e: Exception) {
                AppLogger.e(TAG, "解析暴力提取JSON失败", e)
                null
            }
        } else {
            AppLogger.e(TAG, "所有提取方法均失败，无法获取角色数据")
            null
        }
    }

    /** 收集 PNG 中全部携带角色卡的文本块：keyword(lowercase) -> 解码后内容 */
    private fun extractAllTextChunks(pngBytes: ByteArray): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var pos = 8
        while (pos + 12 <= pngBytes.size) {
            val chunkLen = byteArrayToInt(pngBytes, pos)
            val chunkType = String(pngBytes, pos + 4, 4, Charsets.US_ASCII)
            val dataStart = pos + 8
            val dataEnd = dataStart + chunkLen
            if (dataEnd > pngBytes.size) break

            if (chunkType == "tEXt" || chunkType == "zTXt") {
                val nullPos = findByte(pngBytes, 0.toByte(), dataStart, dataEnd)
                if (nullPos != -1) {
                    val keyword = String(pngBytes, dataStart, nullPos - dataStart, Charsets.ISO_8859_1).lowercase()
                    if (keyword in CARD_CHUNK_KEYWORDS) {
                        val content = decodeChunkContent(pngBytes, chunkType, nullPos + 1, dataEnd, chunkLen)
                        if (content != null && !result.containsKey(keyword)) {
                            result[keyword] = content
                        }
                    }
                }
            }
            if (chunkType == "IEND") break
            pos = dataEnd + 4 // CRC
        }
        return result
    }

    private fun decodeChunkContent(
        pngBytes: ByteArray,
        chunkType: String,
        contentStart: Int,
        dataEnd: Int,
        chunkLen: Int
    ): String? {
        return try {
            if (chunkType == "zTXt") {
                // zTXt：null 分隔符 + 压缩方法字节之后为压缩数据；解压结果可能远大于块长
                val compressedData = pngBytes.copyOfRange(contentStart + 1, dataEnd)
                val inflater = Inflater()
                inflater.setInput(compressedData)
                val output = ByteArray(maxOf(chunkLen * 4, 65536))
                val resultLen = inflater.inflate(output)
                inflater.end()
                String(output, 0, resultLen, Charsets.UTF_8)
            } else {
                val content = String(pngBytes.copyOfRange(contentStart, dataEnd), Charsets.ISO_8859_1)
                // 尝试Base64解码
                if (content.startsWith("eyJ")) {
                    try {
                        String(Base64.decode(content, Base64.DEFAULT), Charsets.UTF_8)
                    } catch (e: Exception) {
                        AppLogger.e(TAG, "tEXt块Base64解码失败", e)
                        content
                    }
                } else {
                    content
                }
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "PNG文本块解码失败", e)
            null
        }
    }

    /**
     * 按优先级选取角色卡 JSON：ccv3(V3) > chara > character > data > tavernai。
     * 纯逻辑（internal），供单测验证 V3 优先语义。
     */
    internal fun resolveCardJson(chunks: Map<String, String>): String? {
        for (keyword in CARD_CHUNK_PRIORITY) {
            val content = chunks[keyword]?.trim() ?: continue
            if (content.startsWith("{")) return content
        }
        return null
    }

    private fun findByte(array: ByteArray, target: Byte, start: Int, end: Int): Int {
        for (i in start until minOf(end, array.size)) {
            if (array[i] == target) return i
        }
        return -1
    }

    private fun findAndDecodeBase64Robustly(pngBytes: ByteArray): String? {
        val text = String(pngBytes, Charsets.ISO_8859_1)
        val regex = Regex("[A-Za-z0-9+/=\\n\\r]{50,}")
        regex.findAll(text).forEach { match ->
            val clean = match.value.replace(Regex("[^A-Za-z0-9+/=]"), "")
            if (clean.length % 4 == 0) {
                try {
                    val decoded = Base64.decode(clean, Base64.DEFAULT)
                    val decodedStr = String(decoded, Charsets.UTF_8)
                    if (decodedStr.trim().startsWith("{") && decodedStr.contains("\"name\"")) {
                        return decodedStr
                    }
                } catch (e: Exception) {
                    AppLogger.e(TAG, "Base64解码失败", e)
                }
            }
        }
        return null
    }

    private fun bruteForceFindJsonInBytes(pngBytes: ByteArray): String? {
        val markers = listOf("{\"name\"", "{\"data\"", "{\"spec\"", "{\"char")
        for (marker in markers) {
            val markerBytes = marker.toByteArray()
            var pos = indexOfByteArray(pngBytes, markerBytes)
            if (pos == -1) continue
            var braceCount = 0
            var inString = false
            var escaped = false
            for (i in pos until pngBytes.size.coerceAtMost(pos + 50000)) {
                val byte = pngBytes[i]
                if (escaped) { escaped = false; continue }
                if (byte == '\\'.code.toByte()) { escaped = true; continue }
                if (byte == '"'.code.toByte()) { inString = !inString; continue }
                if (!inString) {
                    when (byte) {
                        '{'.code.toByte() -> braceCount++
                        '}'.code.toByte() -> {
                            braceCount--
                            if (braceCount == 0) {
                                val candidateBytes = pngBytes.copyOfRange(pos, i + 1)
                                return String(candidateBytes, Charsets.UTF_8)
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    private fun indexOfByteArray(source: ByteArray, target: ByteArray, startIndex: Int = 0): Int {
        if (target.isEmpty()) return 0
        outer@ for (i in startIndex..source.size - target.size) {
            for (j in target.indices) {
                if (source[i + j] != target[j]) continue@outer
            }
            return i
        }
        return -1
    }

    // ==================== 数据转换辅助 ====================
    /**
     * 从CharacterData（JSONObject）转换为 RoleCardEntity + 旁路字段（V2/V3 扩展）。
     * personality / mes_example / post_history_instructions 落角色卡实体；
     * character_book / alternate_greetings 不进实体，由导入流程分别建书/落场景。
     * character_book 两级回退：data 内 → 根节点（兼容 V1 平铺卡）。
     */
    internal fun convertFromCharacterData(
        characterData: JSONObject,
        userId: String
    ): Pair<RoleCardEntity, CardExtras> {
        val data = characterData.optJSONObject("data") ?: characterData

        val roleName = data.optString("name").ifBlank { characterData.optString("name", "未命名角色") }
        val customContent = data.optString("description").ifBlank { characterData.optString("description", "") }
        val dialogueScene = data.optString("scenario").ifBlank { characterData.optString("scenario", "") }
        val openingLine = data.optString("first_mes").ifBlank { characterData.optString("first_mes", "") }
        val userPerception = data.optString("system_prompt").ifBlank { characterData.optString("system_prompt", "") }
        val specialContent = data.optString("creator_notes").ifBlank { characterData.optString("creator_notes", "") }

        // V2/V3 补全字段
        val personality = data.optString("personality").ifBlank { characterData.optString("personality", "") }
        val mesExample = data.optString("mes_example").ifBlank { characterData.optString("mes_example", "") }
        val postHistory = data.optString("post_history_instructions")
            .ifBlank { characterData.optString("post_history_instructions", "") }
        val alternateGreetings = optStringArray(data, "alternate_greetings")
            ?: optStringArray(characterData, "alternate_greetings")
            ?: emptyList()
        val bookJson = data.optJSONObject("character_book")
            ?: characterData.optJSONObject("character_book")
        val lorebook = bookJson?.let { parseCharacterBook(it) }

        val extensions = data.optJSONObject("extensions") ?: characterData.optJSONObject("extensions")
        val metadata = extensions?.optJSONObject("role_metadata")
        var roleSex = metadata?.optString("role_sex") ?: ""
        var roleAge = metadata?.optString("role_age") ?: ""
        if (roleSex.isBlank()) {
            roleSex = data.optString("gender", "")
        }
        if (roleAge.isBlank()) {
            roleAge = data.optString("age", "")
        }
        if (roleSex.isBlank()) roleSex = "保密"
        if (roleAge.isBlank()) roleAge = "25"

        val sceneType = metadata?.optString("scene_type", "private") ?: "private"

        val entity = RoleCardEntity(
            roleId = snowflakeIdGenerator.nextIdString(),
            userId = userId,
            roleName = roleName,
            roleSex = roleSex,
            roleAge = roleAge,
            roleHeadImg = "",   // 初始为空，后续在导入流程中通过 copy 设置正确值
            customContent = customContent,
            dialogueScene = dialogueScene,
            openingLine = openingLine,
            userPerception = userPerception,
            sceneType = sceneType,
            specialContentSupplement = specialContent,
            personality = personality.takeIf { it.isNotBlank() },
            mesExample = mesExample.takeIf { it.isNotBlank() },
            postHistoryInstructions = postHistory.takeIf { it.isNotBlank() },
            voiceType = null
        )
        return entity to CardExtras(
            personality = entity.personality,
            mesExample = entity.mesExample,
            postHistoryInstructions = entity.postHistoryInstructions,
            alternateGreetings = alternateGreetings,
            lorebook = lorebook
        )
    }

    /** 读取字符串数组字段（缺失返回 null） */
    private fun optStringArray(obj: JSONObject, key: String): List<String>? {
        val arr = obj.optJSONArray(key) ?: return null
        return (0 until arr.length()).mapNotNull { i -> arr.opt(i) as? String }
    }

    /** 布尔宽松解析：兼容 Boolean / "true" / 1（ST 各导出器的写法差异） */
    private fun optLooseBoolean(obj: JSONObject, key: String, default: Boolean): Boolean {
        return when (val value = obj.opt(key)) {
            is Boolean -> value
            is String -> value.equals("true", ignoreCase = true) || value == "1"
            is Int -> value != 0
            is Long -> value != 0L
            else -> default
        }
    }

    /** keys 字段兼容数组与逗号分隔字符串 */
    private fun optStringList(obj: JSONObject, key: String): List<String> {
        return when (val value = obj.opt(key)) {
            is JSONArray -> (0 until value.length()).mapNotNull { i -> value.opt(i) as? String }
                .map { it.trim() }.filter { it.isNotEmpty() }
            is String -> value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }
    }

    /**
     * 解析 ST character_book：entries 同时兼容对象 {"0":{...}} 与数组两种形态
     * （ST 导出为对象形态，社区部分工具为数组形态）。
     */
    internal fun parseCharacterBook(book: JSONObject): LorebookImportPayload {
        val entriesJson = book.opt("entries")
        val rawItems: List<Any?> = when (entriesJson) {
            is JSONObject -> {
                val names = mutableListOf<String>()
                entriesJson.keys().forEach { names.add(it) }
                names.map { entriesJson.opt(it) }
            }
            is JSONArray -> (0 until entriesJson.length()).map { entriesJson.opt(it) }
            else -> emptyList()
        }
        val entries = rawItems.mapNotNull { it as? JSONObject }.map { parseBookEntry(it) }
        return LorebookImportPayload(
            name = book.optString("name").takeIf { it.isNotBlank() },
            entries = entries
        )
    }

    private fun parseBookEntry(obj: JSONObject): LorebookEntryEntity {
        val position = obj.optString("position", "before_char")
        return LorebookEntryEntity(
            entryId = "",   // 落库时由仓库补雪花 ID
            lorebookId = "",
            userId = "",
            keys = optStringList(obj, "keys").joinToString(","),
            secondaryKeys = optStringList(obj, "secondary_keys").joinToString(",").takeIf { it.isNotEmpty() },
            content = obj.optString("content"),
            enabled = optLooseBoolean(obj, "enabled", default = true),
            insertionOrder = obj.optInt("insertion_order", 100),
            priority = obj.optInt("priority", 10),
            constant = optLooseBoolean(obj, "constant", default = false),
            selective = optLooseBoolean(obj, "selective", default = false),
            caseSensitive = optLooseBoolean(obj, "case_sensitive", default = false),
            position = if (position == "before_char" || position == "after_char") position else "before_char",
            comment = obj.optString("comment").takeIf { it.isNotBlank() }
                ?: obj.optString("name").takeIf { it.isNotBlank() }
        )
    }

    /**
     * 导出为规范嵌套 V2 结构（root{spec, spec_version, data{...}}），
     * 全字段写真实值，配合 convertFromCharacterData 构成无损往返。
     */
    internal fun convertToCharacterData(
        role: RoleCardEntity,
        scene: RoleCardSceneEntity,
        lorebookEntries: List<LorebookEntryEntity> = emptyList()
    ): JSONObject {
        val data = JSONObject()
        data.put("name", role.roleName)
        data.put("description", role.customContent ?: "")
        data.put("personality", role.personality ?: "")
        // 场景覆盖的字段
        data.put("scenario", scene.dialogueScene ?: role.dialogueScene ?: "")
        data.put("first_mes", scene.openingLine ?: role.openingLine ?: "")
        data.put("creator_notes", scene.specialContentSupplement ?: role.specialContentSupplement ?: "")
        data.put("system_prompt", scene.userPerception ?: role.userPerception ?: "")
        data.put("post_history_instructions", role.postHistoryInstructions ?: "")
        data.put("mes_example", role.mesExample ?: "")
        data.put("creator", role.userId)
        data.put("character_version", "v2")
        data.put("alternate_greetings", JSONArray().apply {
            parseGreetings(scene.alternateGreetings).forEach { put(it) }
        })
        data.put("tags", JSONArray().apply {
            put(role.roleSex)
            put("age:${role.roleAge}")
            put(role.sceneType)
        })
        data.put("character_book", buildCharacterBookJson(role, lorebookEntries))
        data.put("extensions", JSONObject().apply {
            put("role_metadata", JSONObject().apply {
                put("role_id", role.roleId)
                put("role_sex", role.roleSex)
                put("role_age", role.roleAge)
                put("scene_type", role.sceneType)
            })
        })
        val root = JSONObject()
        root.put("spec", "chara_card_v2")
        root.put("spec_version", "2.0")
        root.put("data", data)
        return root
    }

    /** 场景表存的 JSON 数组字符串 → 字符串列表（脏数据静默降级为空） */
    private fun parseGreetings(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.opt(i) as? String }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 重建 V2 character_book（entries 对象形态，ST 可直接读取） */
    private fun buildCharacterBookJson(
        role: RoleCardEntity,
        entries: List<LorebookEntryEntity>
    ): JSONObject {
        val book = JSONObject()
        book.put("name", "${role.roleName}的世界书")
        book.put("description", "")
        book.put("scan_depth", 10)
        book.put("token_budget", LorebookMatcher.DEFAULT_CHAR_BUDGET)
        book.put("recursive_scanning", false)
        val entriesObj = JSONObject()
        entries.forEachIndexed { index, entry ->
            entriesObj.put(index.toString(), JSONObject().apply {
                put("keys", JSONArray().apply {
                    entry.keys.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { put(it) }
                })
                put("secondary_keys", JSONArray().apply {
                    entry.secondaryKeys?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.forEach { put(it) }
                })
                put("content", entry.content)
                put("enabled", entry.enabled)
                put("insertion_order", entry.insertionOrder)
                put("priority", entry.priority)
                put("constant", entry.constant)
                put("selective", entry.selective)
                put("case_sensitive", entry.caseSensitive)
                put("position", entry.position)
                entry.comment?.let { put("comment", it) }
                put("extensions", JSONObject())
            })
        }
        book.put("entries", entriesObj)
        book.put("extensions", JSONObject())
        return book
    }

    // ==================== 头像处理辅助 ====================
    private fun loadAvatarBitmap(imagePath: String): Bitmap {
        return try {
            val file = if (imagePath.startsWith("/")) {
                File(imagePath)
            } else {
                File(avatarsDir, imagePath.removePrefix("avatars/"))
            }
            if (file.exists()) {
                BitmapFactory.decodeFile(file.absolutePath)
            } else {
                AppLogger.w(TAG, "头像文件不存在: $imagePath，使用默认头像")
                createDefaultAvatar()
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "加载头像失败: $imagePath", e)
            createDefaultAvatar()
        }
    }

    private fun createDefaultAvatar(): Bitmap {
        val size = 300
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLUE)
        val paint = Paint().apply {
            color = Color.WHITE
            textSize = 120f
            isAntiAlias = true
        }
        canvas.drawText("AI", 100f, 200f, paint)
        return bitmap
    }

    private fun saveAvatarBitmap(bitmap: Bitmap, roleId: String): String {
        val filename = "${roleId}.png"
        val file = File(avatarsDir, filename)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return "avatars/$filename"
    }

    private fun decodeBase64Image(base64: String): Bitmap? {
        return try {
            val data = if (base64.contains(",")) {
                Base64.decode(base64.substringAfter(","), Base64.DEFAULT)
            } else {
                Base64.decode(base64, Base64.DEFAULT)
            }
            BitmapFactory.decodeByteArray(data, 0, data.size)
        } catch (e: Exception) {
            AppLogger.e(TAG, "解码Base64图片失败", e)
            null
        }
    }

    /** 提取JSON中的头像Base64（简易版） */
    private fun extractAvatarFromJson(root: JSONObject): String? {
        val queue = mutableListOf<Any>(root)
        while (queue.isNotEmpty()) {
            when (val item = queue.removeAt(0)) {
                is JSONObject -> {
                    for (key in item.keys()) {
                        val value = item.get(key)
                        if (value is String && value.startsWith("data:image")) return value
                        queue.add(value)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until item.length()) queue.add(item.get(i))
                }
                else -> {}
            }
        }
        return null
    }

    // ==================== PNG 生成 ====================
    private fun generatePngWithCharacterData(avatar: Bitmap, characterJson: String): ByteArray {
        // 1. 生成原始PNG
        val baos = ByteArrayOutputStream()
        avatar.compress(Bitmap.CompressFormat.PNG, 100, baos)
        val originalPng = baos.toByteArray()

        // 2. 构建tEXt块
        val keyword = "chara"
        val b64 = Base64.encodeToString(characterJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val textData = "$keyword\u0000$b64".toByteArray(Charsets.ISO_8859_1)

        val chunkType = "tEXt".toByteArray()
        val lengthBytes = intToByteArray(textData.size)
        val crc = CRC32()
        crc.update(chunkType)
        crc.update(textData)
        val crcBytes = intToByteArray(crc.value.toInt())

        // 3. 找到IEND块位置
        val iendMarker = "IEND".toByteArray()
        var pos = 8
        var insertPos = -1
        while (pos + 12 <= originalPng.size) {
            val chunkLen = byteArrayToInt(originalPng, pos)
            val type = String(originalPng, pos + 4, 4)
            if (type == "IEND") {
                insertPos = pos  // IEND块的长度字段起始位置
                break
            }
            pos += 12 + chunkLen
        }
        if (insertPos == -1) insertPos = originalPng.size - 12 // 兜底

        // 4. 拼接
        val result = ByteArray(insertPos + lengthBytes.size + chunkType.size + textData.size + crcBytes.size + 12)
        System.arraycopy(originalPng, 0, result, 0, insertPos)
        System.arraycopy(lengthBytes, 0, result, insertPos, 4)
        System.arraycopy(chunkType, 0, result, insertPos + 4, 4)
        System.arraycopy(textData, 0, result, insertPos + 8, textData.size)
        System.arraycopy(crcBytes, 0, result, insertPos + 8 + textData.size, 4)
        System.arraycopy(originalPng, insertPos, result, insertPos + 8 + textData.size + 4, originalPng.size - insertPos)

        return result
    }

    private fun byteArrayToInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun intToByteArray(value: Int): ByteArray {
        return byteArrayOf(
            (value shr 24).toByte(),
            (value shr 16).toByte(),
            (value shr 8).toByte(),
            value.toByte()
        )
    }
}