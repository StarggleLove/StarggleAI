// data/service/LorebookService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.LorebookEntity
import com.ai.stargglechat.data.local.entity.LorebookEntryEntity
import com.ai.stargglechat.data.repository.LorebookEntryRepository
import com.ai.stargglechat.data.repository.LorebookRepository

/**
 * 世界书服务：查询角色绑定的书与条目，按关键词触发拼装注入块。
 * 匹配语义见 [LorebookMatcher]；调用方需 try-catch 包裹，召回失败不得阻断聊天。
 */
class LorebookService(
    private val lorebookRepo: LorebookRepository,
    private val entryRepo: LorebookEntryRepository
) {

    /**
     * 匹配并渲染世界书注入块（含 <lorebook> 标签的成品文本，无命中返回空串）。
     * @param roleIds 参与会话的角色（房间模式传全部成员，union 各自的书）
     */
    suspend fun matchAndBuild(
        roleIds: List<String>,
        userId: String,
        scanText: String,
        charBudget: Int = LorebookMatcher.DEFAULT_CHAR_BUDGET
    ): String {
        if (roleIds.isEmpty() || scanText.isBlank()) return ""
        val books = lorebookRepo.getByRoles(roleIds).filter { it.enabled }
        if (books.isEmpty()) return ""
        val entries = entryRepo.getByLorebookIds(books.map { it.lorebookId })
        if (entries.isEmpty()) return ""
        val scan = scanText.take(LorebookMatcher.MAX_SCAN_TEXT_LENGTH)
        val selected = LorebookMatcher.select(entries.map { it.toData() }, scan, charBudget)
        return LorebookMatcher.renderBlock(selected)
    }

    /**
     * 为角色创建/替换世界书（导入语义：整书替换条目），返回书 ID。
     * 必须在角色 roleId 定型之后调用。
     */
    suspend fun createBookForRole(
        userId: String,
        roleId: String,
        name: String?,
        entries: List<LorebookEntryEntity>
    ): String? {
        if (roleId.isBlank()) return null
        val existing = lorebookRepo.getByRole(roleId).firstOrNull()
        val book = if (existing != null) {
            val updated = existing.copy(
                lorebookName = name?.takeIf { it.isNotBlank() } ?: existing.lorebookName,
                updatedAt = System.currentTimeMillis()
            )
            lorebookRepo.updateBook(updated)
            updated
        } else {
            lorebookRepo.createBook(
                LorebookEntity(
                    lorebookId = "",
                    userId = userId,
                    roleId = roleId,
                    lorebookName = name?.takeIf { it.isNotBlank() } ?: "角色世界书"
                )
            )
        }
        val stamped = entries.map { it.copy(entryId = "", lorebookId = book.lorebookId, userId = userId) }
        entryRepo.replaceBookEntries(book.lorebookId, stamped)
        return book.lorebookId
    }

    /** 导出用：取角色绑定的世界书（无书返回 null） */
    suspend fun getBookForExport(roleId: String, userId: String): LorebookEntity? {
        return lorebookRepo.getByRole(roleId).firstOrNull { it.userId == userId }
    }

    /** 导出用：取角色世界书全部条目（无书返回空列表） */
    suspend fun getEntriesForExport(roleId: String, userId: String): List<LorebookEntryEntity> {
        val book = getBookForExport(roleId, userId) ?: return emptyList()
        return entryRepo.getByLorebookIds(listOf(book.lorebookId))
    }
}

private fun LorebookEntryEntity.toData(): LorebookEntryData = LorebookEntryData(
    entryId = entryId,
    keys = keys.split(',').map { it.trim() }.filter { it.isNotEmpty() },
    secondaryKeys = secondaryKeys
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?: emptyList(),
    content = content,
    enabled = enabled,
    insertionOrder = insertionOrder,
    priority = priority,
    constant = constant,
    selective = selective,
    caseSensitive = caseSensitive,
    position = position
)
