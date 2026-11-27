package com.ai.stargglechat.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import com.ai.stargglechat.data.local.entity.AppMetaEntity

@Dao
interface AppMetaDao {

    @Query("SELECT meta_value FROM app_meta WHERE meta_key = :key")
    suspend fun get(key: String): String?

    @Query("SELECT * FROM app_meta")
    suspend fun getAll(): List<AppMetaEntity>

    @Query("INSERT OR REPLACE INTO app_meta (meta_key, meta_value) VALUES (:key, :value)")
    suspend fun put(key: String, value: String)

    @Query("DELETE FROM app_meta WHERE meta_key = :key")
    suspend fun delete(key: String): Int
}
