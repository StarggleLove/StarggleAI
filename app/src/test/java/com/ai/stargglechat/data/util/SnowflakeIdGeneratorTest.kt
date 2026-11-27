import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import org.junit.Assert.*
import org.junit.Test

class SnowflakeIdGeneratorTest {

    // ==================== 基本功能 ====================

    @Test
    fun generatedIdsArePositive() {
        val generator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

        val id = generator.nextId()

        assertTrue("ID must be positive, but was $id", id > 0)
    }

    @Test
    fun idsAreMonotonicallyIncreasing() {
        val generator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

        val id1 = generator.nextId()
        val id2 = generator.nextId()
        val id3 = generator.nextId()

        assertTrue("id2 ($id2) must be > id1 ($id1)", id2 > id1)
        assertTrue("id3 ($id3) must be > id2 ($id2)", id3 > id2)
    }

    @Test
    fun rapidGenerationProduces10000UniqueIds() {
        val generator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

        val ids = (1..10000).map { generator.nextId() }
        val uniqueCount = ids.toSet().size

        assertEquals("All 10000 IDs must be unique", 10000, uniqueCount)
    }

    // ==================== nextIdString ====================

    @Test
    fun nextIdStringReturnsStringRepresentationOfNextId() {
        val generator = SnowflakeIdGenerator(datacenterId = 1, workerId = 1)

        // nextIdString 内部调用 nextId()，连续调用产生两个不同 ID
        val id = generator.nextId()
        val idStr = generator.nextIdString()

        // idStr 是下一个 ID 的字符串，确认是合法数字
        assertTrue("String ID should be numeric: '$idStr'", idStr.all { it.isDigit() })
        assertTrue("String ID should represent a value > prior ID", idStr.toLong() > id)
    }

    @Test
    fun nextIdStringReturnsValidNumericString() {
        val generator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

        val str = generator.nextIdString()

        assertTrue("String ID must be numeric: '$str'", str.all { it.isDigit() })
        assertTrue("String ID must be > 0", str.toLong() > 0)
    }

    // ==================== 参数校验 ====================

    @Test
    fun constructorAcceptsMinimumDatacenterIdAndWorkerId() {
        val generator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
        assertNotNull(generator.nextId())
    }

    @Test
    fun constructorAcceptsMaximumDatacenterIdAndWorkerId() {
        val generator = SnowflakeIdGenerator(datacenterId = 31, workerId = 31)
        assertNotNull(generator.nextId())
    }

    @Test(expected = IllegalArgumentException::class)
    fun datacenterIdTooLargeThrowsException() {
        SnowflakeIdGenerator(datacenterId = 32, workerId = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun datacenterIdNegativeThrowsException() {
        SnowflakeIdGenerator(datacenterId = -1, workerId = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun workerIdTooLargeThrowsException() {
        SnowflakeIdGenerator(datacenterId = 0, workerId = 32)
    }

    @Test(expected = IllegalArgumentException::class)
    fun workerIdNegativeThrowsException() {
        SnowflakeIdGenerator(datacenterId = 0, workerId = -1)
    }

    // ==================== 不同机器/数据中心互不冲突 ====================

    @Test
    fun idsFromDifferentDatacenterWorkerPairsAreUnique() {
        val gen1 = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
        val gen2 = SnowflakeIdGenerator(datacenterId = 1, workerId = 1)

        val idsFromGen1 = (1..100).map { gen1.nextId() }
        val idsFromGen2 = (1..100).map { gen2.nextId() }

        val allIds = idsFromGen1 + idsFromGen2
        assertEquals(200, allIds.toSet().size)
    }
}
