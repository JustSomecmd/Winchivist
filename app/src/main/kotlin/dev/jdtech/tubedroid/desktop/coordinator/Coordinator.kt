package dev.jdtech.tubedroid.desktop.coordinator

import dev.jdtech.jellyfin.coordinator.CoordinatorApi
import dev.jdtech.jellyfin.coordinator.CoordinatorApiException
import dev.jdtech.jellyfin.coordinator.CoordinatorConfig
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorPing
import dev.jdtech.jellyfin.coordinator.CoordinatorServers
import dev.jdtech.jellyfin.coordinator.CoordinatorWatchLater
import dev.jdtech.jellyfin.tubearchivist.TA_WATCH_LATER
import dev.jdtech.jellyfin.tubearchivist.TaChannel
import java.io.IOException
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The coordinator turned the token down: unknown, taken back, or a feed reader's. */
class CoordinatorTokenRefused(message: String) : IOException(message)

/** What answered at the address isn't the media coordinator. */
class NotACoordinator(message: String) : IOException(message)

/**
 * The media coordinator, the service on the server that keeps the apps in step (see
 * `claude/coordinator-contract.md`), through the client in the library both apps share. What
 * Winchivist adds on top is for Settings: an address is taken only as a plain web address, and a
 * token only when the coordinator names it as an app's.
 *
 * The library sends the device token to the coordinator's own address alone, in `Authorization`,
 * never in an address. A redirect to another address goes without it (OkHttp drops `Authorization`
 * when a redirect leaves the scheme, host and port it was for).
 */
class Coordinator(config: CoordinatorConfig) {
    val api = CoordinatorApi(config)

    val isConfigured: Boolean
        get() = api.isConfigured

    /**
     * Whether the coordinator has [feature] now, as far as it can be asked. With [fresh] it's asked
     * again rather than taken from the last 15 minutes, for the features that come and go with the
     * coordinator's own connections. False without a coordinator, or one that can't be reached.
     */
    suspend fun has(feature: String, fresh: Boolean = false): Boolean =
        api.isConfigured && api.has(feature, fresh)

    /**
     * Watch Later as the coordinator last read it (contract v0.7), or null when it can't say: no
     * coordinator, no `watch_later`, or no answer. A null `playlistId` in what it gives means
     * TubeArchivist has no playlist named Watch Later.
     */
    suspend fun watchLater(): CoordinatorWatchLater? = quietly {
        if (has(CoordinatorFeature.WATCH_LATER)) api.getWatchLater() else null
    }

    /**
     * Tells the coordinator Watch Later may have changed, after a video was put in or taken out of
     * the playlist named [name], or it was made, so every device's count follows at once. Answers
     * the new counts, or null when there's nothing to tell or no answer.
     */
    suspend fun watchLaterChanged(name: String): CoordinatorWatchLater? {
        if (!name.trim().equals(TA_WATCH_LATER, ignoreCase = true)) return null
        return quietly {
            if (has(CoordinatorFeature.WATCH_LATER)) api.watchLaterChanged() else null
        }
    }

    /**
     * [count] channels the coordinator picks at random (contract v0.7), the same ones on every
     * device for the day, or null when it can't say.
     */
    suspend fun featuredChannels(count: Int): List<TaChannel>? = quietly {
        if (has(CoordinatorFeature.FEATURED_CHANNELS)) {
            api.getFeaturedChannels(count = count, seed = LocalDate.now().toString()).channels.map {
                it.channel
            }
        } else null
    }

    /** Where the coordinator says each server is (contract v0.8), never with a token. */
    suspend fun servers(): CoordinatorServers? = quietly {
        if (has(CoordinatorFeature.SERVER_ADDRESSES)) api.getServers() else null
    }

    // What the coordinator answers is extra: without it Winchivist looks for itself
    private suspend fun <T> quietly(ask: suspend () -> T?): T? =
        try {
            ask()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    /** Asks the coordinator in Settings what it is and has, and whose the token is. */
    suspend fun ping(): CoordinatorPing =
        try {
            api.getPing()
        } catch (e: CoordinatorApiException) {
            throw if (e.code == 401 || e.code == 403) refused(e) else e
        }

    /**
     * Checks an address and token before they're kept: the ping has to come from the media
     * coordinator, and name the device the token belongs to, an app's.
     */
    suspend fun check(url: String, token: String): CoordinatorPing {
        val address = base(url) ?: throw IllegalArgumentException("Invalid address")
        val found =
            try {
                api.check(address.toString().trimEnd('/'), token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CoordinatorApiException) {
                throw if (e.code == 401 || e.code == 403) refused(e) else e
            } catch (e: SerializationException) {
                throw NotACoordinator(NOT_IT)
            } catch (e: IOException) {
                // The library's word for a ping that names another service
                if (e.message?.startsWith("That address answers as") == true) {
                    throw NotACoordinator(NOT_IT)
                }
                throw e
            }
        if (found.name != NAME) throw NotACoordinator(NOT_IT)
        val device =
            found.device
                ?: throw CoordinatorTokenRefused("The coordinator didn't say whose token this is")
        if (device.kind != APP_KIND) {
            throw CoordinatorTokenRefused(
                "This token is for the coordinator's ${device.kind.ifBlank { "other" }} " +
                    "side, not for an app"
            )
        }
        return found
    }

    private fun refused(e: CoordinatorApiException) =
        CoordinatorTokenRefused(
            if (e.errorCode == CoordinatorApi.WRONG_KIND) {
                "This token is for the feed reader, not for an app"
            } else {
                "The coordinator doesn't know this token, or it was taken back"
            }
        )

    companion object {
        /** What the coordinator calls itself in its ping. */
        const val NAME = "media-coordinator"

        /** The kind of token an app is given, as opposed to the feed reader's. */
        const val APP_KIND = "app"

        private const val NOT_IT = "What answered there isn't the media coordinator"

        /**
         * The coordinator's address as typed, as a web address: only http and https, without a
         * query, a fragment or a user name.
         */
        fun base(url: String): HttpUrl? {
            val parsed = url.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
            if (parsed.query != null || parsed.fragment != null) return null
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
            return parsed
        }
    }
}
