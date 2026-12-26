package com.trading.bot.auth

import com.trading.bot.security.SecretKeyMaterialProvider
import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.Date
import java.util.UUID

/** 서명과 만료가 맞는 접근 JWT. [familyId] 는 그것을 발급한 로그인(리프레시 토큰 계열)이고, 아직 살아 있는지는 [JwtAuthFilter] 가 본다. */
data class AccessToken(val userId: Long, val familyId: UUID)

@Component
class JwtProvider(
    secretKeyMaterialProvider: SecretKeyMaterialProvider,
) {
    private val key = Keys.hmacShaKeyFor(secretKeyMaterialProvider.jwtKeyBytes())
    private val expirationMs = secretKeyMaterialProvider.jwtExpirationMs()

    /** 접근 JWT 의 수명. 쿠키도 이만큼만 남긴다. */
    val expiration: Duration get() = Duration.ofMillis(expirationMs)

    fun generateToken(userId: Long, username: String, familyId: UUID): String {
        val now = Date()
        return Jwts.builder()
            .subject(userId.toString())
            .claim("username", username)
            .claim(FAMILY_CLAIM, familyId.toString())
            .issuedAt(now)
            .expiration(Date(now.time + expirationMs))
            .signWith(key, Jwts.SIG.HS256)
            .compact()
    }

    /** 서명·만료가 틀리거나 로그인을 알 수 없는 토큰이면 null. */
    fun validate(token: String): AccessToken? {
        return try {
            val claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .payload
            AccessToken(claims.subject.toLong(), UUID.fromString(claims[FAMILY_CLAIM] as String))
        } catch (e: Exception) {
            null
        }
    }

    private companion object {
        const val FAMILY_CLAIM = "sid"
    }
}
