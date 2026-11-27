// data/local/entity/LorebookEntryEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 世界书条目表：单条关键词触发设定。
 *
 * 字段语义对齐 SillyTavern V2 character_book entry，便于导入导出 1:1 映射：
 * - keys 逗号分隔主键，默认忽略大小写子串匹配（case_sensitive 开启精确匹配）
 * - selective=true 时需 secondary_keys 任一共现才激活
 * - constant=true 常驻激活，无需关键词命中
 * - position 仅存储（before_char/after_char），当前渲染为同一注入块，保证往返无损
 */
@Entity(
    tableName = "lorebook_entry",
    indices = [
        Index(value = ["lorebook_id"]),
        Index(value = ["user_id"])
    ]
)
data class LorebookEntryEntity(
    @PrimaryKey
    @ColumnInfo(name = "entry_id")
    val entryId: String,

    @ColumnInfo(name = "lorebook_id")
    val lorebookId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    /** 主关键词，逗号分隔 */
    @ColumnInfo(name = "keys")
    val keys: String,

    /** 次关键词（selective 逻辑），逗号分隔 */
    @ColumnInfo(name = "secondary_keys")
    val secondaryKeys: String? = null,

    /** 命中后注入上下文的条目正文 */
    @ColumnInfo(name = "content")
    val content: String,

    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true,

    /** 插入顺序，同优先级下值小者先渲染 */
    @ColumnInfo(name = "insertion_order")
    val insertionOrder: Int = 100,

    /** 优先级，值大者优先占用注入预算 */
    @ColumnInfo(name = "priority")
    val priority: Int = 10,

    /** 常驻条目：无需关键词命中，始终注入 */
    @ColumnInfo(name = "constant")
    val constant: Boolean = false,

    /** 需次关键词共现才激活 */
    @ColumnInfo(name = "selective")
    val selective: Boolean = false,

    /** 精确大小写匹配（默认忽略大小写） */
    @ColumnInfo(name = "case_sensitive")
    val caseSensitive: Boolean = false,

    /** before_char / after_char，当前仅存储保证往返无损 */
    @ColumnInfo(name = "position")
    val position: String = "before_char",

    /** 条目备注/名称（对应 ST 的 name/comment） */
    @ColumnInfo(name = "comment")
    val comment: String? = null,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
