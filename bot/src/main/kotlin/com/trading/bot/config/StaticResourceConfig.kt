package com.trading.bot.config

import org.springframework.context.annotation.Configuration
import org.springframework.core.io.Resource
import org.springframework.http.CacheControl
import org.springframework.util.DigestUtils
import org.springframework.web.reactive.config.ResourceHandlerRegistry
import org.springframework.web.reactive.config.WebFluxConfigurer

/**
 * 브라우저가 스크립트·CSS 를 저장하되 쓸 때마다 바뀌었는지 묻게 한다 — 그대로면 304 만 오가고, 배포 직후에는 새 파일을 받는다.
 * 내용으로 묻는다. 수정 시각은 빌드가 jar 안의 시각을 고정하면 파일이 바뀌어도 같아 옛 스크립트가 남는다.
 *
 * HTML 은 넣지 않고 Security 기본값(no-store)으로 둔다. no-store 가 아니면 로그아웃한 뒤 뒤로 가기로 입력한 비밀번호나 잔고가
 * 남은 화면이 되살아날 수 있다(bfcache).
 */
@Configuration
class StaticResourceConfig : WebFluxConfigurer {

    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        registry.addResourceHandler("/tide-app/**")
            .addResourceLocations("classpath:/static/tide-app/")
            .setCacheControl(CacheControl.noCache())
            .setUseLastModified(false)
            .setEtagGenerator(::contentEtag)
    }

    // caddy 가 압축해 내보내므로 바이트까지 같다는 뜻의 강한 ETag 는 쓰지 않는다.
    private fun contentEtag(resource: Resource): String = "W/\"${resource.inputStream.use(DigestUtils::md5DigestAsHex)}\""
}
