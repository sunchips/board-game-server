package com.sanchitb.boardgame

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sanchitb.boardgame.auth.JwtService
import com.sanchitb.boardgame.domain.UserEntity
import com.sanchitb.boardgame.repo.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** `Idempotency-Key` on POST /api/records: a retried create never adds a second record. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class RecordIdempotencyTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jwtService: JwtService
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var jdbc: JdbcTemplate

    private val mapper: ObjectMapper = jacksonObjectMapper()

    private lateinit var alice: UserEntity
    private lateinit var bob: UserEntity

    @BeforeEach
    fun setUp() {
        alice = users.save(UserEntity(appleSub = "apple-alice-${UUID.randomUUID()}"))
        bob = users.save(UserEntity(appleSub = "apple-bob-${UUID.randomUUID()}"))
    }

    @Test
    fun `repeating a key returns the original record`() {
        val key = UUID.randomUUID().toString()

        val first = created(create(alice, record("first"), key))
        val second = created(create(alice, record("second"), key))

        assertEquals(first.get("id"), second.get("id"))
        assertEquals("first", second.get("notes").asText())
        assertEquals(1, recordCount(alice))
    }

    @Test
    fun `a repeat returns the original even if its body is no longer valid`() {
        val key = UUID.randomUUID().toString()
        val first = created(create(alice, record("first"), key))

        val second = created(create(alice, """{"game":"catan"}""", key))

        assertEquals(first.get("id"), second.get("id"))
    }

    @Test
    fun `overlapping requests with one key create one record`() {
        val key = UUID.randomUUID().toString()
        val requests = 8
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(requests)
        try {
            val responses = (1..requests).map {
                pool.submit(
                    Callable {
                        start.await()
                        create(alice, record("same"), key)
                    },
                )
            }
            start.countDown()
            val ids = responses.map { created(it.get(30, TimeUnit.SECONDS)).get("id").asText() }

            assertEquals(1, ids.toSet().size)
            assertEquals(1, recordCount(alice))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `users can hold the same key without seeing each other's record`() {
        val key = UUID.randomUUID().toString()

        val alices = created(create(alice, record("alice"), key))
        val bobs = created(create(bob, record("bob"), key))

        assertNotEquals(alices.get("id"), bobs.get("id"))
        assertEquals("bob", bobs.get("notes").asText())
        assertEquals(1, recordCount(alice))
        assertEquals(1, recordCount(bob))
    }

    @Test
    fun `a rejected request does not use up its key`() {
        val key = UUID.randomUUID().toString()

        assertEquals(400, create(alice, """{"game":"catan"}""", key).status)
        val fixed = created(create(alice, record("fixed"), key))

        assertEquals("fixed", fixed.get("notes").asText())
    }

    @Test
    fun `requests without a key each create a record`() {
        created(create(alice, record("a"), null))
        created(create(alice, record("a"), null))

        assertEquals(2, recordCount(alice))
    }

    @Test
    fun `a key that is not a UUID is a 400`() {
        assertEquals(400, create(alice, record("a"), "not-a-uuid").status)
        assertEquals(0, recordCount(alice))
    }

    private fun record(notes: String) =
        """
        {
          "game":"catan","date":"2026-04-19","player_count":1,"winners":[0],"notes":"$notes",
          "players":[{"name":"Alex","identity":"red","end_state":{"settlements":3}}]
        }
        """.trimIndent()

    private fun create(user: UserEntity, body: String, key: String?): MockHttpServletResponse {
        val request = post("/api/records")
            .header("Authorization", "Bearer ${jwtService.issue(user.id).token}")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
        if (key != null) request.header("Idempotency-Key", key)
        return mockMvc.perform(request).andReturn().response
    }

    private fun created(response: MockHttpServletResponse): JsonNode {
        assertEquals(201, response.status, response.contentAsString)
        return mapper.readTree(response.contentAsString)
    }

    private fun recordCount(user: UserEntity): Int =
        jdbc.queryForObject("SELECT count(*) FROM game_records WHERE user_id = ?", Int::class.java, user.id) ?: 0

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
