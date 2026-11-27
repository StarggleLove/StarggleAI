package com.ai.stargglechat.data.util

import java.util.concurrent.locks.ReentrantLock

class SnowflakeIdGenerator(
    private val datacenterId: Long,   // 0..31
    private val workerId: Long,       // 0..31
    private val epoch: Long = 1700000000000L
) {
    companion object {
        private const val SEQUENCE_BITS = 12
        private const val WORKER_ID_BITS = 5
        private const val DATACENTER_ID_BITS = 5

        private const val MAX_SEQUENCE = (1L shl SEQUENCE_BITS) - 1
        private const val MAX_WORKER_ID = (1L shl WORKER_ID_BITS) - 1
        private const val MAX_DATACENTER_ID = (1L shl DATACENTER_ID_BITS) - 1

        private const val WORKER_ID_SHIFT = SEQUENCE_BITS
        private const val DATACENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS
        private const val TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATACENTER_ID_BITS
    }

    private var sequence = 0L
    private var lastTimestamp = -1L
    private val lock = ReentrantLock()

    init {
        require(datacenterId in 0..MAX_DATACENTER_ID) {
            "datacenterId must be in 0..${MAX_DATACENTER_ID}, but was $datacenterId"
        }
        require(workerId in 0..MAX_WORKER_ID) {
            "workerId must be in 0..${MAX_WORKER_ID}, but was $workerId"
        }
    }

    /** 返回 Long 型 ID，用作数据库主键 */
    fun nextId(): Long {
        lock.lock()
        try {
            var timestamp = currentTimeMillis()
            if (timestamp < lastTimestamp) {
                timestamp = waitNextMillis(lastTimestamp)
            }
            if (timestamp == lastTimestamp) {
                sequence = (sequence + 1) and MAX_SEQUENCE
                if (sequence == 0L) {
                    timestamp = waitNextMillis(lastTimestamp)
                }
            } else {
                sequence = 0L
            }
            lastTimestamp = timestamp

            return ((timestamp - epoch) shl TIMESTAMP_SHIFT) or
                    (datacenterId shl DATACENTER_ID_SHIFT) or
                    (workerId shl WORKER_ID_SHIFT) or
                    sequence
        } finally {
            lock.unlock()
        }
    }

    /** 直接返回字符串 ID，适合序列化给前端，避免 JS 精度丢失 */
    fun nextIdString(): String = nextId().toString()

    private fun currentTimeMillis(): Long = System.currentTimeMillis()

    private fun waitNextMillis(lastTimestamp: Long): Long {
        var timestamp = currentTimeMillis()
        while (timestamp <= lastTimestamp) {
            timestamp = currentTimeMillis()
        }
        return timestamp
    }
}