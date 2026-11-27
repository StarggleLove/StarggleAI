import com.ai.stargglechat.data.local.dao.RoleTTSVoiceDao
import com.ai.stargglechat.data.local.dao.TTSTaskDao
import com.ai.stargglechat.data.local.entity.RoleTTSVoiceEntity
import com.ai.stargglechat.data.local.entity.TTSTaskEntity

class TTSTaskRepository(private val dao: TTSTaskDao) {
    suspend fun getCachedTask(hash: String, userId: String) = dao.getCachedTask(hash, userId)
    suspend fun create(task: TTSTaskEntity) = dao.insert(task)
    suspend fun update(task: TTSTaskEntity) = dao.update(task)
}

class RoleTTSVoiceRepository(private val dao: RoleTTSVoiceDao) {
    suspend fun getByRoleId(roleId: String) = dao.getByRoleId(roleId)
    suspend fun save(voice: RoleTTSVoiceEntity) = dao.insert(voice)
    suspend fun update(voice: RoleTTSVoiceEntity) = dao.update(voice)
    suspend fun delete(id: Int) = dao.deleteById(id)
}