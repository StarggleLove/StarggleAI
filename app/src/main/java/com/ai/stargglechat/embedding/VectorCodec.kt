package com.ai.stargglechat.embedding

/**
 * 语义向量的入库序列化 / 出库反序列化。
 *
 * 格式：逗号分隔的 float 文本，保留 8 位小数（与既有写入方约定一致）。
 * 此前该逻辑以相同表达式内联散布在各服务中，此处收敛为单一实现。
 */
object VectorCodec {

    /** FloatArray → 逗号分隔字符串（保留 8 位小数）*/
    fun encode(vector: FloatArray): String =
        vector.joinToString(",") { String.format("%.8f", it) }

    /**
     * 逗号分隔字符串 → FloatArray。
     * @return 解析失败（空串 / 畸形 / 含非数字）返回 null，调用方按"无向量"跳过
     */
    fun decode(raw: String): FloatArray? = try {
        raw.split(",").map { it.trim().toFloat() }.toFloatArray()
    } catch (e: Exception) {
        null
    }
}
