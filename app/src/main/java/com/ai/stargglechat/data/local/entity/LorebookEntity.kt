// data/local/entity/LorebookEntity.kt
package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 世界书（Lorebook）表：角色级绑定的设定条目集合。
 *
 * 一本书绑定一个角色（role_id 可空，预留未来全局书/图书馆形态），
 * 条目明细见 [LorebookEntryEntity]。
 * 对应 SillyTavern V2 角色卡内嵌的 character_book。
 */
@Entity(
    tableName = "lorebook",
    indices = [
        Index(value = ["user_id"]),
        Index(value = ["role_id"])
    ]
)
data class LorebookEntity(
    @PrimaryKey
    @ColumnInfo(name = "lorebook_id")
    val lorebookId: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    @ColumnInfo(name = "role_id")
    val roleId: String? = null,

    @ColumnInfo(name = "lorebook_name")
    val lorebookName: String,

    @ColumnInfo(name = "description")
    val description: String? = null,

    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true,

    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
