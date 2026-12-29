package com.sanchitb.boardgame

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sanchitb.boardgame.auth.JwtService
import com.sanchitb.boardgame.domain.UserEntity
import com.sanchitb.boardgame.repo.PlayerRepository
import com.sanchitb.boardgame.repo.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID

/** How record create/update resolves a client-sent `saved_player_id`. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class SavedPlayerLinkTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jwtService: JwtService
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var players: PlayerRepository

    private val mapper: ObjectMapper = jacksonObjectMapper()

    private lateinit var alice: UserEntity
    private lateinit var bob: UserEntity
    private lateinit var aliceToken: String
    private lateinit var bobToken: String

    @BeforeEach
    fun setUp() {
        alice = users.save(UserEntity(appleSub = "apple-alice-${UUID.randomUUID()}", email = "alice@example.com"))
        bob = users.save(UserEntity(appleSub = "apple-bob-${UUID.randomUUID()}", email = "bob@example.com"))
        aliceToken = jwtService.issue(alice.id).token
        bobToken = jwtService.issue(bob.id).token
    }

    @Test
    fun `editing a record after a roster rename keeps the link and adds no duplicate`() {
        val alexId = createPlayer(aliceToken, "Alex")
        val recordId = send(post("/api/records"), aliceToken, record("Alex", alexId), 201).get("id").asText()
        send(put("/api/players/$alexId"), aliceToken, """{"name":"Alexander"}""", 200)

        val updated = send(put("/api/records/$recordId"), aliceToken, record("Alex", alexId), 200)

        assertEquals(alexId, link(updated))
        assertEquals(listOf("Alexander"), rosterNames(alice))
    }

    @Test
    fun `another user's saved_player_id is not stored`() {
        val bobsId = createPlayer(bobToken, "Cam")

        val created = send(post("/api/records"), aliceToken, record("Cam", bobsId), 201)

        assertNotEquals(bobsId, link(created))
        assertEquals(aliceRosterId("Cam"), link(created))
        assertEquals(listOf("Cam"), rosterNames(bob))
    }

    @Test
    fun `an unknown saved_player_id falls back to the roster entry with that name`() {
        val alexId = createPlayer(aliceToken, "Alex")

        val created = send(post("/api/records"), aliceToken, record("alex", UUID.randomUUID().toString()), 201)

        assertEquals(alexId, link(created))
        assertEquals(listOf("Alex"), rosterNames(alice))
    }

    @Test
    fun `a record whose roster player was deleted can still be edited`() {
        val alexId = createPlayer(aliceToken, "Alex")
        val recordId = send(post("/api/records"), aliceToken, record("Alex", alexId), 201).get("id").asText()
        mockMvc.perform(delete("/api/players/$alexId").header("Authorization", "Bearer $aliceToken"))
            .andExpect { result -> assertEquals(204, result.response.status) }

        val updated = send(put("/api/records/$recordId"), aliceToken, record("Alex", alexId), 200)

        assertNotEquals(alexId, link(updated))
        assertEquals(aliceRosterId("Alex"), link(updated))
    }

    private fun record(name: String, savedPlayerId: String) =
        """
        {
          "game":"catan","date":"2026-04-19","player_count":1,"winners":[0],
          "players":[
            {"name":"$name","identity":"red","end_state":{"settlements":3},"saved_player_id":"$savedPlayerId"}
          ]
        }
        """.trimIndent()

    private fun createPlayer(token: String, name: String): String =
        send(post("/api/players"), token, """{"name":"$name"}""", 201).get("id").asText()

    private fun link(record: JsonNode): String =
        record.get("players").get(0).get("saved_player_id").asText()

    // Read through the repository: GET /api/players would also add a self row.
    private fun rosterNames(user: UserEntity): List<String> =
        players.findAllByUserIdOrderByNameAsc(user.id).map { it.name }

    private fun aliceRosterId(name: String): String =
        players.findAllByUserIdOrderByNameAsc(alice.id).single { it.name == name }.id.toString()

    private fun send(
        request: MockHttpServletRequestBuilder,
        token: String,
        body: String,
        expectedStatus: Int,
    ): JsonNode {
        val response = mockMvc.perform(
            request
                .header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        ).andReturn().response
        assertEquals(expectedStatus, response.status, response.contentAsString)
        return mapper.readTree(response.contentAsString)
    }

    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:18.3").apply {
            withDatabaseName("boardgame_test")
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
