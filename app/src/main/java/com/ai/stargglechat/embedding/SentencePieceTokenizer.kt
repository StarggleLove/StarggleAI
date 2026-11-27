package com.ai.stargglechat.embedding

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.io.path.readBytes

/**
 * 纯 Kotlin SentencePiece Unigram 分词器
 *
 * 直接解析 .spm 二进制 protobuf 文件，实现 Viterbi 最优分词。
 * 无 JNI、无外部依赖，完整支持 Android ARM64/ARM32/x86。
 *
 * 替代 ai.djl.sentencepiece:sentencepiece（该库不含 Android 原生库）。
 */
class SentencePieceTokenizer(modelPath: Path) : Closeable {

    // ── 内部数据结构 ──────────────────────────────────────────────────────────

    private enum class PieceType { NORMAL, UNKNOWN, CONTROL, USER_DEFINED, BYTE, UNUSED }

    private data class Piece(
        val piece: String,
        val score: Float,
        val type: PieceType
    )

    companion object {
        /** Viterbi 单个 piece 最大长度（codepoint 数），超过此长度的 piece 在正常文本中极罕见 */
        private const val MAX_PIECE_LEN = 32
        /** 字节回退时的惩罚分数，使其仅在无其他选择时触发 */
        private const val BYTE_FALLBACK_SCORE = -100f
    }

    private val vocab: List<Piece>
    private val pieceToId: HashMap<String, Int>
    val unkId: Int

    init {
        vocab = parseModelBytes(modelPath.readBytes())
        pieceToId = HashMap(vocab.size * 2)
        var unk = 0
        vocab.forEachIndexed { i, p ->
            pieceToId[p.piece] = i
            if (p.type == PieceType.UNKNOWN) unk = i
        }
        unkId = unk
    }

    // ── 公开接口 ──────────────────────────────────────────────────────────────

    /**
     * 编码文本为 token ID 序列（不含 BOS/EOS，由 EmbeddingService 负责拼接）。
     *
     * @param text 输入文本（SentencePiece 会自动处理空格归一化）
     * @return token ID 数组
     */
    fun encode(text: String): IntArray {
        val normalized = normalize(text)
        return viterbiSegment(normalized)
    }

    override fun close() { /* 无需释放资源 */ }

    // ── 文本归一化 ────────────────────────────────────────────────────────────

    /**
     * SentencePiece 标准空格归一化：
     *  - 将连续空白折叠为单个 ▁（U+2581）
     *  - 在首个非空字符前追加 ▁
     *
     * 示例："hello world" → "▁hello▁world"
     *       "  hi  " → "▁hi"
     */
    private fun normalize(text: String): String {
        val sb = StringBuilder(text.length + 1)
        // prevWasSpace=true 使第一个非空字符自动获得前缀 ▁
        var prevWasSpace = true
        for (c in text) {
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                prevWasSpace = true
            } else {
                if (prevWasSpace) sb.append('▁')
                sb.append(c)
                prevWasSpace = false
            }
        }
        return sb.toString()
    }

    // ── Viterbi Unigram 分词 ──────────────────────────────────────────────────

    /**
     * Viterbi 最优路径分词。
     *
     * 对归一化文本中每个起始位置，枚举所有可能的 piece 并记录最优对数概率路径。
     * 当某位置无法匹配任何 piece 时，启用字节回退（<0xNN>）或退化为 unk。
     */
    private fun viterbiSegment(text: String): IntArray {
        if (text.isEmpty()) return IntArray(0)

        val n = text.length
        // best[i]   = 到达位置 i 的最优累计对数概率
        // backId[i] = 到达位置 i 时使用的 piece id
        // backPos[i]= 到达位置 i 时上一个位置
        val best    = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val backId  = IntArray(n + 1) { -1 }
        val backPos = IntArray(n + 1) { -1 }
        best[0] = 0f

        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue

            // 枚举从位置 i 出发的所有可能 piece
            val maxJ = minOf(i + MAX_PIECE_LEN, n)
            for (j in i + 1..maxJ) {
                val sub = text.substring(i, j)
                val id  = pieceToId[sub] ?: continue
                val piece = vocab[id]
                if (piece.type == PieceType.UNUSED) continue
                val score = best[i] + piece.score
                if (score > best[j]) {
                    best[j] = score
                    backId[j] = id
                    backPos[j] = i
                }
            }

            // 字节回退：当 i+1 位置仍然无法到达时，尝试单字节 piece
            if (best[i + 1] == Float.NEGATIVE_INFINITY) {
                val c = text[i]
                val byteIds = charToByteIds(c)
                // 字节回退只推进 1 个字符位置，发射第一个字节 piece
                val id    = byteIds.firstOrNull() ?: unkId
                val score = best[i] + BYTE_FALLBACK_SCORE
                best[i + 1]    = score
                backId[i + 1]  = id
                backPos[i + 1] = i
            }
        }

        // 回溯最优路径
        val result = mutableListOf<Int>()
        var pos = n
        while (pos > 0 && backPos[pos] >= 0) {
            result.add(backId[pos].coerceAtLeast(unkId))
            pos = backPos[pos]
        }
        result.reverse()
        return result.toIntArray()
    }

    /**
     * 将单个字符转换为字节回退 piece ID 列表。
     * 格式：<0xNN>（大写十六进制）。
     */
    private fun charToByteIds(c: Char): List<Int> {
        val bytes = c.toString().toByteArray(Charsets.UTF_8)
        return bytes.map { b ->
            pieceToId["<0x%02X>".format(b.toInt() and 0xFF)] ?: unkId
        }
    }

    // ── Protobuf 解析器 ───────────────────────────────────────────────────────
    // SentencePiece .spm 文件是 proto3 二进制格式：
    //   ModelProto {
    //     repeated SentencePiece pieces = 1;   // field 1, wire type 2
    //     optional TrainerSpec trainer_spec = 2; // 忽略
    //     ...
    //   }
    //   SentencePiece {
    //     optional string piece = 1;            // field 1, wire type 2
    //     optional float  score = 2;            // field 2, wire type 5 (32-bit)
    //     optional Type   type  = 3;            // field 3, wire type 0 (varint)
    //   }

    private fun parseModelBytes(data: ByteArray): List<Piece> {
        val pieces = mutableListOf<Piece>()
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.hasRemaining()) {
            val (field, wire) = readTag(buf)
            if (field == 1 && wire == 2) {
                val len = readVarint(buf).toInt()
                val msgData = ByteArray(len).also { buf.get(it) }
                parsePiece(msgData)?.let { pieces.add(it) }
            } else {
                skipField(buf, wire)
            }
        }
        return pieces
    }

    private fun parsePiece(data: ByteArray): Piece? {
        var text:  String    = ""
        var score: Float     = 0f
        var type:  PieceType = PieceType.NORMAL
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.hasRemaining()) {
            val (field, wire) = readTag(buf)
            when {
                field == 1 && wire == 2 -> {
                    val len = readVarint(buf).toInt()
                    text = String(ByteArray(len).also { buf.get(it) }, Charsets.UTF_8)
                }
                field == 2 && wire == 5 -> {
                    // proto float → IEEE 754 单精度，小端序，wire type 5
                    score = buf.float
                }
                field == 3 && wire == 0 -> {
                    type = when (readVarint(buf).toInt()) {
                        1    -> PieceType.NORMAL
                        2    -> PieceType.UNKNOWN
                        3    -> PieceType.CONTROL
                        4    -> PieceType.USER_DEFINED
                        5    -> PieceType.UNUSED
                        6    -> PieceType.BYTE
                        else -> PieceType.NORMAL
                    }
                }
                else -> skipField(buf, wire)
            }
        }
        return if (text.isNotEmpty()) Piece(text, score, type) else null
    }

    // ── Protobuf 工具函数 ─────────────────────────────────────────────────────

    private fun readTag(buf: ByteBuffer): Pair<Int, Int> {
        val tag = readVarint(buf)
        return ((tag ushr 3).toInt()) to ((tag and 7L).toInt())
    }

    private fun readVarint(buf: ByteBuffer): Long {
        var result = 0L
        var shift  = 0
        while (buf.hasRemaining()) {
            val b = buf.get().toLong() and 0xFF
            result = result or ((b and 0x7F) shl shift)
            if (b and 0x80 == 0L) break
            shift += 7
        }
        return result
    }

    private fun skipField(buf: ByteBuffer, wire: Int) {
        when (wire) {
            0    -> readVarint(buf)
            1    -> if (buf.remaining() >= 8) buf.position(buf.position() + 8)
            2    -> { val len = readVarint(buf).toInt(); if (buf.remaining() >= len) buf.position(buf.position() + len) }
            5    -> if (buf.remaining() >= 4) buf.position(buf.position() + 4)
        }
    }
}