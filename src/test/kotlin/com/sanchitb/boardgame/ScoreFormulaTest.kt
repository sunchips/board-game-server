package com.sanchitb.boardgame

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sanchitb.boardgame.service.GameCatalogService
import com.sanchitb.boardgame.service.gameScoreFormula
import com.sanchitb.boardgame.service.mergeScoreFormulas
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScoreFormulaTest {

    private val mapper: ObjectMapper = jacksonObjectMapper()
    private val catalog = GameCatalogService(mapper).also { it.init() }

    private fun schema(json: String): JsonNode = mapper.readTree(json)

    @Test
    fun `catan and calico expose their schema formula`() {
        assertEquals(
            mapOf("settlements" to 1, "cities" to 2, "longest_road" to 2, "largest_army" to 2, "dev_card_vp" to 1),
            catalog.gameSummary("catan").scoreFormula,
        )
        assertEquals(
            mapOf("cats_vp" to 1, "buttons_vp" to 1, "design_goal_vp" to 1),
            catalog.gameSummary("calico").scoreFormula,
        )
    }

    @Test
    fun `games without a formula expose null`() {
        assertNull(catalog.gameSummary("scythe").scoreFormula)
        assertNull(catalog.gameSummary("canvas").scoreFormula)
    }

    @Test
    fun `formula keys exist in end_state`() {
        for (game in catalog.allGames()) {
            val loaded = catalog.resolveGame(game.slug, game.yearPublished)
            val schemas = listOf(loaded.baseSchema) + loaded.variantNames.mapNotNull { loaded.variantSchema(it) }
            val keys = schemas.flatMap { schema ->
                schema.at("/properties/players/items/properties/end_state/propertyNames/enum").map { it.asText() }
            }
            val unknown = game.scoreFormula.orEmpty().keys - keys.toSet()
            assertTrue(unknown.isEmpty(), "${game.slug} formula has unknown keys $unknown")
        }
    }

    @Test
    fun `variant formulas are added to the base`() {
        val base = schema("""{"x-score-formula": {"settlements": 1, "cities": 2}}""")
        val variant = schema("""{"x-score-formula": {"cities": 2, "islands": 2}}""")
        assertEquals(
            mapOf("settlements" to 1, "cities" to 2, "islands" to 2),
            gameScoreFormula("catan", base, mapOf("seafarers" to variant, "plain" to schema("{}"))),
        )
    }

    @Test
    fun `conflicting multipliers are reported and hide the formula`() {
        val base = schema("""{"x-score-formula": {"cities": 2}}""")
        val variant = schema("""{"x-score-formula": {"cities": 3}}""")
        val (merged, conflicts) = mergeScoreFormulas(listOf("catan" to base, "big" to variant))
        assertEquals(mapOf("cities" to 2), merged)
        assertEquals(listOf("x-score-formula.cities: catan=2 vs big=3"), conflicts)
        assertNull(gameScoreFormula("catan", base, mapOf("big" to variant)))
    }

    @Test
    fun `a formula only on a variant is not exposed for the whole game`() {
        val variant = schema("""{"x-score-formula": {"islands": 2}}""")
        assertNull(gameScoreFormula("catan", schema("{}"), mapOf("seafarers" to variant)))
    }
}
