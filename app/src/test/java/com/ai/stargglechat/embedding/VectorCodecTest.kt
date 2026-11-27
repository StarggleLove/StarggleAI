package com.ai.stargglechat.embedding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 向量序列化契约：逗号分隔、8 位小数；畸形输入解码返回 null（调用方按无向量跳过）。
 */
class VectorCodecTest {

    @Test
    fun `encode decode roundtrip preserves values at 8 decimal precision`() {
        val vector = floatArrayOf(0.123456789f, -1.5f, 0f, 42.25f)

        val decoded = VectorCodec.decode(VectorCodec.encode(vector))!!

        assertEquals(vector.size, decoded.size)
        vector.forEachIndexed { i, v -> assertEquals(v, decoded[i], 1e-7f) }
    }

    @Test
    fun `encode formats with 8 decimals`() {
        assertEquals("0.10000000", VectorCodec.encode(floatArrayOf(0.1f)))
    }

    @Test
    fun `decode returns null for garbage input`() {
        assertNull(VectorCodec.decode("not,a,vector"))
        assertNull(VectorCodec.decode(""))
        assertNull(VectorCodec.decode("0.1,,0.2"))
        assertNull(VectorCodec.decode("0.1,abc"))
    }

    @Test
    fun `decode handles single element`() {
        val decoded = VectorCodec.decode("3.5")!!
        assertEquals(1, decoded.size)
        assertEquals(3.5f, decoded[0], 1e-7f)
    }
}
