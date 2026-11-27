// data/repository/LorebookRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.LorebookDao
import com.ai.stargglechat.data.local.entity.LorebookEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

class LorebookRepository(
    private val dao: LorebookDao
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(lorebookId: String) = dao.getById(lorebookId)

    suspend fun getByRole(roleId: String): List<LorebookEntity> = dao.getByRoleId(roleId)

    suspend fun getByRoles(roleIds: List<String>): List<LorebookEntity> =
        if (roleIds.isEmpty()) emptyList() else dao.getByRoleIds(roleIds)

    suspend fun createBook(book: LorebookEntity): LorebookEntity {
        val final = if (book.lorebookId.isBlank()) {
            book.copy(lorebookId = snowflakeIdGenerator.nextIdString())
        } else {
            book
        }
        dao.insert(final)
        return final
    }

    suspend fun updateBook(book: LorebookEntity) = dao.update(book)

    suspend fun deleteBook(lorebookId: String): Boolean = dao.deleteById(lorebookId) > 0
}
