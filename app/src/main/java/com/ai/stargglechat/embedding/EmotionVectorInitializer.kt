// embedding/EmotionVectorInitializer.kt
package com.ai.stargglechat.embedding

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.EmotionVectorInfoEntity
import com.ai.stargglechat.data.repository.EmotionVectorInfoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 情绪向量初始化服务
 * 检查 emotion_vector_info 表是否为空，若为空则根据预定义模板生成语义向量并批量插入。
 */
class EmotionVectorInitializer(
    private val repository: EmotionVectorInfoRepository,
    private val embeddingService: EmbeddingService
) {

    companion object {
        private const val TAG = "EmotionVectorInit"
    }

    private val idGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    /**
     * 如果数据库中没有情绪向量数据，则根据模板生成并存储
     * @return 是否执行了初始化插入
     */
    suspend fun initIfNeeded(): Boolean = withContext(Dispatchers.IO) {
        // 1. 检查表是否为空
        val existing = repository.getAll()
        if (existing.isNotEmpty()) {
            AppLogger.d(TAG, "情绪向量表已有数据，跳过初始化。共 ${existing.size} 条")
            return@withContext false
        }

        AppLogger.d(TAG, "情绪向量表为空，开始初始化...")

        val templates = EmotionVectorData.templates
        val entities = mutableListOf<EmotionVectorInfoEntity>()
        val now = System.currentTimeMillis()

        for (template in templates) {
            try {
                // 2. 将情绪设定文本转换为语义向量
                val vector = embeddingService.embedDocument(template.emotionSetting)
                val vectorStr = vector.joinToString(",") { String.format("%.8f", it) }

                val entity = EmotionVectorInfoEntity(
                    emotionId = idGenerator.nextIdString(),
                    emotionName = template.emotionName,
                    emotionType = template.emotionType,
                    emotionSetting = template.emotionSetting,
                    emotionVector = vectorStr,
                    createAt = now,
                    updateAt = now
                )
                entities.add(entity)
            } catch (e: Exception) {
                AppLogger.e(TAG, "处理情绪模板失败: ${template.emotionSetting}", e)
            }
        }

        if (entities.isNotEmpty()) {
            // 3. 批量插入（Room 不支持直接 suspend 批量插入，这里循环 insert 或使用 @Insert 的 suspend 变体）
            for (entity in entities) {
                repository.insert(entity)
            }
            AppLogger.d(TAG, "情绪向量初始化完成，共插入 ${entities.size} 条记录")
        } else {
            AppLogger.w(TAG, "情绪向量初始化失败，没有生成任何有效记录")
        }

        return@withContext entities.isNotEmpty()
    }
}