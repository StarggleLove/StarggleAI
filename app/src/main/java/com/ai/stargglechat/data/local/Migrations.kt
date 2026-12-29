// data/local/Migrations.kt
package com.ai.stargglechat.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 数据库迁移 v1 → v2
 * 新增冒险模式全部库表 + 已有表补全字段
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // ==================== 冒险模式库表 ====================

        // 1. 地图表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_map (
                map_id TEXT PRIMARY KEY NOT NULL,
                parent_map_id TEXT,
                map_level INTEGER NOT NULL DEFAULT 0,
                room_id TEXT NOT NULL,
                map_name TEXT NOT NULL,
                map_desc TEXT,
                map_scope TEXT,
                map_first_message TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_room_id ON room_map(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_parent_map_id ON room_map(parent_map_id)")

        // 2. 力量等级表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_map_power (
                power_id TEXT PRIMARY KEY NOT NULL,
                room_id TEXT NOT NULL,
                map_id TEXT NOT NULL,
                power_level INTEGER NOT NULL,
                power_name TEXT NOT NULL,
                power_desc TEXT,
                acquire_way TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_power_room_id ON room_map_power(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_power_map_id ON room_map_power(map_id)")

        // 3. 怪物表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_map_monster (
                monster_id TEXT PRIMARY KEY NOT NULL,
                map_id TEXT NOT NULL,
                room_id TEXT NOT NULL,
                monster_name TEXT NOT NULL,
                monster_type TEXT,
                monster_desc TEXT,
                power_level INTEGER,
                drop_list TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_monster_room_id ON room_map_monster(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_monster_map_id ON room_map_monster(map_id)")

        // 4. 道具表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_map_item (
                item_id TEXT PRIMARY KEY NOT NULL,
                room_id TEXT NOT NULL,
                map_id TEXT NOT NULL,
                item_name TEXT NOT NULL,
                item_desc TEXT,
                acquire_type TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_item_room_id ON room_map_item(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_item_map_id ON room_map_item(map_id)")

        // 5. 装备表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_map_equip (
                equip_id TEXT PRIMARY KEY NOT NULL,
                room_id TEXT NOT NULL,
                map_id TEXT NOT NULL,
                equip_name TEXT NOT NULL,
                equip_desc TEXT,
                acquire_type TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_equip_room_id ON room_map_equip(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_equip_map_id ON room_map_equip(map_id)")

        // 6. 角色信息表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_map_role_info (
                role_id TEXT PRIMARY KEY NOT NULL,
                room_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                role_name TEXT NOT NULL,
                role_desc TEXT,
                power_level INTEGER,
                item_list TEXT,
                equip_list TEXT,
                role_status TEXT,
                now_map_id TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_role_info_room_id ON room_map_role_info(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_role_info_scene_id ON room_map_role_info(scene_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_map_role_info_now_map_id ON room_map_role_info(now_map_id)")

        // 7. 用户冒险状态表（复合主键）
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_user_adventure (
                user_id TEXT NOT NULL,
                room_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                now_map_id TEXT,
                health_status TEXT,
                power_level INTEGER,
                currency TEXT,
                role_desc TEXT,
                custom_content TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (user_id, room_id, scene_id)
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_user_adventure_user_id ON room_user_adventure(user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_user_adventure_room_id ON room_user_adventure(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_user_adventure_scene_id ON room_user_adventure(scene_id)")

        // 8. 用户资产表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_user_asset (
                asset_id TEXT PRIMARY KEY NOT NULL,
                user_id TEXT NOT NULL,
                room_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                asset_type TEXT NOT NULL,
                asset_name TEXT NOT NULL,
                asset_ref_id TEXT,
                quantity INTEGER NOT NULL DEFAULT 1,
                asset_desc TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_user_asset_user_id ON room_user_asset(user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_user_asset_room_id ON room_user_asset(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_user_asset_scene_id ON room_user_asset(scene_id)")

        // 9. 角色任务表
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_role_task (
                task_id TEXT PRIMARY KEY NOT NULL,
                room_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                role_id TEXT NOT NULL,
                publisher_npc TEXT,
                task_name TEXT NOT NULL,
                task_type TEXT,
                task_desc TEXT,
                task_reward TEXT,
                task_status TEXT,
                complete_condition TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_role_task_room_id ON room_role_task(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_role_task_scene_id ON room_role_task(scene_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_role_task_role_id ON room_role_task(role_id)")

        // ==================== 已有表补全字段 ====================

        // user_info: 新增 membership_level
        db.execSQL("ALTER TABLE user_info ADD COLUMN membership_level TEXT")

        // room_dialogue_history_summary: 新增 chat_no（兼容性：不加 NOT NULL，Entity 层约束）
        db.execSQL("ALTER TABLE room_dialogue_history_summary ADD COLUMN chat_no TEXT NOT NULL DEFAULT ''")

        // room_card: 新增 room_type
        db.execSQL("ALTER TABLE room_card ADD COLUMN room_type TEXT NOT NULL DEFAULT 'normal'")

        // room_card_scene: 新增 role_desc（场景马甲）
        db.execSQL("ALTER TABLE room_card_scene ADD COLUMN role_desc TEXT")
    }
}

/**
 * 数据库迁移 v3 → v4
 * room_role_task 新增 task_penalty 字段
 */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_role_task ADD COLUMN task_penalty TEXT")
    }
}

/**
 * 数据库迁移 v4 → v5
 * 新增 room_adventure_snapshot 表（冒险模式回合快照）
 */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS room_adventure_snapshot (
                snapshot_id TEXT PRIMARY KEY NOT NULL,
                user_id TEXT NOT NULL,
                room_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                turn_sequence INTEGER NOT NULL DEFAULT 0,
                adventure_snapshot TEXT,
                assets_snapshot TEXT,
                tasks_snapshot TEXT,
                created_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_adventure_snapshot_user_id ON room_adventure_snapshot(user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_adventure_snapshot_room_id ON room_adventure_snapshot(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_room_adventure_snapshot_scene_id ON room_adventure_snapshot(scene_id)")
    }
}

/**
 * 数据库迁移 v5 → v6
 * room_dialogue_history 新增 embedding_vector 字段（RAG 语义检索）
 */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_dialogue_history ADD COLUMN embedding_vector TEXT")
    }
}

/**
 * 数据库迁移 v6 → v7
 * room_map_monster 新增 role_status 字段（统一 NPC/怪物状态追踪）
 */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_map_monster ADD COLUMN role_status TEXT")
    }
}

/**
 * 数据库迁移 v7 → v8
 * room_map_role_info 新增关系字段：NPC对用户的印象、态度、关系描述、关键记忆
 */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN relation_desc TEXT")
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN impression TEXT")
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN attitude TEXT")
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN relation_memory TEXT")
    }
}

/**
 * 数据库迁移 v8 → v9
 * room_card_scene 新增 foundation_memory 字段（L0 基石记忆）
 */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_card_scene ADD COLUMN foundation_memory TEXT")
    }
}

/**
 * 数据库迁移 v9 → v10
 * room_map_power 新增 power_ext 字段（等级扩展描述，如"四级初阶"）
 */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_map_power ADD COLUMN power_ext TEXT")
    }
}

/**
 * 数据库迁移 v10 → v11
 * room_card_scene 新增 narrative_branches 字段（叙事分支方向，每轮覆盖更新）
 */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_card_scene ADD COLUMN narrative_branches TEXT")
    }
}

/**
 * 数据库迁移 v27 → v28
 * room_map_role_info 新增 secret_plan 字段（NPC秘密/计划/高级NPC战略布局）
 */
val MIGRATION_27_28 = object : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN secret_plan TEXT")
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN martial_art TEXT")
    }
}

/**
 * 数据库迁移 v31 → v32
 * room_map 新增 scene_id 字段（场景级数据隔离，空字符串=模板数据）
 */
val MIGRATION_31_32 = object : Migration(31, 32) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_map ADD COLUMN scene_id TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_room_map_room_id_scene_id ON room_map(room_id, scene_id)")
    }
}

/**
 * 数据库迁移 v36 → v37
 * room_role_task 新增条件型任务四字段：trigger_type / trigger_condition / parent_task_id / dormant_until_condition
 */
val MIGRATION_36_37 = object : Migration(36, 37) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_role_task ADD COLUMN trigger_type TEXT")
        db.execSQL("ALTER TABLE room_role_task ADD COLUMN trigger_condition TEXT")
        db.execSQL("ALTER TABLE room_role_task ADD COLUMN parent_task_id TEXT")
        db.execSQL("ALTER TABLE room_role_task ADD COLUMN dormant_until_condition INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * 数据库迁移 v37 → v38
 * user_info 新增 fontSize（字体大小，默认20sp）和 bubbleAlpha（气泡透明度，0-100，默认88%）
 */
val MIGRATION_37_38 = object : Migration(37, 38) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE user_info ADD COLUMN font_size INTEGER NOT NULL DEFAULT 20")
        db.execSQL("ALTER TABLE user_info ADD COLUMN bubble_alpha INTEGER NOT NULL DEFAULT 88")
    }
}

/**
 * 数据库迁移 v38 → v39
 * room_dialogue_history 新增 recent_npc_ids 字段（本轮交互NPC的roleId列表，供下一轮system prompt注入）
 */
val MIGRATION_38_39 = object : Migration(38, 39) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_dialogue_history ADD COLUMN recent_npc_ids TEXT")
    }
}

/**
 * 数据库迁移 v39 → v40
 * room_map_role_info: power_level (INTEGER) 改为 power_desc (TEXT)，采用自由文本描述实力
 */
val MIGRATION_39_40 = object : Migration(39, 40) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN power_desc TEXT")
        db.execSQL(
            "UPDATE room_map_role_info SET power_desc = 'Lv.' || CAST(power_level AS TEXT) " +
            "WHERE power_level IS NOT NULL AND power_desc IS NULL"
        )
    }
}

/**
 * 数据库迁移 v41 → v42
 * user_info 新增 is_think 字段（替代 AiModelInfo 的 is_think 判断，默认0=不启用思考）
 */
val MIGRATION_41_42 = object : Migration(41, 42) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE user_info ADD COLUMN is_think INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * 数据库迁移 v42 → v43
 * room_dialogue_history_summary 新增 scene_id 字段（场景级数据隔离）
 * 回溯填充已有记录的 scene_id：通过 room_history_id 关联 room_dialogue_history
 */
val MIGRATION_42_43 = object : Migration(42, 43) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_dialogue_history_summary ADD COLUMN scene_id TEXT")
        // 回溯填充已有记录的 scene_id：仅对 room_history_id 为纯数字的记录执行（GLOB 守卫防止 CAST 失败）
        db.execSQL("""
            UPDATE room_dialogue_history_summary
            SET scene_id = (
                SELECT scene_id FROM room_dialogue_history
                WHERE room_dialogue_history.room_history_id = CAST(room_dialogue_history_summary.room_history_id AS INTEGER)
                LIMIT 1
            )
            WHERE scene_id IS NULL AND room_dialogue_history_summary.room_history_id GLOB '[0-9]*'
        """)
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rdhs_scene_id ON room_dialogue_history_summary(scene_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rdhs_room_user_scene ON room_dialogue_history_summary(room_id, user_id, scene_id)")
    }
}

/**
 * 数据库迁移 v43 → v44
 * room_dialogue_history 新增 consistency_warning 字段（系统侧审计发现的状态一致性违规，回灌下一轮修正）
 */
val MIGRATION_43_44 = object : Migration(43, 44) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_dialogue_history ADD COLUMN consistency_warning TEXT")
    }
}

/**
 * 数据库迁移 v44 → v45
 * room_dialogue_history 新增 player_plan 字段（主角行动计划：1主线+≤2次线目标 JSON，主/次目标轴心，每轮随导演规划更新）
 */
val MIGRATION_44_45 = object : Migration(44, 45) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_dialogue_history ADD COLUMN player_plan TEXT")
    }
}

/**
 * 数据库迁移 v45 → v46
 * adventure_foreshadowing 新增 full_text 字段（完整设定副本 300-500字：勾子背后的真实内情，
 * 供导演排期与正文兑现时忠实复现，无需临场即兴。旧数据为 NULL，保留项为空，仅新增伏笔时写入）
 */
val MIGRATION_45_46 = object : Migration(45, 46) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE adventure_foreshadowing ADD COLUMN full_text TEXT")
    }
}

/**
 * 数据库迁移 v46 → v47
 * room_map_role_info 新增 role_tags 字段（角色标签：性格/人设向离散标签，逗号分隔，如"呆萌,吃货,高冷"）
 */
val MIGRATION_46_47 = object : Migration(46, 47) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_map_role_info ADD COLUMN role_tags TEXT")
    }
}

/**
 * 数据库迁移 v47 → v48
 * 新建 adventure_actor_scheme 表（角色/势力独立谋划跨轮状态层，世界独立运转的数据底座）。
 * 字段语义见 [com.ai.stargglechat.data.local.entity.adventure.ActorSchemeEntity]。
 */
val MIGRATION_47_48 = object : Migration(47, 48) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // 注意：列定义不带 DEFAULT——Room 实体未用 @ColumnInfo(defaultValue=...)，若迁移带 DEFAULT
        // 而实体预期 defaultValue=null，Room schema 校验会失败 → 触发 fallbackToDestructiveMigration 整库重建。
        // 应用层（ActorSchemeRepository.upsertSchemes）恒全字段写入，无需 DB 级默认值。
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS adventure_actor_scheme (
                scheme_id TEXT NOT NULL,
                actor_name TEXT NOT NULL,
                room_id TEXT NOT NULL,
                goal TEXT NOT NULL,
                motive TEXT,
                current_step TEXT NOT NULL,
                next_move TEXT NOT NULL,
                conflict_with_player TEXT NOT NULL,
                timeline TEXT NOT NULL,
                status TEXT NOT NULL,
                updated_round_id INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(scheme_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_adventure_actor_scheme_room_id ON adventure_actor_scheme(room_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_adventure_actor_scheme_status ON adventure_actor_scheme(status)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_adventure_actor_scheme_actor_name_room_id ON adventure_actor_scheme(actor_name, room_id)")
    }
}

/**
 * 数据库迁移 v48 → v49
 * room_dialogue_history 新增 chapter_preview_intents 字段（细纲节点未实现意图 JSON 数组字符串：
 * 导演 A2 输出意图、复盘 C 标记已兑现后过滤，下一轮导演仅注入此处不再注入细纲原文）
 */
val MIGRATION_48_49 = object : Migration(48, 49) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_dialogue_history ADD COLUMN chapter_preview_intents TEXT")
    }
}

/**
 * 数据库迁移 v49 → v50
 * room_adventure_snapshot 新增 actor_schemes_snapshot 字段（世界独立运转推进态快照：
 * 导演 D 提取的 actor_schemes 随回合快照一起拍摄，"重回"时整表恢复）。
 *
 * actor_schemes 是 room 级可变推进态（非 per-record，revokeAiMessage 级联删不到），
 * 慢速重回（上一轮 6.5 提取已完成）时若不回滚，导演 D 会读到提前一轮的谋划基线造成二次推进。
 *
 * 注意：列定义**不带 DEFAULT**、**可空**——Room 实体未用 @ColumnInfo(defaultValue=...)，
 * 若带 DEFAULT 而实体预期 defaultValue=null，Room schema 校验失败会触发 fallbackToDestructiveMigration
 * 整库重建；且 ADD COLUMN NOT NULL 无默认值在有存量行的表上会直接报错。可空 + 无默认值两者皆免。
 * 空快照（无 actor_schemes）存 null，恢复时 null/空串均跳过。
 */
val MIGRATION_49_50 = object : Migration(49, 50) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE room_adventure_snapshot ADD COLUMN actor_schemes_snapshot TEXT")
    }
}

/**
 * 数据库迁移 v50 → v51
 * 完整副本系统数据层：
 * 1. 新建 adventure_dungeon 表（导演专属结构层容器：获得感锚定最终目标/阶段规划/轮数预算/条目式总纲，
 *    独立 LLM 一次生成，主角后进场；字段语义见 [com.ai.stargglechat.data.local.entity.adventure.AdventureDungeonEntity]）
 * 2. adventure_foreshadowing 新增 dungeon_id 字段（子副本挂树：伏笔归属完整副本，C 落库时代码侧打标）
 * 3. room_adventure_snapshot 新增 dungeon_snapshot 字段（副本推进态随回合快照拍摄/重回恢复，口径同 actor_schemes_snapshot）
 *
 * 注意：三处列定义均**不带 DEFAULT**、新增列**可空**——理由同 MIGRATION_49_50 注释
 * （带 DEFAULT 而实体预期 defaultValue=null 会触发 Room schema 校验失败 → 破坏性整库重建）。
 */
val MIGRATION_50_51 = object : Migration(50, 51) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS adventure_dungeon (
                dungeon_id TEXT NOT NULL,
                room_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                title TEXT NOT NULL,
                final_goal TEXT NOT NULL,
                completion_criteria TEXT NOT NULL,
                power_guarantee TEXT,
                entry_hook TEXT,
                stages_json TEXT NOT NULL,
                current_stage_index INTEGER NOT NULL,
                dungeon_brief TEXT NOT NULL,
                round_budget INTEGER NOT NULL,
                activated_round INTEGER,
                rounds_used INTEGER NOT NULL,
                bound_foreshadow_id TEXT,
                status TEXT NOT NULL,
                genre_label TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(dungeon_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_adventure_dungeon_room_id_scene_id ON adventure_dungeon(room_id, scene_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_adventure_dungeon_status ON adventure_dungeon(status)")
        db.execSQL("ALTER TABLE adventure_foreshadowing ADD COLUMN dungeon_id TEXT")
        db.execSQL("ALTER TABLE room_adventure_snapshot ADD COLUMN dungeon_snapshot TEXT")
    }
}

/**
 * 数据库迁移 v51 → v52
 * 金手指系统数据层：
 * 1. 新建 adventure_golden_finger 表（功能真源 + 来历之谜持久层：硬功能机制/不可替代原因/限制代价/
 *    成长路径/分层来历/已揭露进度，字段语义见
 *    [com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity]）
 * 2. room_adventure_snapshot 新增 golden_finger_snapshot 字段（revealed_layers 等推进态随回合快照
 *    拍摄/重回恢复，口径同 dungeon_snapshot）
 *
 * 注意：两处列定义均**不带 DEFAULT**、新增列**可空**——理由同 MIGRATION_49_50 注释
 * （带 DEFAULT 而实体预期 defaultValue=null 会触发 Room schema 校验失败 → 破坏性整库重建）。
 * golden_finger_snapshot 存 null 语义=恢复点无金手指（恢复时清场），区别于 dungeon_snapshot 的 "[]"。
 */
val MIGRATION_51_52 = object : Migration(51, 52) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS adventure_golden_finger (
                golden_finger_id TEXT NOT NULL,
                room_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                name TEXT NOT NULL,
                form TEXT NOT NULL,
                function_brief TEXT NOT NULL,
                source_quote TEXT NOT NULL,
                mechanism TEXT,
                uniqueness TEXT,
                limits TEXT,
                growth_path TEXT,
                hook TEXT,
                layers_json TEXT NOT NULL,
                revealed_layers INTEGER NOT NULL,
                status TEXT NOT NULL,
                source_round INTEGER,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(golden_finger_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_adventure_golden_finger_room_id ON adventure_golden_finger(room_id)")
        db.execSQL("ALTER TABLE room_adventure_snapshot ADD COLUMN golden_finger_snapshot TEXT")
    }
}

/**
 * 数据库迁移 v2 → v3
 * 恢复本地模型配置表：ai_model_info（AI 模型）与 company_info（运营商）。
 * 仅建表，不动既有业务表，保留用户聊天/角色/房间/冒险数据。
 */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ai_model_info (
                ai_model_id TEXT NOT NULL,
                com_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                com_name TEXT NOT NULL,
                ai_model_name TEXT NOT NULL,
                ai_model_type TEXT NOT NULL DEFAULT '0',
                is_using TEXT NOT NULL,
                is_think TEXT NOT NULL DEFAULT '0',
                is_stream TEXT NOT NULL DEFAULT '1',
                extra_config TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(ai_model_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_ai_model_info_ai_model_id_user_id ON ai_model_info(ai_model_id, user_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS company_info (
                com_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                com_name TEXT NOT NULL,
                com_url TEXT NOT NULL,
                api_key TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(com_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_company_info_user_id ON company_info(user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_company_info_com_name ON company_info(com_name)")
    }
}

/**
 * 数据库迁移 v3 → v4
 * 新增 ai_purpose_model：分路模型绑定（purpose -> ai_model_id）。
 *
 * 复合主键 (user_id, purpose) 即唯一索引，无需额外 CREATE INDEX。
 * 命名带后缀是为了与本文件历史沿革中的 [MIGRATION_3_4]（旧库线的 room_role_task 字段）
 * 区分；AppDatabase 只注册本迁移。
 */
val MIGRATION_3_4_PURPOSE_MODEL = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ai_purpose_model (
                user_id TEXT NOT NULL,
                purpose TEXT NOT NULL,
                ai_model_id TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(user_id, purpose)
            )
            """.trimIndent()
        )
    }
}

/**
 * 数据库迁移 v4 → v5
 * 1) role_card / role_card_scene 补全 SillyTavern V2/V3 角色卡字段；
 * 2) 新增世界书两表：lorebook（书）+ lorebook_entry（条目）。
 *
 * 本迁移全程不使用 DEFAULT 子句：新增列全部可空 TEXT，实体侧同样不声明
 * @ColumnInfo(defaultValue)，两侧一致才能通过 Room TableInfo 校验，
 * 否则 fallbackToDestructiveMigration 会整库清库。
 * 非空约束用 NOT NULL 表达，插入默认值由实体 Kotlin 默认参数提供。
 */
val MIGRATION_4_5_LOREBOOK_CARD_V2 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // ---- role_card：V2/V3 文本字段（可空 TEXT，无 DEFAULT）----
        db.execSQL("ALTER TABLE role_card ADD COLUMN personality TEXT")
        db.execSQL("ALTER TABLE role_card ADD COLUMN mes_example TEXT")
        db.execSQL("ALTER TABLE role_card ADD COLUMN post_history_instructions TEXT")

        // ---- role_card_scene：备选开场白（TEXT，存 JSON 数组字符串）----
        db.execSQL("ALTER TABLE role_card_scene ADD COLUMN alternate_greetings TEXT")

        // ---- 世界书（角色绑定，role_id 可空预留全局书）----
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS lorebook (
                lorebook_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                role_id TEXT,
                lorebook_name TEXT NOT NULL,
                description TEXT,
                enabled INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(lorebook_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_lorebook_user_id ON lorebook(user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_lorebook_role_id ON lorebook(role_id)")

        // ---- 世界书条目（keys 逗号分隔；布尔用 INTEGER 0/1）----
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS lorebook_entry (
                entry_id TEXT NOT NULL,
                lorebook_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                keys TEXT NOT NULL,
                secondary_keys TEXT,
                content TEXT NOT NULL,
                enabled INTEGER NOT NULL,
                insertion_order INTEGER NOT NULL,
                priority INTEGER NOT NULL,
                constant INTEGER NOT NULL,
                selective INTEGER NOT NULL,
                case_sensitive INTEGER NOT NULL,
                position TEXT NOT NULL,
                comment TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(entry_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_lorebook_entry_lorebook_id ON lorebook_entry(lorebook_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_lorebook_entry_user_id ON lorebook_entry(user_id)")
    }
}

/**
 * 数据库迁移 v5 → v6
 * user_dialogue_history 增加回复候选变体两列（「换一个」多候选，可左右切换）：
 *  - system_dialogue_variants：JSON 字符串数组；
 *  - system_dialogue_variant_index：活跃下标。
 *
 * 与 v4→v5 相同约定：全程无 DEFAULT 子句，实体侧不声明 @ColumnInfo(defaultValue)，
 * 否则 Room TableInfo 校验失败触发整库清库。两列均可空，旧备份恢复时缺列自动跳过。
 */
val MIGRATION_5_6_DIALOGUE_VARIANTS = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE user_dialogue_history ADD COLUMN system_dialogue_variants TEXT")
        db.execSQL("ALTER TABLE user_dialogue_history ADD COLUMN system_dialogue_variant_index INTEGER")
    }
}

/**
 * 数据库迁移 v6 → v7
 * 新增 app_meta 键值表（应用级元数据，随全量备份一并导出/恢复）。
 * 首个用途：embedding_model_version 标记——语义向量由哪个 embedding 模型生成，
 * 驱动「换模型 / 恢复旧备份」后的一次性向量重建（EmbeddingBackfill）。
 *
 * 同既有约定：列 NOT NULL、无 DEFAULT 子句；新表 CREATE 不触碰既有行。
 * 命名注意：本文件前部存在【未注册】的历史 MIGRATION_6_7（另一版本线，role_status），
 * 与本迁移无关，新迁移以 _APP_META 后缀区分并另行注册。
 */
val MIGRATION_6_7_APP_META = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS app_meta (
                meta_key TEXT NOT NULL,
                meta_value TEXT NOT NULL,
                PRIMARY KEY(meta_key)
            )
            """.trimIndent()
        )
    }
}

/**
 * 数据库迁移 v7 → v8
 * 新建 user_dialogue_events 表（单人 1v1 聊天 Tier1 事件时间线，只追加 + FIFO 20 条，
 * 语义复刻 room_dialogue_events；按 role_id+user_id 索引，source_history_id 溯源
 * user_dialogue_history 的 TEXT 雪花 ID）。供 RoleContentSummaryService 总结时提取
 * 关键事件并注入下一轮总结 prompt，使滚动角色认知可从事实时间线重建。
 *
 * 同既有约定：全部列按实体声明定 NOT NULL/可空、无 DEFAULT 子句（实体未用
 * @ColumnInfo(defaultValue)，带 DEFAULT 会导致 Room TableInfo 校验失败 →
 * fallbackToDestructiveMigration 整库清库）；CREATE 不触碰既有行，旧备份恢复缺表自动跳过。
 * 命名注意：本文件前部存在【未注册】的历史 MIGRATION_7_8（另一版本线，room_map_role_info），
 * 与本迁移无关，新迁移以 _USER_EVENTS 后缀区分并另行注册。
 */
val MIGRATION_7_8_USER_EVENTS = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_dialogue_events (
                event_id TEXT NOT NULL,
                role_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                scene_id TEXT,
                event_text TEXT NOT NULL,
                source_history_id TEXT,
                created_at INTEGER NOT NULL,
                PRIMARY KEY(event_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_user_dialogue_events_role_id_user_id ON user_dialogue_events(role_id, user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_user_dialogue_events_scene_id ON user_dialogue_events(scene_id)")
    }
}

/**
 * 数据库迁移 v8 → v9（单聊记忆一致性改造）
 * - 新建 memory_change_log（append-only 变更日志：perception/事件旧值 + 批次锚点），
 *   对应 Agent Memory v2 的日志副表，支撑撤回时旧值回滚。
 * - chat_summary_info 加 source_hash（异步总结版本戳，晚到结果校验用，可空无 DEFAULT）。
 * - user_dialogue_events 加 status（ACTIVE/SUPERSEDED，实体声明了 defaultValue="'ACTIVE'"，
 *   故 SQL 带 DEFAULT 'ACTIVE'）与 variant_index（可空无 DEFAULT，事件归属的变体下标）。
 *
 * 约定同前：列与实体声明逐字对应（可空性、DEFAULT），索引名与 Room 自动生成名一致，
 * 不触碰既有行数据，CREATE 不触碰既有行，旧备份恢复缺表自动跳过。
 */
val MIGRATION_8_9_MEMORY_CONSISTENCY = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS memory_change_log (
                log_id TEXT NOT NULL,
                role_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                scene_id TEXT,
                table_name TEXT NOT NULL,
                target_id TEXT NOT NULL,
                op TEXT NOT NULL,
                old_value TEXT,
                new_value TEXT,
                source_history_id TEXT,
                batch_id TEXT,
                created_at INTEGER NOT NULL,
                PRIMARY KEY(log_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_change_log_role_id_user_id_scene_id ON memory_change_log(role_id, user_id, scene_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_memory_change_log_source_history_id ON memory_change_log(source_history_id)")
        db.execSQL("ALTER TABLE chat_summary_info ADD COLUMN source_hash TEXT")
        db.execSQL("ALTER TABLE user_dialogue_events ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'")
        db.execSQL("ALTER TABLE user_dialogue_events ADD COLUMN variant_index INTEGER")
    }
}

/**
 * 数据库迁移 v9 → v10（单聊角色实时状态表）
 * 新建 role_live_state：每 role_id+user_id+scene_id 一行当前态（强状态），
 * fields_json 存全部状态字段（角色名为只读锚点，其余可随剧情改写）；
 * 历史版本写入 memory_change_log（table_name=role_live_state），撤回按旧值回滚。
 *
 * 约定同前：列与实体声明逐字对应（可空性、无 DEFAULT），索引名与 Room 自动生成名一致，
 * 只 CREATE 不触碰既有行。
 */
val MIGRATION_9_10_ROLE_LIVE_STATE = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS role_live_state (
                state_id TEXT NOT NULL,
                role_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                scene_id TEXT NOT NULL,
                fields_json TEXT NOT NULL,
                batch_id TEXT,
                source_history_id TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(state_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS index_role_live_state_role_id_user_id_scene_id ON role_live_state(role_id, user_id, scene_id)")
    }
}
