// data/local/AppDatabase.kt
package com.ai.stargglechat.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.ai.stargglechat.data.local.dao.AiModelInfoDao
import com.ai.stargglechat.data.local.dao.AppMetaDao
import com.ai.stargglechat.data.local.dao.AiPurposeModelDao
import com.ai.stargglechat.data.local.dao.AiSwitchDao
import com.ai.stargglechat.data.local.dao.ChatSummaryInfoDao
import com.ai.stargglechat.data.local.dao.CompanyInfoDao
import com.ai.stargglechat.data.local.dao.EmotionVectorInfoDao
import com.ai.stargglechat.data.local.dao.LorebookDao
import com.ai.stargglechat.data.local.dao.LorebookEntryDao
import com.ai.stargglechat.data.local.dao.MemoryChangeLogDao
import com.ai.stargglechat.data.local.dao.RoleCardDao
import com.ai.stargglechat.data.local.dao.RoleLiveStateDao
import com.ai.stargglechat.data.local.dao.RoleCardSceneDao
import com.ai.stargglechat.data.local.dao.RoleTTSVoiceDao
import com.ai.stargglechat.data.local.dao.RoomCardDao
import com.ai.stargglechat.data.local.dao.RoomCardSceneDao
import com.ai.stargglechat.data.local.dao.RoomDialogueEventDao
import com.ai.stargglechat.data.local.dao.RoomDialogueHistoryDao
import com.ai.stargglechat.data.local.dao.RoomDialogueHistorySummaryDao
import com.ai.stargglechat.data.local.dao.RoomMemberDao
import com.ai.stargglechat.data.local.dao.UserDialogueHistoryDao
import com.ai.stargglechat.data.local.dao.UserDialogueEventDao
import com.ai.stargglechat.data.local.dao.UserDialogueHistorySummaryDao
import com.ai.stargglechat.data.local.dao.UserInfoDao
import com.ai.stargglechat.data.local.dao.UserPossibleDialogueDao
import com.ai.stargglechat.data.local.dao.TTSTaskDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMapDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMapEquipDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMapItemDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMapMonsterDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMapPowerDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMapRoleInfoDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMonsterSceneStateDao
import com.ai.stargglechat.data.local.dao.adventure.RoomMapRoleMemoryDao
import com.ai.stargglechat.data.local.dao.adventure.RoomRagIndexDao
import com.ai.stargglechat.data.local.dao.adventure.EntityEventMemoryDao
import com.ai.stargglechat.data.local.dao.adventure.ForeshadowingDao
import com.ai.stargglechat.data.local.dao.adventure.RoomAdventureSnapshotDao
import com.ai.stargglechat.data.local.dao.adventure.RoomRoleTaskDao
import com.ai.stargglechat.data.local.dao.adventure.ActorSchemeDao
import com.ai.stargglechat.data.local.dao.adventure.DungeonDao
import com.ai.stargglechat.data.local.dao.adventure.GoldenFingerDao
import com.ai.stargglechat.data.local.dao.adventure.WorldOutlineDao
import com.ai.stargglechat.data.local.entity.AiModelInfoEntity
import com.ai.stargglechat.data.local.entity.AppMetaEntity
import com.ai.stargglechat.data.local.entity.AiPurposeModelEntity
import com.ai.stargglechat.data.local.entity.AiSwitchEntity
import com.ai.stargglechat.data.local.entity.ChatSummaryInfoEntity
import com.ai.stargglechat.data.local.entity.CompanyInfoEntity
import com.ai.stargglechat.data.local.entity.LorebookEntity
import com.ai.stargglechat.data.local.entity.LorebookEntryEntity
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleLiveStateEntity
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import com.ai.stargglechat.data.local.entity.RoomCardEntity
import com.ai.stargglechat.data.local.entity.RoomCardSceneEntity
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.RoomDialogueHistorySummaryEntity
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistorySummaryEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.local.entity.UserPossibleDialogueEntity
import com.ai.stargglechat.data.local.entity.TTSTaskEntity
import com.ai.stargglechat.data.local.entity.RoleTTSVoiceEntity
import com.ai.stargglechat.data.local.entity.EmotionVectorInfoEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomAdventureSnapshotEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapEquipEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapItemEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapMonsterEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapPowerEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleInfoEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleMemoryEntity
import com.ai.stargglechat.data.local.entity.adventure.EntityEventMemoryEntity
import com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomRagIndexEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity
import com.ai.stargglechat.data.local.entity.RoomDialogueEventEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomMonsterSceneStateEntity
import com.ai.stargglechat.data.local.entity.adventure.ActorSchemeEntity
import com.ai.stargglechat.data.local.entity.adventure.AdventureDungeonEntity
import com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity
import com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity

/**
 * Room 数据库类（单例）
 * 包含所有实体和 DAO 的注册，以及版本管理。
 */
@Database(
    entities = [
        // 基础实体
        AiModelInfoEntity::class,
        AppMetaEntity::class,
        AiPurposeModelEntity::class,
        AiSwitchEntity::class,
        ChatSummaryInfoEntity::class,
        CompanyInfoEntity::class,
        LorebookEntity::class,
        LorebookEntryEntity::class,
        RoleCardEntity::class,
        RoleCardSceneEntity::class,
        RoomCardEntity::class,
        RoomCardSceneEntity::class,
        RoomDialogueHistoryEntity::class,
        RoomDialogueHistorySummaryEntity::class,
        RoomMemberEntity::class,
        UserDialogueHistoryEntity::class,
        UserDialogueHistorySummaryEntity::class,
        UserDialogueEventEntity::class,
        MemoryChangeLogEntity::class,
        RoleLiveStateEntity::class,
        UserInfoEntity::class,
        UserPossibleDialogueEntity::class,
        TTSTaskEntity::class,
        RoleTTSVoiceEntity::class,
        EmotionVectorInfoEntity::class,
        // 冒险模式实体
        RoomAdventureSnapshotEntity::class,
        RoomMapEntity::class,
        RoomMapPowerEntity::class,
        RoomMapMonsterEntity::class,
        RoomMapItemEntity::class,
        RoomMapEquipEntity::class,

        RoomMapRoleInfoEntity::class,
        RoomMapRoleMemoryEntity::class,
        RoomRagIndexEntity::class,
        EntityEventMemoryEntity::class,
        RoomRoleTaskEntity::class,
        ForeshadowingEntity::class,
        ActorSchemeEntity::class,
        AdventureDungeonEntity::class,
        AdventureGoldenFingerEntity::class,
        AdventureWorldOutlineEntity::class,
        // 事件日志实体
        RoomDialogueEventEntity::class,
        RoomMonsterSceneStateEntity::class
    ],
    // version=10：新增 role_live_state（单聊角色实时状态表，强状态单行当前态），
    // 通过 MIGRATION_9_10_ROLE_LIVE_STATE 保留既有用户数据
    // （同 version 改实体会触发 identity hash 崩溃，必须 bump）。
    version = 10,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    // ========== 基础 DAO 声明 ==========
    abstract fun aiModelInfoDao(): AiModelInfoDao
    abstract fun appMetaDao(): AppMetaDao
    abstract fun aiPurposeModelDao(): AiPurposeModelDao
    abstract fun aiSwitchDao(): AiSwitchDao
    abstract fun companyInfoDao(): CompanyInfoDao
    abstract fun chatSummaryInfoDao(): ChatSummaryInfoDao
    abstract fun roleCardDao(): RoleCardDao
    abstract fun roleCardSceneDao(): RoleCardSceneDao
    abstract fun roomCardDao(): RoomCardDao
    abstract fun roomCardSceneDao(): RoomCardSceneDao
    abstract fun roomDialogueHistoryDao(): RoomDialogueHistoryDao
    abstract fun roomDialogueEventDao(): RoomDialogueEventDao
    abstract fun roomDialogueHistorySummaryDao(): RoomDialogueHistorySummaryDao
    abstract fun roomMemberDao(): RoomMemberDao
    abstract fun userDialogueHistoryDao(): UserDialogueHistoryDao
    abstract fun userDialogueHistorySummaryDao(): UserDialogueHistorySummaryDao
    abstract fun userDialogueEventDao(): UserDialogueEventDao
    abstract fun memoryChangeLogDao(): MemoryChangeLogDao
    abstract fun roleLiveStateDao(): RoleLiveStateDao
    abstract fun userInfoDao(): UserInfoDao
    abstract fun userPossibleDialogueDao(): UserPossibleDialogueDao
    abstract fun ttsTaskDao(): TTSTaskDao
    abstract fun roleTTSVoiceDao(): RoleTTSVoiceDao
    abstract fun emotionVectorInfoDao(): EmotionVectorInfoDao
    abstract fun lorebookDao(): LorebookDao
    abstract fun lorebookEntryDao(): LorebookEntryDao

    // ========== 冒险模式 DAO 声明 ==========
    abstract fun roomAdventureSnapshotDao(): RoomAdventureSnapshotDao
    abstract fun roomMapDao(): RoomMapDao
    abstract fun roomMapPowerDao(): RoomMapPowerDao
    abstract fun roomMapMonsterDao(): RoomMapMonsterDao
    abstract fun roomMapItemDao(): RoomMapItemDao
    abstract fun roomMapEquipDao(): RoomMapEquipDao
    abstract fun roomMapRoleInfoDao(): RoomMapRoleInfoDao
    abstract fun roomMapRoleMemoryDao(): RoomMapRoleMemoryDao
    abstract fun roomRagIndexDao(): RoomRagIndexDao
    abstract fun entityEventMemoryDao(): EntityEventMemoryDao
    abstract fun foreshadowingDao(): ForeshadowingDao
    abstract fun actorSchemeDao(): ActorSchemeDao
    abstract fun dungeonDao(): DungeonDao
    abstract fun goldenFingerDao(): GoldenFingerDao
    abstract fun worldOutlineDao(): WorldOutlineDao
    abstract fun roomMonsterSceneStateDao(): RoomMonsterSceneStateDao
    abstract fun roomRoleTaskDao(): RoomRoleTaskDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * 获取 AppDatabase 单例。
         * 使用双重检查锁定保证线程安全。
         */
        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(context: Context): AppDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "starggle_chat_db"
            )
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4_PURPOSE_MODEL, MIGRATION_4_5_LOREBOOK_CARD_V2, MIGRATION_5_6_DIALOGUE_VARIANTS, MIGRATION_6_7_APP_META, MIGRATION_7_8_USER_EVENTS, MIGRATION_8_9_MEMORY_CONSISTENCY, MIGRATION_9_10_ROLE_LIVE_STATE)
                // 仅作为 v1→2 的旧版逃生口：已注册的 2→3 若校验失败会抛异常，不会被静默清库
                .fallbackToDestructiveMigration(true)
                .build()
        }
    }
}
