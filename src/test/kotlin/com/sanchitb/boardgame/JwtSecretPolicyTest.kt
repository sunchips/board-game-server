package com.sanchitb.boardgame

import com.sanchitb.boardgame.auth.JwtSecretPolicy
import com.sanchitb.boardgame.auth.ProdJwtSecretGuard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.ClassPathResource

/** Covers the production secret rules without booting the application or a database. */
class JwtSecretPolicyTest {

    private val goodSecret = "k".repeat(JwtSecretPolicy.MIN_BYTES)

    @Test
    fun `rejects missing blank default and short secrets`() {
        for (bad in listOf(null, "", " ".repeat(40), JwtSecretPolicy.DEV_DEFAULT, " ${JwtSecretPolicy.DEV_DEFAULT} ", "k".repeat(31))) {
            assertNotNull(JwtSecretPolicy.problemWith(bad))
        }
    }

    @Test
    fun `accepts 32 bytes and counts bytes rather than characters`() {
        assertNull(JwtSecretPolicy.problemWith(goodSecret))
        assertNull(JwtSecretPolicy.problemWith("é".repeat(16)))
    }

    @Test
    fun `prod startup fails without revealing the secret`() {
        val short = "short-private-value"
        val error = assertThrows(IllegalStateException::class.java) { start("prod", short) }
        val message = error.message.orEmpty()
        assertTrue(message.contains("BOARD_GAME_JWT_SECRET"))
        assertFalse(message.contains(short))

        assertThrows(IllegalStateException::class.java) { start("prod", null) }
        assertThrows(IllegalStateException::class.java) { start("prod", JwtSecretPolicy.DEV_DEFAULT) }
    }

    @Test
    fun `prod starts with a good secret and other profiles are not checked`() {
        // An exception from any of these fails the test.
        start("prod", goodSecret)
        start("test", JwtSecretPolicy.DEV_DEFAULT)
        start("default", JwtSecretPolicy.DEV_DEFAULT)
    }

    @Test
    fun `known default matches application yml and prod has no fallback`() {
        assertEquals(
            "\${BOARD_GAME_JWT_SECRET:${JwtSecretPolicy.DEV_DEFAULT}}",
            configuredSecret("application.yml"),
        )
        assertEquals("\${BOARD_GAME_JWT_SECRET:}", configuredSecret("application-prod.yml"))
    }

    private fun start(profile: String, secret: String?) {
        val context = AnnotationConfigApplicationContext()
        try {
            context.environment.setActiveProfiles(profile)
            if (secret != null) {
                context.environment.propertySources.addFirst(
                    MapPropertySource("test", mapOf<String, Any>("auth.jwt.secret" to secret)),
                )
            }
            context.register(ProdJwtSecretGuard::class.java)
            context.refresh()
        } finally {
            context.close()
        }
    }

    private fun configuredSecret(file: String): Any? =
        YamlPropertySourceLoader().load(file, ClassPathResource(file))
            .firstNotNullOfOrNull { it.getProperty("auth.jwt.secret") }
}
