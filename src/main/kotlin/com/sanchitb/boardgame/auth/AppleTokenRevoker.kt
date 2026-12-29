package com.sanchitb.boardgame.auth

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Date

/**
 * Revokes the app's Sign in with Apple grant when an account is deleted. Apple
 * only revokes refresh or access tokens, and we store neither, so the client
 * sends a fresh authorization code which is exchanged for tokens here first.
 *
 * Off unless team id, key id and private key are all configured. [revoke] never
 * throws: by the time it runs the account is already gone. Codes, tokens and the
 * client secret must not reach the logs, so failures are logged by status, by
 * Apple's error code, or by exception class, never by message or body.
 */
@Component
class AppleTokenRevoker(
    @Value("\${apple.bundle-id}") private val clientId: String,
    @Value("\${apple.revocation.team-id:}") private val teamId: String,
    @Value("\${apple.revocation.key-id:}") private val keyId: String,
    @Value("\${apple.revocation.private-key:}") private val privateKey: String,
    @Value("\${apple.revocation.base-url:https://appleid.apple.com}") private val baseUrl: String,
) {
    enum class Outcome { DISABLED, NO_CODE, REVOKED, FAILED }

    private val log = LoggerFactory.getLogger(AppleTokenRevoker::class.java)
    private val json = ObjectMapper()
    private val http: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    }
    private val enabled: Boolean

    init {
        val settings = listOf(teamId, keyId, privateKey)
        enabled = settings.all { it.isNotBlank() }
        if (!enabled && settings.any { it.isNotBlank() }) {
            log.warn("Apple token revocation is off: team id, key id and private key must all be set")
        }
    }

    fun revoke(appleSub: String, authorizationCode: String?): Outcome {
        if (!enabled) return Outcome.DISABLED
        if (authorizationCode.isNullOrBlank()) {
            log.info("Account deleted without an Apple authorization code; Apple tokens not revoked")
            return Outcome.NO_CODE
        }
        return try {
            exchangeAndRevoke(appleSub, authorizationCode)
            Outcome.REVOKED
        } catch (e: RevocationException) {
            log.warn("Apple token revocation failed: {}", e.message)
            Outcome.FAILED
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            log.warn("Apple token revocation failed: {}", e.javaClass.simpleName)
            Outcome.FAILED
        }
    }

    private fun exchangeAndRevoke(appleSub: String, authorizationCode: String) {
        val secret = clientSecret()
        val exchange = post(
            "/auth/token",
            mapOf(
                "client_id" to clientId,
                "client_secret" to secret,
                "code" to authorizationCode,
                "grant_type" to "authorization_code",
            ),
        )
        val tokens = json.readTree(exchange)
        // The device may be signed in to a different Apple Account than the one
        // being deleted. Don't revoke somebody else's grant. The ID token comes
        // straight from Apple over TLS, so reading it unverified is fine.
        val codeSub = tokens.text("id_token")?.let { JWT.decode(it).subject }
        if (codeSub != appleSub) {
            throw RevocationException("authorization code belongs to a different Apple account")
        }
        val refreshToken = tokens.text("refresh_token")
        val token = refreshToken
            ?: tokens.text("access_token")
            ?: throw RevocationException("token response had no token to revoke")
        post(
            "/auth/revoke",
            mapOf(
                "client_id" to clientId,
                "client_secret" to secret,
                "token" to token,
                "token_type_hint" to if (refreshToken != null) "refresh_token" else "access_token",
            ),
        )
    }

    private fun post(path: String, form: Map<String, String>): String {
        val body = form.entries.joinToString("&") { (key, value) ->
            "$key=" + URLEncoder.encode(value, Charsets.UTF_8)
        }
        val request = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofSeconds(5))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) {
            throw RevocationException("$path answered ${response.statusCode()} (${errorCode(response.body())})")
        }
        return response.body()
    }

    /** Apple's short `error` value such as `invalid_grant`, or a placeholder. */
    private fun errorCode(body: String): String =
        runCatching { json.readTree(body).text("error") }.getOrNull()
            ?.takeIf { it.matches(ERROR_CODE) }
            ?: "no error code"

    private fun clientSecret(): String {
        val now = Instant.now()
        return JWT.create()
            .withKeyId(keyId)
            .withIssuer(teamId)
            .withIssuedAt(Date.from(now))
            .withExpiresAt(Date.from(now.plus(Duration.ofMinutes(5))))
            .withAudience(APPLE_AUDIENCE)
            .withSubject(clientId)
            .sign(Algorithm.ECDSA256(null, parsePrivateKey()))
    }

    /**
     * Accepts the downloaded .p8 as is, on one line with literal `\n` separators
     * (the usual shape in an .env file), or just its base64 body.
     */
    private fun parsePrivateKey(): ECPrivateKey {
        val base64 = privateKey
            .replace("\\n", "\n")
            .replace(PEM_MARKER, "")
            .replace(WHITESPACE, "")
        val spec = PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64))
        return KeyFactory.getInstance("EC").generatePrivate(spec) as ECPrivateKey
    }

    private fun JsonNode.text(field: String): String? =
        get(field)?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotBlank() }

    /** Its message is logged, so it must never contain a code, token or key. */
    private class RevocationException(message: String) : RuntimeException(message)

    companion object {
        private const val APPLE_AUDIENCE = "https://appleid.apple.com"
        private val PEM_MARKER = Regex("-----(BEGIN|END) PRIVATE KEY-----")
        private val WHITESPACE = Regex("\\s")
        private val ERROR_CODE = Regex("[a-z_]{1,40}")
    }
}
