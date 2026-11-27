// TTSPlayer.kt
import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

// TTSPlayer.kt
object TTSPlayer {
    private var mediaPlayer: MediaPlayer? = null
    private var currentPlayingMessageId: String? = null
    private var currentTempFile: File? = null

    enum class PlayState { IDLE, LOADING, PLAYING, ERROR }

    private val _playStateMap = mutableMapOf<String, MutableStateFlow<PlayState>>()

    fun getPlayStateFlow(messageId: String): StateFlow<PlayState> {
        return _playStateMap.getOrPut(messageId) { MutableStateFlow(PlayState.IDLE) }.asStateFlow()
    }

    fun setErrorState(messageId: String) {
        _playStateMap[messageId]?.value = PlayState.ERROR
    }

    fun setLoadingState(messageId: String) {
        _playStateMap.getOrPut(messageId) { MutableStateFlow(PlayState.IDLE) }.value = PlayState.LOADING
    }

    suspend fun play(context: Context, messageId: String, audioBytes: ByteArray) {
        stop() // 停止之前可能正在播放的音频

        currentPlayingMessageId = messageId
        _playStateMap[messageId]?.value = PlayState.LOADING

        val tempFile = File(context.cacheDir, "tts_${System.currentTimeMillis()}.mp3")
        currentTempFile = tempFile

        try {
            withContext(Dispatchers.IO) {
                tempFile.writeBytes(audioBytes)
            }
        } catch (e: Exception) {
            _playStateMap[messageId]?.value = PlayState.ERROR
            tempFile.delete()
            currentTempFile = null
            return
        }

        mediaPlayer = MediaPlayer().apply {
            setDataSource(tempFile.absolutePath)
            setOnCompletionListener {
                _playStateMap[messageId]?.value = PlayState.IDLE
                cleanup(messageId)
            }
            setOnErrorListener { _, _, _ ->
                _playStateMap[messageId]?.value = PlayState.ERROR
                cleanup(messageId)
                true
            }
            prepareAsync()
            setOnPreparedListener {
                _playStateMap[messageId]?.value = PlayState.PLAYING
                start()
            }
        }
    }

    fun stop() {
        currentPlayingMessageId?.let { id ->
            _playStateMap[id]?.value = PlayState.IDLE
        }
        mediaPlayer?.apply {
            if (isPlaying) stop()
            release()
        }
        mediaPlayer = null
        cleanupTempFile()
        currentPlayingMessageId = null
    }

    private fun cleanup(messageId: String) {
        mediaPlayer?.release()
        mediaPlayer = null
        cleanupTempFile()
        currentPlayingMessageId = null
    }

    private fun cleanupTempFile() {
        currentTempFile?.delete()
        currentTempFile = null
    }

    fun getCurrentPlayingMessageId(): String? = currentPlayingMessageId

    /**
     * 清除指定消息 ID 的状态流，避免内存泄漏。
     * 可在界面销毁时调用，但通常保留状态流也不会有大问题，这里提供可选清理方法。
     */
    fun clearPlayState(messageId: String) {
        _playStateMap.remove(messageId)
    }

    /**
     * 清除所有状态流（一般不需要，但提供灵活性）。
     */
    fun clearAllPlayStates() {
        _playStateMap.clear()
    }
}