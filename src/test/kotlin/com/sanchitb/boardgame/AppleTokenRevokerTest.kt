package com.sanchitb.boardgame

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.sanchitb.boardgame.auth.AppleTokenRevoker
import com.sanchitb.boardgame.auth.AppleTokenRevoker.Outcome
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** Runs the revoker against a local stand-in for appleid.apple.com. */
@ExtendWith(OutputCaptureExtension::class)
class AppleTokenRevokerTest {

    private data class Call(val path: String, val form: Map<String, String>)

    private val keys: KeyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }
        .generateKeyPair()
    private val keyBody: String = Base64.getEncoder().encodeToString(keys.private.encoded)

    private val calls = CopyOnWriteArrayList<Call>()
    private var tokenStatus = 200
    private var tokenBody = tokenResponse(sub = "apple-alice")
    private var revokeStatus = 200
    private lateinit var server: HttpServer

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)
            calls.add(
                Call(
                    path,
                    body.split("&").associate {
                        it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8)
                    },
                ),
            )
            val isToken = path == "/auth/token"
            val reply = (if (isToken) tokenBody else "").toByteArray()
            exchange.sendResponseHeaders(
                if (isToken) tokenStatus else revokeStatus,
                if (reply.isEmpty()) -1L else reply.size.toLong(),
            )
            if (reply.isNotEmpty()) exchange.responseBody.write(reply)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun stopServer() = server.stop(0)

    @Test
    fun `exchanges the code and revokes the refresh token`() {
        assertEquals(Outcome.REVOKED, revoker().revoke("apple-alice", "code-secret"))

        assertEquals(listOf("/auth/token", "/auth/revoke"), calls.map { it.path })
        assertEquals("authorization_code", calls[0].form["grant_type"])
        assertEquals("code-secret", calls[0].form["code"])
        assertEquals("refresh-secret", calls[1].form["token"])
        assertEquals("refresh_token", calls[1].form["token_type_hint"])
        assertEquals("com.example.app", calls[1].form["client_id"])

        val secret = JWT.require(Algorithm.ECDSA256(keys.public as ECPublicKey, null))
            .withIssuer("TEAM123456")
            .withAudience("https://appleid.apple.com")
            .withSubject("com.example.app")
            .build()
            .verify(calls[0].form.getValue("client_secret"))
        assertEquals("KEY1234567", secret.keyId)
    }

    @Test
    fun `accepts the key as a PEM file or on one line`() {
        val pem = "-----BEGIN PRIVATE KEY-----\n${keyBody.chunked(64).joinToString("\n")}\n-----END PRIVATE KEY-----\n"
        assertEquals(Outcome.REVOKED, revoker(privateKey = pem).revoke("apple-alice", "c"))
        assertEquals(Outcome.REVOKED, revoker(privateKey = pem.replace("\n", "\\n")).revoke("apple-alice", "c"))
    }

    @Test
    fun `is off when any setting is missing`() {
        assertEquals(Outcome.DISABLED, revoker(teamId = "").revoke("apple-alice", "c"))
        assertEquals(Outcome.DISABLED, revoker(keyId = "").revoke("apple-alice", "c"))
        assertEquals(Outcome.DISABLED, revoker(privateKey = "").revoke("apple-alice", "c"))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `does nothing without a code`() {
        assertEquals(Outcome.NO_CODE, revoker().revoke("apple-alice", null))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `never revokes a different Apple account's grant`() {
        tokenBody = tokenResponse(sub = "apple-someone-else")
        assertEquals(Outcome.FAILED, revoker().revoke("apple-alice", "c"))
        assertEquals(listOf("/auth/token"), calls.map { it.path })
    }

    @Test
    fun `failures are reported without throwing or logging secrets`(output: CapturedOutput) {
        tokenStatus = 400
        tokenBody = """{"error":"invalid_grant","error_description":"code-secret was used"}"""
        assertEquals(Outcome.FAILED, revoker().revoke("apple-alice", "code-secret"))

        tokenStatus = 200
        tokenBody = "not json code-secret"
        assertEquals(Outcome.FAILED, revoker().revoke("apple-alice", "code-secret"))

        tokenBody = tokenResponse(sub = "apple-alice")
        revokeStatus = 500
        assertEquals(Outcome.FAILED, revoker().revoke("apple-alice", "code-secret"))

        assertEquals(Outcome.FAILED, revoker(privateKey = "bm90LWEta2V5").revoke("apple-alice", "code-secret"))

        assertTrue(output.all.contains("invalid_grant"))
        for (secret in listOf("code-secret", "refresh-secret", "access-secret", keyBody, "bm90LWEta2V5")) {
            assertFalse(output.all.contains(secret))
        }
    }

    @Test
    fun `an unreachable Apple is a failure, not an exception`() {
        assertEquals(Outcome.FAILED, revoker(baseUrl = "http://127.0.0.1:1").revoke("apple-alice", "c"))
    }

    private fun revoker(
        teamId: String = "TEAM123456",
        keyId: String = "KEY1234567",
        privateKey: String = keyBody,
        baseUrl: String = "http://127.0.0.1:${server.address.port}",
    ) = AppleTokenRevoker(
        clientId = "com.example.app",
        teamId = teamId,
        keyId = keyId,
        privateKey = privateKey,
        baseUrl = baseUrl,
    )

    private fun tokenResponse(sub: String): String {
        val idToken = JWT.create().withSubject(sub).sign(Algorithm.HMAC256("irrelevant"))
        return """{"access_token":"access-secret","refresh_token":"refresh-secret","id_token":"$idToken"}"""
    }
}
