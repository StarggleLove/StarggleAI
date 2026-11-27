// data/repository/LorebookEntryRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.LorebookEntryDao
import com.ai.stargglechat.data.local.entity.LorebookEntryEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

class LorebookEntryRepository(
    private val dao: LorebookEntryDao
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getByEntryId(entryId: String) = dao.getByEntryId(entryId)

    suspend fun getByLorebookIds(lorebookIds: List<String>): List<LorebookEntryEntity> =
        if (lorebookIds.isEmpty()) emptyList() else dao.getByLorebookIds(lorebookIds)

    suspend fun countByLorebookId(lorebookId: String): Int = dao.countByLorebookId(lorebookId)

    suspend fun createEntry(entry: LorebookEntryEntity): LorebookEntryEntity {
        val final = if (entry.entryId.isBlank()) {
            entry.copy(entryId = snowflakeIdGenerator.nextIdString())
        } else {
            entry
        }
        dao.insert(final)
        return final
    }

    suspend fun updateEntry(entry: LorebookEntryEntity) = dao.update(entry)

    suspend fun deleteEntry(entryId: String): Boolean = dao.deleteById(entryId) > 0

    /**
     * 整书替换条目（导入语义）：先清空再批量写入。
     * 导入流程为串行调用，无并发写同一本书的场景；后续如需并发安全可再包事务。
     */
    suspend fun replaceBookEntries(lorebookId: String, entries: List<LorebookEntryEntity>) {
        dao.deleteByLorebookId(lorebookId)
        if (entries.isEmpty()) return
        dao.insertAll(
            entries.map { entry ->
                if (entry.entryId.isBlank()) {
                    entry.copy(entryId = snowflakeIdGenerator.nextIdString())
                } else {
                    entry
                }
            }
        )
    }
}
