// data/local/dao/UserPossibleDialogueDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.*
import com.ai.stargglechat.data.local.entity.UserPossibleDialogueEntity

@Dao
interface UserPossibleDialogueDao {

    @Query("SELECT * FROM user_possible_dialogue WHERE user_possible_dialogue_id = :id")
    suspend fun getById(id: String): UserPossibleDialogueEntity?

    @Query("SELECT * FROM user_possible_dialogue WHERE history_id = :historyId")
    suspend fun getByHistoryId(historyId: String): UserPossibleDialogueEntity?

    @Query("SELECT * FROM user_possible_dialogue WHERE role_id = :roleId AND user_id = :userId ORDER BY created_at DESC LIMIT 1")
    suspend fun getByRoleAndUser(roleId: String, userId: String): UserPossibleDialogueEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(dialogue: UserPossibleDialogueEntity)

    @Update
    suspend fun update(dialogue: UserPossibleDialogueEntity)

    @Query("DELETE FROM user_possible_dialogue WHERE user_possible_dialogue_id = :id")
    suspend fun deleteById(id: String): Int
}