package com.ai.stargglechat.config

import com.ai.stargglechat.config.ServerConfig.AsyncPurpose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分路配置页的清单必须与路由键一一对应：
 * 多一条会显示无效选项，少一条会让某一路无法配置模型。
 */
class ModelPurposeCatalogTest {

    @Test
    fun `catalog covers main and all fifteen async purposes exactly once`() {
        val expected = buildSet {
            add(ServerConfig.PURPOSE_MAIN)
            add(AsyncPurpose.SUMMARIZE_REPLY)
            add(AsyncPurpose.CONVERSATION_MEMORY)
            add(AsyncPurpose.WORLD_FOUNDATION)
            add(AsyncPurpose.MEMORY_SUMMARY)
            add(AsyncPurpose.DIRECTOR_OUTLINE)
            add(AsyncPurpose.DIRECTOR_PREVIEW)
            add(AsyncPurpose.DIRECTOR_REVIEW)
            add(AsyncPurpose.ACTOR_SCHEMES)
            add(AsyncPurpose.CHARACTER_SNAPSHOT)
            add(AsyncPurpose.MEMORY_INDEX)
            add(AsyncPurpose.WORLD_RECONCILE)
            add(AsyncPurpose.NPC_RECONCILE)
            add(AsyncPurpose.GENERIC_CHAT)
            add(AsyncPurpose.DUNGEON_DESIGN)
            add(AsyncPurpose.WORLD_OUTLINE_DESIGN)
        }
        val actual = ModelPurposeCatalog.all.map { it.purpose }

        assertEquals(16, actual.size)
        assertEquals("catalog must not contain duplicate purposes", 16, actual.toSet().size)
        assertEquals(expected, actual.toSet())
    }

    @Test
    fun `free adventure keeps only main and turn director`() {
        assertEquals(2, ModelPurposeCatalog.freeAdventure.size)
        assertEquals(
            setOf(ServerConfig.PURPOSE_MAIN, AsyncPurpose.DIRECTOR_PREVIEW),
            ModelPurposeCatalog.freeAdventure.map { it.purpose }.toSet()
        )
        assertEquals(
            2,
            ModelPurposeCatalog.freeAdventureGroups.sumOf { it.second.size }
        )
    }

    @Test
    fun `every entry is renderable and grouped exactly once`() {
        ModelPurposeCatalog.all.forEach { entry ->
            assertTrue("title must not be blank: ${entry.purpose}", entry.title.isNotBlank())
            assertTrue("description must not be blank: ${entry.purpose}", entry.description.isNotBlank())
            assertTrue("group must not be blank: ${entry.purpose}", entry.group.isNotBlank())
        }
        assertEquals(
            "groups must cover every entry exactly once",
            ModelPurposeCatalog.all.size,
            ModelPurposeCatalog.groups.sumOf { it.second.size }
        )
    }
}
