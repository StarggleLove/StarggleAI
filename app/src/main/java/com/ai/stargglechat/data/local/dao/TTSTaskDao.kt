// data/local/dao/TTSTaskDao.kt
package com.ai.stargglechat.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.ai.stargglechat.data.local.entity.RoleTTSVoiceEntity
import com.ai.stargglechat.data.local.entity.TTSTaskEntity

@Dao
interface TTSTaskDao {
    @Query("SELECT * FROM tts_task WHERE task_id = :taskId")
    suspend fun getById(taskId: String): TTSTaskEntity?

    @Query("SELECT task_id, user_id, role_id, message_id, text_hash, text_content, voice_provider, voice_id, audio_format, audio_url, status, error_msg, created_at, completed_at FROM tts_task WHERE text_hash = :hash AND status = 'completed' AND user_id = :userId ORDER BY created_at DESC LIMIT 1")
    suspend fun getCachedTask(hash: String, userId: String): TTSTaskEntity?

    @Query("SELECT audio_data FROM tts_task WHERE task_id = :taskId")
    suspend fun getAudioData(taskId: String): ByteArray?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: TTSTaskEntity)

    @Update
    suspend fun update(task: TTSTaskEntity)
}

@Dao
interface RoleTTSVoiceDao {
    @Query("SELECT * FROM role_tts_voice WHERE role_id = :roleId LIMIT 1")
    suspend fun getByRoleId(roleId: String): RoleTTSVoiceEntity?

    @Insert
    suspend fun insert(voice: RoleTTSVoiceEntity)

    @Update
    suspend fun update(voice: RoleTTSVoiceEntity)

    @Query("DELETE FROM role_tts_voice WHERE id = :id")
    suspend fun deleteById(id: Int)
}