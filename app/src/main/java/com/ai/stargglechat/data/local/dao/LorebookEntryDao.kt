// data/local/dao/LorebookEntryDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.LorebookEntryEntity

@Dao
interface LorebookEntryDao {

    @Query("SELECT * FROM lorebook_entry WHERE entry_id = :entryId")
    suspend fun getByEntryId(entryId: String): LorebookEntryEntity?

    @Query("SELECT * FROM lorebook_entry WHERE lorebook_id IN (:lorebookIds)")
    suspend fun getByLorebookIds(lorebookIds: List<String>): List<LorebookEntryEntity>

    @Query("SELECT COUNT(*) FROM lorebook_entry WHERE lorebook_id = :lorebookId")
    suspend fun countByLorebookId(lorebookId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: LorebookEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<LorebookEntryEntity>)

    @Update
    suspend fun update(entry: LorebookEntryEntity)

    @Query("DELETE FROM lorebook_entry WHERE entry_id = :entryId")
    suspend fun deleteById(entryId: String): Int

    @Query("DELETE FROM lorebook_entry WHERE lorebook_id = :lorebookId")
    suspend fun deleteByLorebookId(lorebookId: String): Int
}
