package com.sanchitb.boardgame.auth

import org.springframework.beans.factory.config.BeanFactoryPostProcessor
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import org.springframework.context.EnvironmentAware
import org.springframework.context.annotation.Profile
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/**
 * Rules a production JWT signing secret must meet. Messages never include the
 * secret itself. `scripts/check-prod-env.sh` applies the same rules before a
 * deploy; keep the two in step.
 */
object JwtSecretPolicy {
    /** The public fallback in `application.yml`. Anyone can forge tokens with it. */
    const val DEV_DEFAULT = "dev-only-secret-change-me-at-least-32-bytes-please"
    const val MIN_BYTES = 32

    /** Returns why [secret] is unusable in production, or null if it is fine. */
    fun problemWith(secret: String?): String? {
        val value = secret?.trim().orEmpty()
        return when {
            value.isEmpty() -> "is missing or blank"
            value == DEV_DEFAULT -> "is still the public development default"
            value.toByteArray(Charsets.UTF_8).size < MIN_BYTES -> "is shorter than $MIN_BYTES bytes"
            else -> null
        }
    }
}

/**
 * Stops startup under the `prod` profile when the signing secret is unusable.
 * A [BeanFactoryPostProcessor] so it runs before any regular bean exists, and
 * therefore before Flyway touches the database.
 */
@Component
@Profile("prod")
class ProdJwtSecretGuard : BeanFactoryPostProcessor, EnvironmentAware {
    private lateinit var env: Environment

    override fun setEnvironment(environment: Environment) {
        env = environment
    }

    override fun postProcessBeanFactory(beanFactory: ConfigurableListableBeanFactory) {
        val problem = JwtSecretPolicy.problemWith(env.getProperty("auth.jwt.secret")) ?: return
        throw IllegalStateException(
            "Refusing to start with the prod profile: BOARD_GAME_JWT_SECRET (auth.jwt.secret) $problem. " +
                "Set it to a private random value of at least ${JwtSecretPolicy.MIN_BYTES} bytes, " +
                "for example the output of: openssl rand -base64 48",
        )
    }
}
