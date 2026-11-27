package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务去重规范化 + 列表去重：针对日志实测的两对近重复约定——
 * 「周末与阿凯的饭局」/「周末与阿凯饭局」（名键折叠）、
 * 「阿凯留宿安排」/「与阿凯留宿约定」（名键不够，靠描述键兜底）。
 */
class TaskNameDedupTest {

    // ==================== normalizeTaskDedupKey ====================

    @Test
    fun `name key collapses 的-diff pair`() {
        assertEquals(
            normalizeTaskDedupKey("周末与阿凯的饭局"),
            normalizeTaskDedupKey("周末与阿凯饭局")
        )
    }

    @Test
    fun `desc key collapses pair whose desc differs only by punctuation`() {
        // 「阿凯留宿安排」vs「与阿凯留宿约定」名键不同（安排/约定），但描述去掉标点后逐字相同
        assertEquals(
            normalizeTaskDedupKey("琴儿邀请阿凯留宿，阿凯同意，睡客房，明天一起打游戏"),
            normalizeTaskDedupKey("琴儿邀请阿凯留宿，阿凯同意睡客房，明天一起打游戏")
        )
    }

    @Test
    fun `name key keeps distinct agreements apart`() {
        // 「周六阿伟来家吃饭」vs「周六阿凯来家吃饭」不是同一约定，不可折叠
        assertNotEquals(
            normalizeTaskDedupKey("周六阿伟来家吃饭"),
            normalizeTaskDedupKey("周六阿凯来家吃饭")
        )
    }

    @Test
    fun `blank returns empty`() {
        assertEquals("", normalizeTaskDedupKey(null))
        assertEquals("", normalizeTaskDedupKey(""))
        assertEquals("", normalizeTaskDedupKey("   "))
        assertEquals("", normalizeTaskDedupKey("，。！"))
    }

    // ==================== dedupeTasks ====================

    private fun task(id: String, name: String, desc: String? = null, type: String = "约定") =
        RoomRoleTaskEntity(
            taskId = id, roomId = "room", sceneId = "scene", roleId = "user",
            taskName = name, taskType = type, taskDesc = desc
        )

    @Test
    fun `dedupe keeps first of 的-diff name pair`() {
        val result = dedupeTasks(listOf(
            task("1", "周末与阿凯的饭局", "琴儿与阿凯约定周末一起吃饭"),
            task("2", "周末与阿凯饭局", "琴儿与阿凯约定周末一起吃饭")
        ))
        assertEquals(1, result.size)
        assertEquals("1", result[0].taskId)
    }

    @Test
    fun `dedupe collapses same desc even when names drift`() {
        val result = dedupeTasks(listOf(
            task("1", "阿凯留宿安排", "琴儿邀请阿凯留宿，阿凯同意睡客房，明天一起打游戏"),
            task("2", "与阿凯留宿约定", "琴儿邀请阿凯留宿，阿凯同意睡客房，明天一起打游戏")
        ))
        assertEquals(1, result.size)
        assertEquals("1", result[0].taskId)
    }

    @Test
    fun `dedupe keeps distinct agreements with similar name but different desc`() {
        val result = dedupeTasks(listOf(
            task("1", "周六阿伟来家吃饭", "琴儿与阿伟约定周六晚上六点来家里吃饭"),
            task("2", "周六阿凯来家吃饭", "琴儿与阿凯约定周六晚上六点来家里吃饭")
        ))
        assertEquals(2, result.size)
    }

    @Test
    fun `dedupe is stable and order-preserving for unique tasks`() {
        val result = dedupeTasks(listOf(
            task("1", "与阿凯开黑约定", "琴儿提议与阿凯一起打游戏"),
            task("2", "周六阿伟来家吃饭", "琴儿与阿伟约定周六晚上六点来家里吃饭"),
            task("3", "阿凯留宿安排", "琴儿邀请阿凯留宿，阿凯同意睡客房，明天一起打游戏")
        ))
        assertEquals(listOf("1", "2", "3"), result.map { it.taskId })
    }
}
