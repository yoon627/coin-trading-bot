package com.trading.bot.auth

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.security.reactive.ReactiveSecurityAutoConfiguration
import org.springframework.boot.autoconfigure.security.reactive.ReactiveUserDetailsServiceAutoConfiguration
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.FilterType
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.ReactiveAuthenticationManager
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.userdetails.ReactiveUserDetailsService
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.web.reactive.config.EnableWebFlux
import org.springframework.web.reactive.function.server.bodyValueAndAwait
import org.springframework.web.reactive.function.server.coRouter
import reactor.core.publisher.Mono

/** auth 패키지를 실제 애노테이션 그대로 스캔해 필터의 전역 WebFilter 중복 등록, 허용 경로 목록, Boot 기본 사용자 자동 구성이 물러나는지를 본다. */
class JwtAuthFilterRegistrationTest {

    @Configuration
    @EnableWebFlux
    @ComponentScan(
        basePackageClasses = [SecurityConfig::class],
        excludeFilters = [
            ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = [AuthController::class, JwtProvider::class, RefreshTokenService::class]),
        ],
    )
    class Config {
        @Bean
        fun jwtProvider(): JwtProvider = mockk { every { validate(TOKEN) } returns AccessToken(USER_ID, FAMILY) }

        @Bean
        fun refreshTokenService(): RefreshTokenService = mockk { every { isLive(FAMILY) } returns Mono.just(true) }

        @Bean
        fun principalProbe() = coRouter { GET("/probe") { ok().bodyValueAndAwait(currentUserId()) } }
    }

    @Test
    fun `a token request is verified once and still authenticates`() {
        ReactiveWebApplicationContextRunner().withUserConfiguration(Config::class.java).run { ctx ->
            assertThat(ctx).hasNotFailed()

            WebTestClient.bindToApplicationContext(ctx).build()
                .get().uri("/probe")
                .header(HttpHeaders.AUTHORIZATION, "Bearer $TOKEN")
                .exchange()
                .expectStatus().isOk
                .expectBody(Long::class.java).isEqualTo(USER_ID)

            val jwtProvider = ctx.getBean(JwtProvider::class.java)
            verify(exactly = 1) { jwtProvider.validate(TOKEN) }
            verify(exactly = 1) { ctx.getBean(RefreshTokenService::class.java).isLive(FAMILY) }
        }
    }

    private fun withLiveCheck(live: Mono<Boolean>, block: (WebTestClient, RefreshTokenService) -> Unit) {
        ReactiveWebApplicationContextRunner().withUserConfiguration(Config::class.java).run { ctx ->
            assertThat(ctx).hasNotFailed()
            val refreshTokens = ctx.getBean(RefreshTokenService::class.java)
            every { refreshTokens.isLive(FAMILY) } returns live
            block(WebTestClient.bindToApplicationContext(ctx).build(), refreshTokens)
        }
    }

    @Test
    fun `a token of a revoked login is a 401, checked once`() = withLiveCheck(Mono.just(false)) { client, refreshTokens ->
        client.get().uri("/probe").cookie("token", TOKEN).exchange().expectStatus().isUnauthorized

        verify(exactly = 1) { refreshTokens.isLive(FAMILY) }
    }

    // token 쿠키는 Path=/ 라 정적 파일과 로그인 요청에도 실린다.
    @Test
    fun `open paths do not check the login even with a token`() = withLiveCheck(Mono.just(true)) { client, refreshTokens ->
        listOf("/app.html", "/tide-app/api.js", "/api/auth/unknown").forEach {
            client.get().uri(it).cookie("token", TOKEN).exchange().expectStatus().isNotFound
        }

        verify(exactly = 0) { refreshTokens.isLive(any()) }
    }

    // 401 이면 화면이 로그인으로 가 버린다. 확인하지 못한 것은 503 이다.
    @Test
    fun `a request whose login cannot be checked is a 503`() = withLiveCheck(Mono.error(IllegalStateException("db down"))) { client, _ ->
        client.get().uri("/probe").cookie("token", TOKEN).exchange().expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
    }

    @Test
    fun `a check that does not finish is cancelled and answered with a 503`() {
        val cancelled = AtomicBoolean()
        withLiveCheck(Mono.never<Boolean>().doOnCancel { cancelled.set(true) }) { client, _ ->
            client.get().uri("/probe").cookie("token", TOKEN).exchange().expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
            assertThat(cancelled).isTrue()
        }
    }

    @Test
    fun `only health and info are open among actuator paths without a token`() {
        // 인증 없이 열리는 것은 두 경로뿐이다. health 는 컨테이너 헬스체크가 쓴다.
        // 이 컨텍스트에는 actuator 가 없어 허용된 경로는 404, 막힌 경로는 401 이다.
        ReactiveWebApplicationContextRunner().withUserConfiguration(Config::class.java).run { ctx ->
            assertThat(ctx).hasNotFailed()
            val client = WebTestClient.bindToApplicationContext(ctx).build()

            listOf("/actuator/health", "/actuator/info").forEach {
                client.get().uri(it).exchange().expectStatus().isNotFound
            }
            listOf("/actuator", "/actuator/env", "/actuator/heapdump", "/actuator/prometheus", "/api/market/markets", "/api/bot/params").forEach {
                client.get().uri(it).exchange().expectStatus().isUnauthorized
            }
        }
    }

    // 기본 사용자가 생기면 기동 로그에 생성 비밀번호가 찍힌다. Security 의 비밀번호 인증 매니저 경로는 쓰지 않는다
    // (로그인 비밀번호는 AuthController 가 PasswordEncoder 로 직접 확인한다).
    @Test
    fun `Boot 기본 사용자 자동 구성이 물러나고 비밀번호 인증은 모두 거절된다`() {
        ReactiveWebApplicationContextRunner()
            .withUserConfiguration(Config::class.java)
            .withConfiguration(
                AutoConfigurations.of(ReactiveSecurityAutoConfiguration::class.java, ReactiveUserDetailsServiceAutoConfiguration::class.java),
            )
            .run { ctx ->
                assertThat(ctx).hasNotFailed()
                assertThat(ctx).doesNotHaveBean(ReactiveUserDetailsService::class.java)
                val manager = ctx.getBean(ReactiveAuthenticationManager::class.java)
                assertThatThrownBy { manager.authenticate(UsernamePasswordAuthenticationToken("user", "password")).block() }
                    .isInstanceOf(BadCredentialsException::class.java)
            }
    }

    private companion object {
        const val TOKEN = "t"
        const val USER_ID = 7L
        val FAMILY: UUID = UUID.randomUUID()
    }
}
