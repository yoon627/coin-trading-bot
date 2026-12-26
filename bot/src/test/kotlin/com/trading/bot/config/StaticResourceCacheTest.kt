package com.trading.bot.config

import com.trading.bot.auth.JwtProvider
import com.trading.bot.auth.RefreshTokenService
import com.trading.bot.auth.SecurityConfig
import com.trading.bot.ci.RepoFiles
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.autoconfigure.web.reactive.WebFluxAutoConfiguration
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.http.HttpHeaders
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.util.DigestUtils
import org.springframework.web.reactive.function.server.bodyValueAndAwait
import org.springframework.web.reactive.function.server.coRouter

/** 실제 정적 파일을 Boot 의 정적 파일 처리와 Security 기본 헤더를 거쳐 받아 본다. */
class StaticResourceCacheTest {

    class Api {
        @Bean
        fun api() = coRouter { GET("/api/auth/probe") { ok().bodyValueAndAwait("private") } }
    }

    private fun withClient(block: (WebTestClient) -> Unit) {
        ReactiveWebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebFluxAutoConfiguration::class.java))
            .withUserConfiguration(StaticResourceConfig::class.java, SecurityConfig::class.java, Api::class.java)
            .withBean(JwtProvider::class.java, { mockk() })
            .withBean(RefreshTokenService::class.java, { mockk() })
            .run { ctx ->
                assertThat(ctx).hasNotFailed()
                block(WebTestClient.bindToApplicationContext(ctx).build())
            }
    }

    @Test
    fun `scripts and styles are stored but checked by content every time`() = withClient { client ->
        listOf("tide-app/api.js", "tide-app/ui.jsx", "tide-app/screens.jsx", "tide-app/tokens.css").forEach { path ->
            val file = RepoFiles.file("bot/src/main/resources/static/$path").readBytes()
            val etag = "W/\"${DigestUtils.md5DigestAsHex(file)}\""

            client.get().uri("/$path").exchange().expectStatus().isOk
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-cache")
                .expectHeader().valueEquals(HttpHeaders.ETAG, etag)
                .expectHeader().doesNotExist(HttpHeaders.LAST_MODIFIED)
                .expectBody().consumeWith { assertThat(it.responseBody).isEqualTo(file) }
            // 304 에 no-store 가 붙으면 브라우저가 저장한 파일을 버린다.
            client.get().uri("/$path").header(HttpHeaders.IF_NONE_MATCH, etag).exchange().expectStatus().isNotModified
                .expectHeader().doesNotExist(HttpHeaders.CACHE_CONTROL)
                .expectBody().isEmpty
            client.get().uri("/$path").header(HttpHeaders.IF_NONE_MATCH, "W/\"old\"").exchange().expectStatus().isOk
        }
    }

    // 화면(HTML)은 로그아웃한 뒤 뒤로 가기로 되살아나지 않아야 하고, API 응답에는 잔고와 거래 내역이 있다.
    // 없는 파일의 404 가 남으면 다음 배포로 생겨도 보이지 않는다.
    @Test
    fun `pages, api responses and missing files are never stored`() = withClient { client ->
        mapOf("/app.html" to 200, "/login.html" to 200, "/api/auth/probe" to 200, "/tide-app/missing.js" to 404).forEach { (path, status) ->
            val result = client.get().uri(path).exchange().expectStatus().isEqualTo(status).returnResult(String::class.java)
            assertThat(result.responseHeaders.cacheControl).describedAs(path).contains("no-store")
        }
    }
}
