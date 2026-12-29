package com.sanchitb.boardgame

import com.sanchitb.boardgame.auth.JwtService
import com.sanchitb.boardgame.domain.UserEntity
import com.sanchitb.boardgame.repo.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID

/** DELETE /api/account against real SQL, with Apple revocation unconfigured. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class AccountDeletionTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jwtService: JwtService
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var jdbc: JdbcTemplate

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
        for (token in listOf(aliceToken, bobToken)) {
            assertEquals(201, statusOfRecordPost(token))
        }
    }

    @Test
    fun `deleting an account removes its user, players and records only`() {
        assertEquals(2, count("players", alice.id))
        assertEquals(1, count("game_records", alice.id))

        assertEquals(204, statusOfDelete(aliceToken))

        assertFalse(users.existsById(alice.id))
        assertEquals(0, count("players", alice.id))
        assertEquals(0, count("game_records", alice.id))

        assertTrue(users.existsById(bob.id))
        assertEquals(2, count("players", bob.id))
        assertEquals(1, count("game_records", bob.id))
    }

    @Test
    fun `the old session token answers 401 everywhere and re-creates nothing`() {
        assertEquals(204, statusOfDelete(aliceToken))

        for (path in listOf("/api/players", "/api/records", "/api/games")) {
            val status = mockMvc.perform(get(path).header("Authorization", "Bearer $aliceToken"))
                .andReturn().response.status
            assertEquals(401, status, path)
        }
        assertEquals(401, statusOfRecordPost(aliceToken))
        assertEquals(401, statusOfDelete(aliceToken))

        assertFalse(users.existsById(alice.id))
        assertEquals(0, count("players", alice.id))
        assertEquals(0, count("game_records", alice.id))
    }

    @Test
    fun `an authorization code is accepted while revocation is off`() {
        val status = mockMvc.perform(
            delete("/api/account")
                .header("Authorization", "Bearer $aliceToken")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"authorization_code":"unused"}"""),
        ).andReturn().response.status
        assertEquals(204, status)
        assertFalse(users.existsById(alice.id))
    }

    @Test
    fun `deletion needs a bearer token`() {
        assertEquals(401, mockMvc.perform(delete("/api/account")).andReturn().response.status)
    }

    @Test
    fun `every foreign key to users cascades`() {
        // Guards future tables: one without ON DELETE CASCADE breaks deletion.
        val blocking = jdbc.queryForList(
            """
            SELECT conrelid::regclass::text FROM pg_constraint
            WHERE contype = 'f' AND confrelid = 'users'::regclass AND confdeltype <> 'c'
            """.trimIndent(),
            String::class.java,
        )
        assertEquals(emptyList<String>(), blocking)
    }

    private fun statusOfDelete(token: String): Int =
        mockMvc.perform(delete("/api/account").header("Authorization", "Bearer $token"))
            .andReturn().response.status

    private fun statusOfRecordPost(token: String): Int =
        mockMvc.perform(
            post("/api/records")
                .header("Authorization", "Bearer $token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "game":"catan","date":"2026-04-19","player_count":2,
                      "winners":[0],
                      "players":[
                        {"name":"Alex","identity":"red","end_state":{"settlements":3}},
                        {"name":"Bea","identity":"blue","end_state":{"settlements":2}}
                      ]
                    }
                    """.trimIndent(),
                ),
        ).andReturn().response.status

    private fun count(table: String, userId: UUID): Int =
        jdbc.queryForList("SELECT id FROM $table WHERE user_id = ?", userId).size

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
