package com.ai.stargglechat.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * 应用级元数据键值表（随全量备份一并导出/恢复）。
 *
 * 首个用途：embedding_model_version 标记——记录语义向量由哪个 embedding 模型生成，
 * 驱动「换模型 / 恢复旧备份」后的一次性向量重建（见 EmbeddingBackfill）。
 * 放进 DB 而非 SharedPreferences 的原因：备份是纯 DB 快照，旧备份恢复后
 * 标记缺失即自动触发重建，自愈无需额外逻辑。
 */
@Entity(tableName = "app_meta", primaryKeys = ["meta_key"])
data class AppMetaEntity(
    @ColumnInfo(name = "meta_key")
    val metaKey: String,

    @ColumnInfo(name = "meta_value")
    val metaValue: String
)
