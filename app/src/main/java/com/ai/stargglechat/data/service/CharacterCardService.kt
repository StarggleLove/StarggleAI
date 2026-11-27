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
    val avatarPngBytes: ByteArray? = null
)

/**
 * 角色卡服务（对应原 character_card_controller.py 逻辑）
 * 处理角色卡的导入、导出、PNG/JSON 解析等。
 */
class CharacterCardService(
    private val context: Context,
    private val roleCardRepo: RoleCardRepository,
    private val sceneRepo: RoleCardSceneRepository
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "CharacterCardService"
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

                var roleCard = convertFromCharacterData(characterJson, userId)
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

                // 创建默认场景
                val scene = sceneRepo.createSceneFromRole(
                    userId = userId,
                    roleId = roleCard.roleId,
                    dialogueScene = roleCard.dialogueScene,
                    openingLine = roleCard.openingLine,
                    userPerception = roleCard.userPerception,
                    sceneType = roleCard.sceneType,
                    specialContentSupplement = roleCard.specialContentSupplement,
                    roleBackImg = null
                )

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

                var roleCard = convertFromCharacterData(characterData, userId)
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

                // 创建默认场景
                val scene = sceneRepo.createSceneFromRole(
                    userId = userId,
                    roleId = roleCard.roleId,
                    dialogueScene = roleCard.dialogueScene,
                    openingLine = roleCard.openingLine,
                    userPerception = roleCard.userPerception,
                    sceneType = roleCard.sceneType,
                    specialContentSupplement = roleCard.specialContentSupplement,
                    roleBackImg = null
                )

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

            val entity = convertFromCharacterData(characterJson, "")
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
                val characterData = convertToCharacterData(role, scene)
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
        // 方法1：标准tEXt/zTXt块解析
        val textChunkContent = extractStandardTextChunks(pngBytes)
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

    private fun extractStandardTextChunks(pngBytes: ByteArray): String? {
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
                    val keyword = String(pngBytes, dataStart, nullPos - dataStart, Charsets.ISO_8859_1)
                    if (keyword.lowercase() in listOf("chara", "character", "data", "tavernai")) {
                        if (chunkType == "zTXt") {
                            // 解压缩
                            val compressedData = pngBytes.copyOfRange(nullPos + 2, dataEnd)
                            val inflater = Inflater()
                            inflater.setInput(compressedData)
                            val output = ByteArray(chunkLen)
                            val resultLen = inflater.inflate(output)
                            inflater.end()
                            return String(output, 0, resultLen, Charsets.UTF_8)
                        } else {
                            val contentBytes = pngBytes.copyOfRange(nullPos + 1, dataEnd)
                            val content = String(contentBytes, Charsets.ISO_8859_1)
                            // 尝试Base64解码
                            if (content.startsWith("eyJ")) {
                                try {
                                    val decoded = Base64.decode(content, Base64.DEFAULT)
                                    return String(decoded, Charsets.UTF_8)
                                } catch (e: Exception) {
                                    AppLogger.e(TAG, "tEXt块Base64解码失败", e)
                                }
                            }
                            return content
                        }
                    }
                }
            }
            if (chunkType == "IEND") break
            pos = dataEnd + 4 // CRC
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
     * 从CharacterData（JSONObject）转换为RoleCardEntity
     */
    private fun convertFromCharacterData(characterData: JSONObject, userId: String): RoleCardEntity {
        val data = characterData.optJSONObject("data") ?: characterData

        val roleName = data.optString("name").ifBlank { characterData.optString("name", "未命名角色") }
        val customContent = data.optString("description").ifBlank { characterData.optString("description", "") }
        val dialogueScene = data.optString("scenario").ifBlank { characterData.optString("scenario", "") }
        val openingLine = data.optString("first_mes").ifBlank { characterData.optString("first_mes", "") }
        val userPerception = data.optString("system_prompt").ifBlank { characterData.optString("system_prompt", "") }
        val specialContent = data.optString("creator_notes").ifBlank { characterData.optString("creator_notes", "") }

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

        return RoleCardEntity(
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
            voiceType = null
        )
    }

    private fun convertToCharacterData(role: RoleCardEntity, scene: RoleCardSceneEntity): JSONObject {
        val root = JSONObject()
        root.put("spec", "chara_card_v2")
        root.put("spec_version", "2.0")
        root.put("name", role.roleName)
        root.put("description", role.customContent ?: "")
        root.put("personality", "")
        // 场景覆盖的字段
        root.put("scenario", scene.dialogueScene ?: role.dialogueScene ?: "")
        root.put("first_mes", scene.openingLine ?: role.openingLine ?: "")
        root.put("creator_notes", scene.specialContentSupplement ?: role.specialContentSupplement ?: "")
        root.put("system_prompt", scene.userPerception ?: role.userPerception ?: "")
        root.put("post_history_instructions", "")
        root.put("mes_example", "")
        root.put("creator", role.userId)
        root.put("character_version", "v2")
        root.put("alternate_greetings", JSONArray())
        root.put("tags", JSONArray().apply {
            put(role.roleSex)
            put("age:${role.roleAge}")
            put(role.sceneType)
        })
        val extensions = JSONObject()
        extensions.put("role_metadata", JSONObject().apply {
            put("role_id", role.roleId)
            put("role_sex", role.roleSex)
            put("role_age", role.roleAge)
            put("scene_type", role.sceneType)
        })
        root.put("extensions", extensions)
        // 注意：删除了 root.put("data", root) 这行自引用代码
        return root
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