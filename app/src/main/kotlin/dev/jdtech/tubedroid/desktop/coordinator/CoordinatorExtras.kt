package dev.jdtech.tubedroid.desktop.coordinator

import dev.jdtech.jellyfin.coordinator.CoordinatorConfig
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.tubearchivist.TaChannel
import dev.jdtech.jellyfin.tubearchivist.TaVideo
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

/**
 * The coordinator's contract v0.14 parts that the shared library doesn't read yet (0.17.0):
 * `newest_download` and the kept subscriber counts on every channel's size, and TubeArchivist's
 * video objects on Continue watching (`video=1`, feature `video_objects`). Each saves the app a
 * request per channel or per video. Drop this once the library has them.
 *
 * The device token goes to the coordinator's own address alone, in `Authorization`, never in an
 * address; redirects aren't followed, so it can't be carried anywhere else.
 */
class CoordinatorExtras(
    private val config: CoordinatorConfig,
    private val coordinator: Coordinator,
) {
    private val client =
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
        isLenient = true
    }

    /**
     * Every channel's size, newest download and subscribers (contract v0.10 and v0.14), or null
     * without `channel_sizes`, its first count, or an answer.
     */
    suspend fun channelSizes(): ChannelSizes? {
        if (!coordinator.has(CoordinatorFeature.CHANNEL_SIZES)) return null
        val url = url("api/channels/sizes") { addQueryParameter("sort", "name") } ?: return null
        return get(url)
            ?.let { json.decodeFromString(ChannelSizes.serializer(), it) }
            ?.takeIf { it.indexed != null }
    }

    /**
     * Continue watching with TubeArchivist's video on each entry (v0.14), or null without
     * `progress` and `video_objects`, or an answer.
     */
    suspend fun continueWithVideos(limit: Int): List<ContinueEntry>? {
        if (!coordinator.has(CoordinatorFeature.PROGRESS)) return null
        if (!coordinator.has(VIDEO_OBJECTS)) return null
        val url =
            url("api/continue") {
                addQueryParameter("limit", limit.toString())
                addQueryParameter("video", "1")
            } ?: return null
        return get(url)?.let { json.decodeFromString(ContinueAnswer.serializer(), it).items }
    }

    private fun url(path: String, query: HttpUrl.Builder.() -> Unit): HttpUrl? {
        val base = config.url?.trim()?.trimEnd('/') ?: return null
        val builder = "$base/$path".toHttpUrlOrNull()?.newBuilder() ?: return null
        builder.query()
        return builder.build()
    }

    private suspend fun get(url: HttpUrl): String? {
        val token = config.token?.takeIf { it.isNotBlank() } ?: return null
        if (!config.online) return null
        return withContext(Dispatchers.IO) {
            val request =
                Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful)
                    throw IOException("The coordinator answered ${response.code}")
                response.body.string()
            }
        }
    }

    @Serializable
    data class ChannelSizes(
        val channels: List<ChannelSize> = emptyList(),
        val indexed: String? = null,
    )

    @Serializable
    data class ChannelSize(
        @SerialName("channel_id") val channelId: String,
        val name: String? = null,
        @SerialName("media_size") val mediaSize: Long = 0,
        val videos: Int = 0,
        val duration: Double = 0.0,
        val subscribers: Long? = null,
        @SerialName("subscribers_kept") val subscribersKept: Boolean = false,
        @SerialName("subscribers_as_of") val subscribersAsOf: String? = null,
        /** When its newest video was downloaded, in seconds since 1970. */
        @SerialName("newest_download") val newestDownload: Long? = null,
        val channel: TaChannel? = null,
    )

    @Serializable private data class ContinueAnswer(val items: List<ContinueEntry> = emptyList())

    @Serializable
    data class ContinueEntry(
        @SerialName("youtube_id") val youtubeId: String? = null,
        @SerialName("updated_at") val updatedAt: String? = null,
        val finished: Boolean = false,
        val video: TaVideo? = null,
    )

    companion object {
        const val VIDEO_OBJECTS = "video_objects"
    }
}
