package com.sanchitb.boardgame

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sanchitb.boardgame.service.GameCatalogService
import com.sanchitb.boardgame.service.GamePresentation
import com.sanchitb.boardgame.service.labelFromKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The x- keys of board-game-record as they come out of the catalog. */
class GamePresentationTest {

    private val mapper: ObjectMapper = jacksonObjectMapper()
    private val catalog = GameCatalogService(mapper).also { it.init() }

    private fun presentation(json: String, slug: String = "new-game") =
        GamePresentation.from(slug, mapper.readTree(json))

    @Test
    fun `names come from the schema title`() {
        assertEquals("King of New York", catalog.gameSummary("king-of-new-york").displayName)
        assertEquals("Next Station: Tokyo", catalog.gameSummary("next-station-tokyo").displayName)
        assertEquals("Viticulture", catalog.gameSummary("viticulture").displayName)
    }

    @Test
    fun `flags and years come from the schemas`() {
        assertTrue(catalog.gameSummary("codenames").supportsTeams)
        assertTrue(catalog.gameSummary("coup").supportsElimination)
        assertTrue(catalog.gameSummary("hanabi").isCooperative)
        assertFalse(catalog.gameSummary("catan").isCooperative)
        assertEquals(2021, catalog.gameSummary("canvas").yearPublished)
        // From the folder name, coup.2012.
        assertEquals(2012, catalog.gameSummary("coup").yearPublished)
        assertNull(catalog.gameSummary("catan").yearPublished)
    }

    @Test
    fun `canvas needs exactly four of its variants`() {
        val canvas = catalog.gameSummary("canvas")
        assertEquals(4, canvas.requiredVariantCount)
        assertEquals(12, canvas.variants.size)
        assertNull(catalog.gameSummary("catan").requiredVariantCount)
    }

    @Test
    fun `fields carry labels and groups`() {
        val canvas = catalog.gameSummary("canvas").endStateFields.associateBy { it.key }
        assertEquals("Red", canvas.getValue("painting_2_red").label)
        assertEquals("Painting 2", canvas.getValue("painting_2_red").group)
        assertEquals("Master Artist", canvas.getValue("ach_47_points").label)
        assertEquals("Red Ribbons", canvas.getValue("red_ribbons").label)
        assertNull(canvas.getValue("red_ribbons").group)
        val bunny = catalog.gameSummary("bunny-kingdom").endStateFields.associateBy { it.key }
        assertEquals("Victory Points", bunny.getValue("vp").label)
        assertEquals("Fief VP", bunny.getValue("fief_vp").label)
    }

    @Test
    fun `achievements keep their condition as plain JSON`() {
        val canvas = catalog.gameSummary("canvas").achievements
        assertEquals(9, canvas.size)
        assertEquals(
            mapOf("type" to "integer_at_least", "key" to "score", "value" to 40),
            canvas.single { it.slug == "ach_40_points" }.condition,
        )
        val nested = canvas.single { it.slug == "ach_all_conditions" }.condition
        assertEquals("any_of", nested["type"])
        assertEquals(3, (nested["conditions"] as List<*>).size)
        assertEquals(emptyList<Any>(), catalog.gameSummary("catan").achievements)
    }

    @Test
    fun `a schema without x- keys still gives a usable game`() {
        val bare = presentation("{}")
        assertEquals("New Game", bare.displayName)
        assertNull(bare.yearPublished)
        assertFalse(bare.supportsTeams || bare.supportsElimination || bare.isCooperative)
        assertNull(bare.requiredVariantCount)
        assertTrue(bare.achievements.isEmpty())
        assertEquals("Dev Card VP", bare.label("dev_card_vp"))
        assertNull(bare.group("dev_card_vp"))
        assertEquals("VP", labelFromKey("vp"))
    }

    @Test
    fun `x-display-name wins over the title`() {
        val json = """{"title": "Plain — Base", "x-display-name": "Fancy!"}"""
        assertEquals("Fancy!", presentation(json).displayName)
    }

    @Test
    fun `malformed keys are ignored and unknown condition types pass through`() {
        val game = presentation(
            """
            {
              "x-display-name": 7,
              "x-field-labels": {"vp": ["no"], "gold": "Coins"},
              "x-field-groups": "nope",
              "x-required-variant-count": "four",
              "x-achievements": [
                {"slug": "ach_bad"},
                {"slug": "ach_new", "name": "New", "condition": {"type": "moon_phase", "phase": null}}
              ]
            }
            """.trimIndent(),
        )
        assertEquals("New Game", game.displayName)
        assertEquals("VP", game.label("vp"))
        assertEquals("Coins", game.label("gold"))
        assertNull(game.requiredVariantCount)
        val achievement = game.achievements.single()
        assertEquals("ach_new", achievement.slug)
        assertEquals("", achievement.description)
        assertEquals(mapOf("type" to "moon_phase", "phase" to null), achievement.condition)
    }
}
