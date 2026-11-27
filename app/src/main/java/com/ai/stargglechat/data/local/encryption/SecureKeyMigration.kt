//// data/local/encryption/SecureKeyMigration.kt （已废弃，company_info 表已由云服务端接管）
//package com.ai.stargglechat.data.local.encryption
//
//import android.util.Log
//import com.ai.stargglechat.data.local.AppDatabase
//
///**
// * 一次性迁移：将 company_info 表中的明文 API Key 迁移到 EncryptedSharedPreferences。
// * 已废弃：company_info 表已移除，运营商管理由云服务端接管。
// */
//object SecureKeyMigration {
//    private const val TAG = "SecureKeyMigration"
//    private const val MIGRATION_DONE_KEY = "api_key_migration_v1_done"
//
//    suspend fun migrateIfNeeded(database: AppDatabase) {
//        // company_info 表已废弃，跳过迁移
//    }
//}
