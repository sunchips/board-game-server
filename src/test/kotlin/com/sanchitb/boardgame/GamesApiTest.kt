package com.sanchitb.boardgame

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sanchitb.boardgame.auth.JwtService
import com.sanchitb.boardgame.domain.UserEntity
import com.sanchitb.boardgame.repo.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID

/** The exact JSON of `GET /api/games`, which the app decodes into its catalog. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class GamesApiTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jwtService: JwtService
    @Autowired lateinit var users: UserRepository

    @Test
    fun `games carry everything the app needs, in snake_case`() {
        val user = users.save(UserEntity(appleSub = "apple-${UUID.randomUUID()}", email = "alice@example.com"))
        val response = mockMvc.perform(
            get("/api/games").header("Authorization", "Bearer ${jwtService.issue(user.id).token}"),
        ).andReturn().response
        assertEquals(200, response.status)
        val games = jacksonObjectMapper().readTree(response.contentAsByteArray).associateBy { it.get("slug").asText() }

        val canvas = games.getValue("canvas")
        assertEquals("Canvas", canvas.get("display_name").asText())
        assertEquals(2021, canvas.get("year_published").asInt())
        assertEquals(4, canvas.get("required_variant_count").asInt())
        assertEquals(12, canvas.get("variants").size())
        val field = canvas.field("painting_1_silver")
        assertEquals("integer", field.get("type").asText())
        assertEquals("Silver", field.get("label").asText())
        assertEquals("Painting 1", field.get("group").asText())
        assertEquals(0, field.get("min").asInt(-1))
        assertFalse(field.has("max"))
        assertEquals(3, canvas.field("paintings").get("max").asInt())
        val achievement = canvas.get("achievements").single { it.get("slug").asText() == "ach_40_points" }
        assertEquals("Point Collector", achievement.get("name").asText())
        assertEquals(
            jacksonObjectMapper().readTree("""{"type": "integer_at_least", "key": "score", "value": 40}"""),
            achievement.get("condition"),
        )

        val catan = games.getValue("catan")
        assertFalse(catan.has("required_variant_count"))
        assertEquals(0, catan.get("achievements").size())
        assertEquals(1, catan.get("score_formula").get("dev_card_vp").asInt())
        assertTrue(games.getValue("hanabi").get("is_cooperative").asBoolean())
        assertTrue(games.getValue("coup").get("supports_elimination").asBoolean())
        assertTrue(games.getValue("wavelength").get("supports_teams").asBoolean())
        assertFalse(games.getValue("next-station-tokyo").field("score").has("min"))
    }

    private fun JsonNode.field(key: String): JsonNode =
        get("end_state_fields").single { it.get("key").asText() == key }

    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18.3").apply {
            withDatabaseName("boardgame_stats_test")
            withUsername("test")
            withPassword("test")
            start()
        }

        @JvmStatic
        @DynamicPropertySource
        fun overrideProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { postgres.jdbcUrl }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            registry.add("apple.bundle-id") { "com.sanchitb.boardgamerecorder" }
            registry.add("auth.jwt.secret") { "test-secret-0123456789abcdef0123456789abcdef" }
        }
    }
}
