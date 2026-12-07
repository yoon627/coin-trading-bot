package com.trading.bot.auth

import java.time.Duration
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.ReactiveSecurityContextHolder
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.web.server.ResponseStatusException
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono

// WebFilter 빈으로 등록하면 전역 체인에도 올라가 요청당 두 번 돌므로 빈으로 두지 않는다.
class JwtAuthFilter(
    private val jwtProvider: JwtProvider,
    private val refreshTokens: RefreshTokenService,
) : WebFilter {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        val token = exchange.request.accessToken()?.let(jwtProvider::validate) ?: return chain.filter(exchange)
        return chain.filter(exchange).contextWrite(ReactiveSecurityContextHolder.withSecurityContext(liveLogin(token)))
    }

    /**
     * 로그인이 끊겼으면 비어 끝난다(401). 인증 정보를 읽는 경로에서만 돌고 cache() 로 요청당 한 번이다 — 정적 파일은 DB 를 보지 않는다.
     * 확인하지 못하면 통과시키지 않고 503 을 낸다(소유자 결정). 401 이면 화면이 로그인으로 가 버린다.
     */
    private fun liveLogin(token: AccessToken): Mono<SecurityContext> =
        Mono.defer { refreshTokens.isLive(token.familyId) }
            // cache() 는 취소를 위로 전하지 않는다. 시한이 그 뒤에 있으면 버린 쿼리가 엔진과 나눠 쓰는 DB 풀을 계속 기다린다.
            .timeout(CHECK_TIMEOUT)
            .onErrorMap { e ->
                log.error("[AUTH] 로그인이 살아 있는지 DB 로 확인하지 못해 요청을 503 으로 막았다: {}", e.message)
                ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "로그인을 확인하지 못했습니다. 잠시 뒤 다시 시도하세요.")
            }
            .filter { it }
            .map<SecurityContext> { SecurityContextImpl(UsernamePasswordAuthenticationToken(token.userId, null, emptyList())) }
            .cache()

    private companion object {
        val CHECK_TIMEOUT: Duration = Duration.ofSeconds(1)
    }
}

/** 요청에 실린 접근 JWT. Bearer 헤더가 쿠키보다 먼저다. */
internal fun ServerHttpRequest.accessToken(): String? {
    val header = headers.getFirst(HttpHeaders.AUTHORIZATION)
    if (header != null && header.startsWith("Bearer ")) return header.substring(7)
    return cookies.getFirst(TOKEN_COOKIE)?.value
}
