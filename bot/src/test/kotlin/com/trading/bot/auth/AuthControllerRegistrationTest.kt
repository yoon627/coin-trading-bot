package com.trading.bot.auth

import com.trading.bot.api.RequestValidators
import com.trading.bot.persistence.UserRepository
import com.trading.bot.persistence.entity.UserEntity
import com.trading.bot.security.UserSecretsService
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.core.env.StandardEnvironment
import org.springframework.http.HttpStatus
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.http.server.reactive.MockServerHttpResponse
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.web.server.ResponseStatusException
import reactor.core.publisher.Mono
import reactor.core.publisher.Sinks

/** 인터넷에 열린 1인용 봇이라 가입은 계정이 하나도 없을 때만 받는다. */
class AuthControllerRegistrationTest {

    private val userRepository = mockk<UserRepository>()
    private val passwordEncoder = mockk<PasswordEncoder>()
    private val jwtProvider = mockk<JwtProvider> { every { expiration } returns java.time.Duration.ofHours(1) }
    private val secrets = mockk<UserSecretsService>()
    private val controller = AuthController(
        // 해시를 시험 스케줄러 밖의 실제 스레드로 보내면 advanceUntilIdle 이 동시 가입의 겹침을 붙잡지 못한다.
        userRepository, passwordEncoder, jwtProvider, RequestValidators(), secrets, StandardEnvironment(), refreshTokens(), Dispatchers.Unconfined,
    )

    private fun request() = MockServerHttpRequest.post("http://localhost/api/auth/register").build()
    private val password = "long-enough-pass"

    @BeforeEach
    fun setup() {
        every { passwordEncoder.encode(any()) } returns "hash"
        every { secrets.encryptUpbitKeys(null, null) } returns (null to null)
        every { jwtProvider.generateToken(any(), any(), any()) } returns "jwt"
    }

    private suspend fun register(username: String, response: MockServerHttpResponse = MockServerHttpResponse()) =
        runCatching { controller.register(AuthRequest(username, password), request(), response) }

    private fun Result<*>.status() = (exceptionOrNull() as? ResponseStatusException)?.statusCode

    @Test
    fun `registration is refused once an account exists`() = runTest {
        every { userRepository.count() } returns Mono.just(1L)

        val result = register("intruder")

        assertEquals(HttpStatus.FORBIDDEN, result.status(), "$result")
        verify(exactly = 0) { userRepository.save(any()) }
        verify(exactly = 0) { passwordEncoder.encode(any()) }
    }

    @Test
    fun `a closed server refuses before validating the input`() = runTest {
        // 닫힌 서버가 검증 오류로 사용자명 규칙을 알려 줄 이유가 없다.
        every { userRepository.count() } returns Mono.just(1L)

        assertEquals(HttpStatus.FORBIDDEN, register("!!").status())
    }

    @Test
    fun `the first account is created on an empty server`() = runTest {
        every { userRepository.count() } returns Mono.just(0L)
        every { userRepository.save(any()) } answers { Mono.just(firstArg<UserEntity>().copy(id = 1L)) }
        val response = MockServerHttpResponse()

        val result = register("owner", response)

        assertEquals("owner", result.getOrThrow().username)
        verify(exactly = 1) { userRepository.save(any()) }
        assertNotNull(response.cookies.getFirst("token"), "첫 가입은 곧바로 로그인 상태가 된다")
    }

    @Test
    fun `two simultaneous registrations on an empty server create only one account`() = runTest {
        // count 확인과 저장 사이에 두 요청이 겹치면 계정이 둘 생길 수 있어, 저장을 게이트에서 멈춰 겹치게 만든다.
        var saved = 0
        every { userRepository.count() } answers { Mono.just(saved.toLong()) }
        val gate = Sinks.one<Unit>()
        every { userRepository.save(any()) } answers {
            val entity = firstArg<UserEntity>()
            gate.asMono().then(Mono.fromCallable { saved++; entity.copy(id = saved.toLong()) })
        }

        val outcomes = listOf("owner", "intruder").map { name -> async { register(name) } }
        advanceUntilIdle()
        gate.tryEmitValue(Unit)
        val results = outcomes.awaitAll()

        assertEquals(1, saved)
        assertEquals(1, results.count { it.isSuccess }, "$results")
        assertEquals(HttpStatus.FORBIDDEN, results.single { it.isFailure }.status())
    }
}
