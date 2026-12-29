package com.sanchitb.boardgame

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sanchitb.boardgame.auth.JwtService
import com.sanchitb.boardgame.domain.UserEntity
import com.sanchitb.boardgame.repo.UserRepository
import com.sanchitb.boardgame.service.RecordCursor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.nio.ByteBuffer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/** Keyset paging on GET /api/records: ordering, cursors, and old-client behaviour. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
class RecordPagingTest {

    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var jwtService: JwtService
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var jdbc: JdbcTemplate

    private val mapper: ObjectMapper = jacksonObjectMapper()
    private val base: Instant = Instant.parse("2026-04-19T10:00:00.123456Z")

    private lateinit var alice: UserEntity
    private lateinit var bob: UserEntity

    private data class Row(val id: String, val createdAt: Instant)

    private data class Page(val ids: List<String>, val nextCursor: String?)

    @BeforeEach
    fun setUp() {
        alice = users.save(UserEntity(appleSub = "apple-alice-${UUID.randomUUID()}", email = "alice@example.com"))
        bob = users.save(UserEntity(appleSub = "apple-bob-${UUID.randomUUID()}", email = "bob@example.com"))
    }

    @Test
    fun `cursor walks every record once across ties and microsecond gaps`() {
        // Groups of four share a created_at; groups are one microsecond apart.
        val rows = (0 until 23).map { insert(alice, micros = (it / 4).toLong()) }
        assertEquals(expectedOrder(rows), walk(alice, limit = 3))
    }

    @Test
    fun `cursor works together with the game filter`() {
        val catan = (0 until 7).map { insert(alice, micros = (it / 3).toLong(), game = "catan") }
        repeat(7) { insert(alice, micros = (it / 3).toLong(), game = "canvas") }
        assertEquals(expectedOrder(catan), walk(alice, limit = 2, game = "catan"))
    }

    @Test
    fun `requests without a cursor still return a bare array of the newest records`() {
        val rows = (0 until 5).map { insert(alice, micros = it.toLong()) }
        val response = list(alice, limit = 2)
        assertTrue(mapper.readTree(response.contentAsString).isArray)
        assertEquals(expectedOrder(rows).take(2), page(response).ids)
        assertEquals(expectedOrder(rows), page(list(alice)).ids)
    }

    @Test
    fun `next cursor is absent when the page holds the last record`() {
        assertNull(page(list(alice, limit = 3)).nextCursor)
        repeat(3) { insert(alice, micros = it.toLong()) }
        assertNull(page(list(alice, limit = 3)).nextCursor)
        assertNotNull(page(list(alice, limit = 2)).nextCursor)
    }

    @Test
    fun `records beyond the 500 row limit are reachable`() {
        val rows = (0 until 510).map { insert(alice, micros = (it / 2).toLong()) }
        assertEquals(500, page(list(alice, limit = 10_000)).ids.size)
        assertEquals(expectedOrder(rows), walk(alice, limit = 10_000))
    }

    @Test
    fun `adding and deleting records between pages neither skips nor repeats`() {
        val expected = expectedOrder((0 until 6).map { insert(alice, micros = it.toLong()) })
        val first = page(list(alice, limit = 3))
        insert(alice, micros = 1_000)
        // The very row the cursor points at disappears.
        jdbc.update("DELETE FROM game_records WHERE id = ?", UUID.fromString(first.ids.last()))
        assertEquals(expected.drop(3), page(list(alice, limit = 3, cursor = first.nextCursor)).ids)
    }

    @Test
    fun `another user's cursor only ever returns the caller's records`() {
        repeat(4) { insert(alice, micros = 10L + it) }
        val bobRows = (0 until 2).map { insert(bob, micros = it.toLong()) }
        val aliceCursor = page(list(alice, limit = 1)).nextCursor
        assertNotNull(aliceCursor)
        assertEquals(expectedOrder(bobRows), page(list(bob, cursor = aliceCursor)).ids)
    }

    @Test
    fun `malformed cursors are rejected with 400`() {
        val valid = RecordCursor(base, UUID.randomUUID()).encode()
        val outOfRange = listOf(Long.MIN_VALUE, -1L, Long.MAX_VALUE).map {
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(ByteBuffer.allocate(24).putLong(it).array())
        }
        val malformed = listOf("", "not a cursor!", "abcd", valid.dropLast(1), valid + "AAAA") + outOfRange
        malformed.forEach { cursor ->
            val response = list(alice, cursor = cursor)
            assertEquals(400, response.status, "cursor '$cursor'")
            assertEquals("Malformed cursor", mapper.readTree(response.contentAsString).get("message").asText())
        }
    }

    @Test
    fun `cursor round-trips at microsecond precision`() {
        val cursor = RecordCursor(base, UUID.randomUUID())
        assertEquals(cursor, RecordCursor.decode(cursor.encode()))
    }

    /** Inserts through SQL because Hibernate's @CreationTimestamp would overwrite created_at. */
    private fun insert(user: UserEntity, micros: Long, game: String = "catan"): Row {
        val row = Row(UUID.randomUUID().toString(), base.plus(micros, ChronoUnit.MICROS))
        jdbc.update(
            """
            INSERT INTO game_records (id, user_id, game, date, player_count, winners, players, created_at)
            VALUES (?, ?, ?, DATE '2026-04-19', 0, '[]'::jsonb, '[]'::jsonb, CAST(? AS timestamptz))
            """.trimIndent(),
            UUID.fromString(row.id), user.id, game, row.createdAt.toString(),
        )
        return row
    }

    // Postgres compares UUIDs bytewise, like their hex strings; java.util.UUID compares signed longs.
    private fun expectedOrder(rows: List<Row>): List<String> =
        rows.sortedWith(compareByDescending<Row> { it.createdAt }.thenByDescending { it.id }).map { it.id }

    private fun walk(user: UserEntity, limit: Int, game: String? = null): List<String> {
        val ids = mutableListOf<String>()
        var cursor: String? = null
        do {
            val current = page(list(user, limit, game, cursor))
            assertTrue(current.ids.isNotEmpty())
            ids += current.ids
            cursor = current.nextCursor
        } while (cursor != null)
        return ids
    }

    private fun page(response: MockHttpServletResponse): Page {
        assertEquals(200, response.status)
        return Page(
            ids = mapper.readTree(response.contentAsString).map { it.get("id").asText() },
            nextCursor = response.getHeader("X-Next-Cursor"),
        )
    }

    private fun list(
        user: UserEntity,
        limit: Int? = null,
        game: String? = null,
        cursor: String? = null,
    ): MockHttpServletResponse {
        val request = get("/api/records").header("Authorization", "Bearer ${jwtService.issue(user.id).token}")
        limit?.let { request.param("limit", it.toString()) }
        game?.let { request.param("game", it) }
        cursor?.let { request.param("cursor", it) }
        return mockMvc.perform(request).andReturn().response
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
