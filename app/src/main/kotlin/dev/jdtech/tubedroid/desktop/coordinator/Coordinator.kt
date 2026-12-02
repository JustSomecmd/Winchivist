package dev.jdtech.tubedroid.desktop.coordinator

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** The address and device token of the media coordinator, as Settings keeps them. */
interface CoordinatorConfig {
    val url: String?
    val token: String?
}

/** What the coordinator says it is and has, from its ping (contract v0.1). */
@Serializable
data class CoordinatorPing(
    val name: String = "",
    val version: String? = null,
    val contract: String? = null,
    val features: List<String> = emptyList(),
    val device: CoordinatorDevice? = null,
)

/** The device a token belongs to, as the coordinator's Devices page names it. */
@Serializable
data class CoordinatorDevice(
    val name: String = "",
    val kind: String = "",
    @SerialName("created") val created: String? = null,
)

/** The coordinator turned the token down: unknown, taken back, or a feed reader's. */
class CoordinatorTokenRefused(message: String) : IOException(message)

/** What answered at the address isn't the media coordinator. */
class NotACoordinator(message: String) : IOException(message)

/**
 * The media coordinator, the service on the server that keeps the apps in step (see
 * `claude/coordinator-contract.md`). Phase 0 has only its ping, which tells what it has and whose
 * token this is.
 *
 * The device token goes to the coordinator's own address alone, in `Authorization`, and never in an
 * address. Redirects aren't followed, so it can't be sent on to another one.
 */
class Coordinator(private val config: CoordinatorConfig) {
    private val client =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

    private val json = Json { ignoreUnknownKeys = true }

    /** What the coordinator last said it has, or nothing before it was asked. */
    @Volatile
    var features: Set<String> = emptySet()
        private set

    val isConfigured: Boolean
        get() = !config.url.isNullOrBlank() && !config.token.isNullOrBlank()

    /** Whether the coordinator has [feature], as far as its last ping said. */
    fun has(feature: String): Boolean = isConfigured && feature in features

    /** Asks the coordinator in Settings what it has. */
    suspend fun ping(): CoordinatorPing {
        val url = config.url ?: throw IllegalStateException("No coordinator set up")
        val token = config.token ?: throw IllegalStateException("No coordinator set up")
        return check(url, token).also { features = it.features.toSet() }
    }

    /**
     * Checks an address and token before they're kept: the ping has to come from the media
     * coordinator, and name the device the token belongs to, an app's.
     */
    suspend fun check(url: String, token: String): CoordinatorPing {
        val ping =
            base(url)?.newBuilder()?.addPathSegments("api/ping")?.build()
                ?: throw IllegalArgumentException("Invalid address")
        val request =
            Request.Builder()
                .url(ping)
                .header("Authorization", "Bearer ${token.trim()}")
                .header("Accept", "application/json")
                .build()
        val answer =
            withContext(Dispatchers.IO) {
                client.newCall(request).execute().use { response ->
                    val body = response.body.string()
                    when {
                        response.code == 401 ->
                            throw CoordinatorTokenRefused(
                                "The coordinator doesn't know this token, or it was taken back"
                            )
                        response.isRedirect -> throw NotACoordinator("The address sends elsewhere")
                        !response.isSuccessful ->
                            throw IOException("The coordinator answered ${response.code}")
                    }
                    body
                }
            }
        val found =
            try {
                json.decodeFromString(CoordinatorPing.serializer(), answer)
            } catch (e: Exception) {
                throw NotACoordinator("What answered there isn't the media coordinator")
            }
        if (found.name != NAME) {
            throw NotACoordinator("What answered there isn't the media coordinator")
        }
        val device =
            found.device
                ?: throw CoordinatorTokenRefused("The coordinator didn't say whose token this is")
        if (device.kind != APP_KIND) {
            throw CoordinatorTokenRefused(
                "This token is for the coordinator's ${device.kind.ifBlank { "other" }} side, " +
                    "not for an app"
            )
        }
        return found
    }

    companion object {
        /** What the coordinator calls itself in its ping. */
        const val NAME = "media-coordinator"

        /** The kind of token an app is given, as opposed to the feed reader's. */
        const val APP_KIND = "app"

        /**
         * The coordinator's address as typed, as a web address: only http and https, with nothing
         * after the host and port but a path, which requests go under.
         */
        fun base(url: String): HttpUrl? {
            val parsed = url.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
            if (parsed.query != null || parsed.fragment != null) return null
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
            return parsed
        }
    }
}
