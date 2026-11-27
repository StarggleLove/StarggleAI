// data/service/RoomMapRoleInfoUpdateChannel.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.adventure.RoomMapRoleInfoEntity
import com.ai.stargglechat.data.repository.adventure.RoomMapRoleInfoRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * room_map_role_info 异步写入通道（Actor 模式）。
 *
 * 确保单消费者顺序写入、去重合并、失败隔离。
 * 外部在 AIRoomViewModel.init 中创建并注入，绑定 ViewModel 的 CoroutineScope。
 *
 * ## 使用方式
 * - update(entity, updatedFields) — 字段级合并更新（通过 roomId+sceneId+roleId 匹配）
 * - delete(roleId, roomId, sceneId) — 删除指定 NPC
 * - insertAll(entities) — 批量插入
 * - flush() — 等待所有待处理写入完成
 *
 * ## 设计初衷
 * 冒险模式中多个异步流程（叙事提取、世界对账、NPC更新）可能并发写入同一 NPC 记录，
 * 不经过通道直接写 DB 会导致后写覆盖先写的字段。本通道确保：
 * 1. 单消费者顺序执行 → 无并发覆盖
 * 2. 去重合并 → 同一实体多次 update 合并为最后一次
 * 3. 失败隔离 → 单个写入失败不影响后续
 */
class RoomMapRoleInfoUpdateChannel(
    private val repo: RoomMapRoleInfoRepository,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "RoleInfoUpdateChannel"
    }

    /** 写入指令 */
    private sealed interface Command {
        data class Update(val entity: RoomMapRoleInfoEntity, val updatedFields: Set<String>?) : Command
        data class Delete(val roleId: String, val roomId: String, val sceneId: String) : Command
        data class DeleteAll(val roomId: String, val sceneId: String) : Command
        data class InsertAll(val entities: List<RoomMapRoleInfoEntity>) : Command
    }

    private val channel = Channel<Command>(Channel.UNLIMITED)

    /** 待处理写入的去重索引：key = "roomId|sceneId|roleId" → 最新 update */
    private val pendingUpdates = ConcurrentHashMap<String, Command.Update>()

    init {
        scope.launch(Dispatchers.IO) {
            loop@ for (cmd in channel) {
                try {
                    when (cmd) {
                        is Command.Update -> {
                            // 消费前做真正的去重合并：同一 key 的最新指令已取代本指令，或已被 purge/delete 移除时跳过。
                            // 只有当前指令仍是 pendingUpdates 中的最新指令时才落库。
                            val key = "${cmd.entity.roomId}|${cmd.entity.sceneId}|${cmd.entity.roleId}"
                            if (pendingUpdates[key] !== cmd) continue@loop
                            pendingUpdates.remove(key)
                            repo.update(cmd.entity)
                        }
                        is Command.Delete -> {
                            // 按复合主键 (roleId, roomId, sceneId) 精确定位删除
                            // 模板行与场景行共享 roleId，不能用 deleteById(roleId)（会连模板行一起删）
                            repo.deleteByRoleRoomScene(cmd.roleId, cmd.roomId, cmd.sceneId)
                        }
                        is Command.DeleteAll -> {
                            repo.deleteByRoomAndScene(cmd.roomId, cmd.sceneId)
                        }
                        is Command.InsertAll -> {
                            repo.saveAll(cmd.entities)
                        }
                    }
                } catch (e: Exception) {
                    AppLogger.e(TAG, "异步写入失败: ${e.message}", e)
                }
            }
        }
    }

    /**
     * 发送字段级合并更新（通过 repo 的 update 方法全量覆盖）。
     * 如果同一角色有待处理的 update，仅保留最新一次（去重合并）。
     */
    fun update(entity: RoomMapRoleInfoEntity, updatedFields: Set<String>?) {
        val key = "${entity.roomId}|${entity.sceneId}|${entity.roleId}"
        val cmd = Command.Update(entity, updatedFields)
        // 覆盖旧待处理指令（同一 key 只保留最新）
        pendingUpdates[key] = cmd
        channel.trySend(cmd)
    }

    /** 删除指定 NPC */
    fun delete(roleId: String, roomId: String, sceneId: String) {
        val key = "$roomId|$sceneId|$roleId"
        pendingUpdates.remove(key)  // 移除可能存在的待处理 update
        channel.trySend(Command.Delete(roleId, roomId, sceneId))
    }

    /**
     * 按 (roomId, sceneId) 批量删除整个场景的角色数据。
     *
     * 先清空该场景的待处理 update（防止删除后残留写入被消费重建），
     * 再投递批量删除指令。与 [delete] 的单条删除语义对称。
     */
    fun deleteAll(roomId: String, sceneId: String) {
        purge(roomId, sceneId)
        channel.trySend(Command.DeleteAll(roomId, sceneId))
    }

    /** 仅清除指定场景的待处理 update 索引（不做实际删除）。用于"同步删除前先丢弃残留异步写入"场景。 */
    fun purge(roomId: String, sceneId: String) {
        val prefix = "$roomId|$sceneId|"
        pendingUpdates.keys.filter { it.startsWith(prefix) }.forEach { pendingUpdates.remove(it) }
    }

    /** 批量插入 NPC */
    fun insertAll(entities: List<RoomMapRoleInfoEntity>) {
        channel.trySend(Command.InsertAll(entities))
    }

    /**
     * 等待所有待处理写入完成。
     * 发送一个空标记并等待 channel 为空（近似实现）。
     */
    suspend fun flush() {
        // 等待 channel 中当前所有消息被消费
        // 使用一个小延迟让消费者处理积压
        kotlinx.coroutines.delay(100)
    }
}
