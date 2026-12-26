package com.trading.bot.auth

import com.trading.bot.security.SecretKeyMaterialProvider
import io.jsonwebtoken.JwtBuilder
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Date
import java.util.UUID

class JwtProviderTest {

    private lateinit var jwtProvider: JwtProvider
    private val family = UUID.randomUUID()
    private val keyBytes = MessageDigest.getInstance("SHA-256").digest("test-secret-key-for-jwt".toByteArray(StandardCharsets.UTF_8))

    @BeforeEach
    fun setup() {
        val secretProvider = mockk<SecretKeyMaterialProvider>()
        every { secretProvider.jwtKeyBytes() } returns keyBytes
        every { secretProvider.jwtExpirationMs() } returns 86400000L
        jwtProvider = JwtProvider(secretProvider)
    }

    @Test
    fun `generateToken returns non-empty token`() {
        val token = jwtProvider.generateToken(1L, "testuser", family)
        assertNotNull(token)
        assertTrue(token.isNotBlank())
    }

    @Test
    fun `generateToken creates different tokens for different users`() {
        val token1 = jwtProvider.generateToken(1L, "user1", family)
        val token2 = jwtProvider.generateToken(2L, "user2", family)
        assertNotEquals(token1, token2)
    }

    @Test
    fun `validate returns the user and the login of a valid token`() {
        val token = jwtProvider.generateToken(42L, "testuser", family)
        assertEquals(AccessToken(42L, family), jwtProvider.validate(token))
    }

    // 로그인을 알 수 없으면 끊겼는지 확인할 수 없다. sid 를 넣기 전에 발급한 토큰도 여기에 걸린다.
    @Test
    fun `validate returns null when the login is missing or malformed`() {
        val key = Keys.hmacShaKeyFor(keyBytes)
        fun token(build: JwtBuilder.() -> Unit) =
            Jwts.builder().subject("1").expiration(Date(System.currentTimeMillis() + 60_000)).apply(build).signWith(key, Jwts.SIG.HS256).compact()

        assertEquals(AccessToken(1L, family), jwtProvider.validate(token { claim("sid", family.toString()) }))
        assertNull(jwtProvider.validate(token { }))
        assertNull(jwtProvider.validate(token { claim("sid", "not-a-uuid") }))
        assertNull(jwtProvider.validate(token { claim("sid", 7) }))
    }

    @Test
    fun `validate returns null for invalid token`() {
        val result = jwtProvider.validate("invalid.token.here")
        assertNull(result)
    }

    @Test
    fun `validate returns null for empty token`() {
        val result = jwtProvider.validate("")
        assertNull(result)
    }

    @Test
    fun `validate returns null for tampered token`() {
        val token = jwtProvider.generateToken(1L, "testuser", family)
        val tampered = token.dropLast(5) + "XXXXX"
        val result = jwtProvider.validate(tampered)
        assertNull(result)
    }

    @Test
    fun `validate returns null for expired token`() {
        val secretProvider = mockk<SecretKeyMaterialProvider>()
        every { secretProvider.jwtKeyBytes() } returns keyBytes
        every { secretProvider.jwtExpirationMs() } returns -1000L
        val expiredProvider = JwtProvider(secretProvider)

        val token = expiredProvider.generateToken(1L, "testuser", family)
        val result = expiredProvider.validate(token)
        assertNull(result)
    }

    @Test
    fun `validate returns null for token signed with different key`() {
        val otherProvider = mockk<SecretKeyMaterialProvider>()
        val otherKey = MessageDigest.getInstance("SHA-256")
            .digest("different-secret-key".toByteArray(StandardCharsets.UTF_8))
        every { otherProvider.jwtKeyBytes() } returns otherKey
        every { otherProvider.jwtExpirationMs() } returns 86400000L
        val otherJwt = JwtProvider(otherProvider)

        val token = otherJwt.generateToken(1L, "testuser", family)
        val result = jwtProvider.validate(token)
        assertNull(result)
    }
}
