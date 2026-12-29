package com.sanchitb.boardgame

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sanchitb.boardgame.auth.JwtService
import com.sanchitb.boardgame.domain.GameRecordEntity
import com.sanchitb.boardgame.domain.UserEntity
import com.sanchitb.boardgame.repo.GameRecordRepository
import com.sanchitb.boardgame.repo.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.LocalDate
import java.util.UUID

/** `GET /api/stats` over real JSONB rows: scoping, filtering and the JSON shape. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class StatsApiTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jwtService: JwtService
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var records: GameRecordRepository

    private val mapper: ObjectMapper = jacksonObjectMapper()

    private lateinit var alice: UserEntity
    private lateinit var aliceToken: String
    private lateinit var bobToken: String

    @BeforeEach
    fun setUp() {
        alice = users.save(UserEntity(appleSub = "apple-alice-${UUID.randomUUID()}", email = "alice@example.com"))
        val bob = users.save(UserEntity(appleSub = "apple-bob-${UUID.randomUUID()}", email = "bob@example.com"))
        aliceToken = jwtService.issue(alice.id).token
        bobToken = jwtService.issue(bob.id).token
    }

    @Test
    fun `stats need a bearer token`() {
        assertEquals(401, mockMvc.perform(get("/api/stats")).andReturn().response.status)
    }

    @Test
    fun `stats are snake_case and scoped to the caller`() {
        createRecord("catan", "2026-04-19", "[0]")
        createRecord("catan", "2026-04-20", "[1]")
        createRecord("catan", "2026-04-18", "[0]")

        val stats = getStats(aliceToken)
        assertEquals(3, stats.get("total_plays").asInt())
        val game = stats.get("games").single()
        assertEquals("catan", game.get("game").asText())
        assertEquals(3, game.get("plays").asInt())
        assertEquals("2026-04-20", game.get("last_played").asText())

        val alex = stats.get("players").get(0)
        assertEquals("Alex", alex.get("name").asText())
        assertEquals(alex.get("saved_player_id").asText(), alex.get("key").asText())
        assertEquals(false, alex.get("is_self").asBoolean(true))
        assertEquals(3, alex.get("plays").asInt())
        assertEquals(2, alex.get("wins").asInt())
        assertEquals(2.0 / 3.0, alex.get("win_rate").asDouble(), 1e-9)

        val pair = stats.get("head_to_head").single()
        assertEquals(alex.get("key").asText(), pair.get("player_a").asText())
        assertEquals(stats.get("players").get(1).get("key").asText(), pair.get("player_b").asText())
        assertEquals(3, pair.get("games_together").asInt())
        assertEquals(2, pair.get("wins_a").asInt())
        assertEquals(1, pair.get("wins_b").asInt())

        val bobStats = getStats(bobToken)
        assertEquals(0, bobStats.get("total_plays").asInt())
        assertEquals(0, bobStats.get("games").size())
        assertEquals(0, bobStats.get("players").size())
        assertEquals(0, bobStats.get("head_to_head").size())
    }

    @Test
    fun `game filter limits everything to that game and hanabi has no head-to-head`() {
        createRecord("catan", "2026-04-19", "[0]")
        createRecord("hanabi", "2026-04-20", "[0,1]")

        assertEquals(2, getStats(aliceToken).get("total_plays").asInt())

        val hanabi = getStats(aliceToken, game = "hanabi")
        assertEquals(1, hanabi.get("total_plays").asInt())
        assertEquals(listOf("hanabi"), hanabi.get("games").map { it.get("game").asText() })
        assertEquals(listOf(1, 1), hanabi.get("players").map { it.get("wins").asInt() })
        assertEquals(0, hanabi.get("head_to_head").size())

        assertEquals(0, getStats(aliceToken, game = "calico").get("total_plays").asInt())
    }

    @Test
    fun `old rows without a saved player id join the roster entry and show its current name`() {
        createRecord("catan", "2026-04-19", "[0]")
        records.save(
            GameRecordEntity(
                userId = alice.id,
                game = "catan",
                date = LocalDate.parse("2026-04-01"),
                playerCount = 2,
                winners = listOf(1),
                players = listOf(
                    mapOf("name" to "ALEX", "end_state" to emptyMap<String, Any>()),
                    mapOf("name" to "bea", "end_state" to emptyMap<String, Any>()),
                ),
            ),
        )
        val before = getStats(aliceToken).get("players")
        assertEquals(setOf("Alex", "Bea"), before.map { it.get("name").asText() }.toSet())
        assertEquals(listOf(2, 2), before.map { it.get("plays").asInt() })

        // Only the record with an id follows a rename; the bare "bea" no longer
        // matches anyone in the roster and stands on its own.
        val beaId = before.first { it.get("name").asText() == "Bea" }.get("saved_player_id").asText()
        val renamed = mockMvc.perform(
            put("/api/players/$beaId")
                .header("Authorization", "Bearer $aliceToken")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Beatrice"}"""),
        ).andReturn()
        assertEquals(200, renamed.response.status)
        val after = getStats(aliceToken).get("players")
        assertEquals(
            mapOf("Alex" to 2, "Beatrice" to 1, "bea" to 1),
            after.associate { it.get("name").asText() to it.get("plays").asInt() },
        )
    }

    private fun createRecord(game: String, date: String, winners: String) {
        val result = mockMvc.perform(
            post("/api/records")
                .header("Authorization", "Bearer $aliceToken")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"game":"$game","date":"$date","player_count":2,"winners":$winners,
                     "players":[{"name":"Alex","end_state":{}},{"name":"Bea","end_state":{}}]}
                    """.trimIndent(),
                ),
        ).andReturn()
        assertEquals(201, result.response.status, result.response.contentAsString)
    }

    private fun getStats(token: String, game: String? = null): JsonNode {
        val request = get("/api/stats").header("Authorization", "Bearer $token")
        if (game != null) request.param("game", game)
        val result = mockMvc.perform(request).andReturn()
        assertEquals(200, result.response.status)
        return mapper.readTree(result.response.contentAsString)
    }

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
