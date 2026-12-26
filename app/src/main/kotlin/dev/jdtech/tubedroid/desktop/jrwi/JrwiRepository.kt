package dev.jdtech.tubedroid.desktop.jrwi

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jdtech.jellyfin.coordinator.CoordinatorJellyfinLink
import dev.jdtech.jellyfin.coordinator.CoordinatorJrwiLink
import dev.jdtech.jellyfin.coordinator.CoordinatorWriteTarget.JELLYFIN
import dev.jdtech.jellyfin.coordinator.CoordinatorWriteTarget.TUBEARCHIVIST
import dev.jdtech.jellyfin.jrwi.JrwiAfter
import dev.jdtech.jellyfin.jrwi.JrwiApi
import dev.jdtech.jellyfin.jrwi.JrwiApiException
import dev.jdtech.jellyfin.jrwi.JrwiFeature
import dev.jdtech.jellyfin.jrwi.JrwiItem
import dev.jdtech.jellyfin.jrwi.JrwiProgress
import dev.jdtech.jellyfin.jrwi.JrwiShow
import dev.jdtech.jellyfin.jrwi.JrwiTranscript
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.tubedroid.desktop.HeldSave
import dev.jdtech.tubedroid.desktop.KeptPages
import dev.jdtech.tubedroid.desktop.coordinator.Links
import dev.jdtech.tubedroid.desktop.coordinator.ProgressSync
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinClient
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import java.io.IOException
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jellyfin.sdk.model.api.BaseItemDto

/**
 * What the pages and the players share about the JRWI archive: its shows by name, how far each
 * episode was played as last saved from here, where its archived videos are on Jellyfin, and the
 * saves themselves, which keep an episode's video and audio on one position and one watched state
 * (the archive's own record, plus Jellyfin's or TubeArchivist's for the video).
 */
class JrwiRepository(
    val api: JrwiApi,
    private val jellyfin: JellyfinClient,
    private val ta: TaApi,
    private val links: Links? = null,
    /** The coordinator's side of progress, which copies places itself once it writes them. */
    private val sync: ProgressSync? = null,
) {
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

    /** The archive's numbers as its stats page last worked them out. */
    val statsCache = JrwiStatsCache()

    /**
     * What's kept on this PC with the downloads, which stands in while the archive can't be
     * reached. Set once the app is put together.
     */
    var kept: KeptPages? = null

    /**
     * An item by any of its posts, or as it's kept on this PC when the archive can't be reached,
     * with [onKept] told so.
     */
    suspend fun item(postId: Long, onKept: () -> Unit = {}): JrwiItem =
        kept?.item(postId, onKept) ?: api.getItem(postId)

    // Shows

    /** The archive's shows, as last read. Pages show names from here without asking again. */
    var shows by mutableStateOf<List<JrwiShow>>(emptyList())
        private set

    private var showsReadAt = 0L
    private val showsLock = Mutex()

    /** The archive's shows, read again when they're older than a few minutes or with [fresh]. */
    suspend fun loadShows(fresh: Boolean = false): List<JrwiShow> = showsLock.withLock {
        val now = System.currentTimeMillis()
        if (fresh || shows.isEmpty() || now - showsReadAt > SHOWS_KEPT_MS) {
            try {
                shows = api.getShows()
                showsReadAt = now
                kept?.keepShows(shows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Without the archive, the shows as last read here, in its order
                val pages = kept
                if (shows.isEmpty() && pages != null && pages.unreachable(e)) {
                    shows = pages.keptShows().ifEmpty { throw e }
                } else if (shows.isEmpty()) throw e
            }
        }
        shows
    }

    /**
     * A show's name. When the shows can't be read, it's the name a download of the show has, or
     * else the show's ID.
     */
    suspend fun showName(showId: String): String =
        try {
            loadShows().firstOrNull { it.id == showId }?.name ?: showId
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            kept?.showName(showId) ?: showId
        }

    // Progress, as last saved from this app, so lists show it without loading again

    private val saved = mutableStateMapOf<Long, JrwiProgress>()

    /**
     * How far [item] was played: what this app saved last, or else what the archive gave with it.
     */
    fun progressOf(item: JrwiItem): JrwiProgress? = saved[item.itemId ?: item.id] ?: item.progress

    /** Whether [item] counts as watched. */
    fun finished(item: JrwiItem): Boolean = progressOf(item)?.finished == true

    /**
     * What the archive held for [item] right after this app last saved its place there. Null when
     * it hasn't saved one, and while a save is still waiting to be sent.
     */
    fun keptFor(item: JrwiItem): JrwiProgress? =
        saved[item.itemId ?: item.id]?.takeIf { it.updatedAt != null }

    /** How far through [item] it was played, from 0 to 1; null unless partly played. */
    fun playedFraction(item: JrwiItem): Float? {
        val progress = progressOf(item)?.takeIf { !it.finished && it.position > 0 } ?: return null
        val versionLength =
            if (progress.postId == item.audio?.postId) item.audio?.duration
            else item.video?.duration
        val length = progress.duration ?: versionLength ?: item.duration ?: return null
        if (length <= 0) return null
        return (progress.position / length).toFloat().coerceIn(0f, 1f)
    }

    /**
     * How far the episode was played, in the timeline of its video or, with [audio], its audio.
     * Null without that version, or when the archive can't be reached.
     */
    suspend fun progress(item: JrwiItem, audio: Boolean): JrwiProgress? {
        val postId = (if (audio) item.audio?.postId else item.video?.postId) ?: return null
        return try {
            // A save that's still waiting goes first, so it isn't read over. When that can't be
            // sent, the archive can't be asked either
            if (!sendWaiting()) return null
            api.getProgress(postId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * How far the episode was played as far as this PC knows, in the timeline of its video or, with
     * [audio], its audio: what waits to be saved, what was saved from here last, or what the
     * archive gave with the item. For starting it while the archive can't be reached.
     */
    fun lastKnown(item: JrwiItem, audio: Boolean): JrwiProgress? {
        val postId = (if (audio) item.audio?.postId else item.video?.postId) ?: return null
        val known = progressOf(item) ?: return null
        val position =
            when {
                known.postId == null || known.postId == postId -> known.position
                audio -> item.audioSeconds(known.position)
                else -> item.videoSeconds(known.position)
            }
        val duration = known.duration.takeIf { known.postId == null || known.postId == postId }
        return known.copy(postId = postId, position = position, duration = duration)
    }

    /** [progress], or what this PC knows when the archive can't be reached. */
    suspend fun progressOrKnown(item: JrwiItem, audio: Boolean): JrwiProgress? =
        progress(item, audio) ?: lastKnown(item, audio)

    // Saves the archive couldn't be reached for, the newest per episode, sent with their time.
    // They're kept on this PC too, so that they outlast the app being closed

    private val waiting = ConcurrentHashMap<Long, HeldSave>()

    private fun hold(itemId: Long, save: HeldSave) {
        waiting[itemId] = save
        kept?.holdSave(itemId, save)
        // Shown as played to here meanwhile
        saved[itemId] =
            JrwiProgress(save.postId, save.position, save.duration, save.finished == true, null)
    }

    /**
     * The saves that waited when the app was last closed: shown, and sent if the archive's back.
     */
    suspend fun takeHeld(saves: Map<Long, HeldSave>) {
        for ((itemId, save) in saves) {
            if (waiting.putIfAbsent(itemId, save) != null) continue
            saved[itemId] =
                JrwiProgress(save.postId, save.position, save.duration, save.finished == true, null)
        }
        try {
            sendWaiting()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {}
    }

    /**
     * Sends what was played while the archive couldn't be reached, before anything of other
     * devices' is read, so an older place doesn't win. Quietly: what can't be sent waits on.
     */
    suspend fun sendHeldFirst() {
        if (waiting.isEmpty()) return
        try {
            sendWaiting()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {}
    }

    /** Returns false when the archive couldn't be reached. */
    private suspend fun sendWaiting(): Boolean {
        for ((itemId, save) in waiting.entries.toList()) {
            try {
                val taken =
                    putProgress(
                        save.postId,
                        save.position,
                        save.duration,
                        save.finished,
                        save.madeAt,
                    )
                if (waiting.remove(itemId, save)) kept?.saveSent(itemId)
                saved[itemId] = taken
                kept?.noteProgress(itemId, taken)
            } catch (e: CancellationException) {
                throw e
            } catch (_: JrwiApiException) {
                // The archive won't take it, which another try won't change
                if (waiting.remove(itemId, save)) kept?.saveSent(itemId)
            } catch (_: IOException) {
                return false
            }
        }
        return true
    }

    /**
     * The video was played to [seconds]. Saved under the video's own post, which also moves the
     * audio, if there is one, to the same moment. [ended] says it played to its end. Returns
     * whether the episode now counts as watched.
     */
    suspend fun videoPlayed(
        item: JrwiItem,
        seconds: Double,
        playerDuration: Double?,
        ended: Boolean,
    ): Boolean {
        val video = item.video ?: return false
        val before = finished(item)
        val kept =
            save(
                item,
                video.postId,
                if (ended) 0.0 else seconds,
                video.duration ?: playerDuration,
                ended,
            )
        return kept?.finished == true && !before
    }

    /**
     * The audio was played to [seconds]. Saved in the archive every time; [handOff] also moves the
     * video to the same moment, on Jellyfin or TubeArchivist, which happens when it's paused or
     * left rather than every few seconds.
     */
    suspend fun audioPlayed(
        item: JrwiItem,
        seconds: Double,
        playerDuration: Double?,
        ended: Boolean,
        handOff: Boolean,
    ) {
        val audio = item.audio ?: return
        val kept =
            save(
                item,
                audio.postId,
                if (ended) 0.0 else seconds,
                audio.duration ?: playerDuration,
                ended,
            )
        val finished = kept?.finished == true
        if (!handOff && !finished) return
        runCatching { moveVideo(item, item.videoSeconds(seconds), finished) }
            .onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Marks both the video and the audio watched, or both not watched. While the archive can't be
     * reached, that waits on this PC as a place does, and the video's own copy isn't told.
     */
    suspend fun setWatched(item: JrwiItem, watched: Boolean) {
        // The archive's one record covers both versions, so either post will do
        val postId = item.video?.postId ?: item.audio?.postId ?: return
        val duration = if (item.video != null) item.video?.duration else item.audio?.duration
        val itemId = item.itemId ?: item.id
        val taken =
            try {
                putProgress(postId, 0.0, duration, watched, null)
            } catch (e: JrwiApiException) {
                throw e
            } catch (_: IOException) {
                hold(
                    itemId,
                    HeldSave(postId, 0.0, duration, watched, OffsetDateTime.now().toString()),
                )
                return
            }
        if (waiting.remove(itemId) != null) kept?.saveSent(itemId)
        saved[itemId] = taken
        kept?.noteProgress(itemId, taken)
        val video = item.video ?: return
        // The coordinator copies the archive's mark itself once it writes places
        if (sync?.coordinatorWrites() == true) return
        if (video.isYoutube) {
            val youtubeId = video.youtubeId ?: return
            if (ta.isConfigured) {
                copied(TUBEARCHIVIST, youtubeId, null, watched, video.postId) {
                    ta.setWatched(youtubeId, watched)
                }
            }
            return
        }
        val episodeId = episodeId(item) ?: return
        copied(JELLYFIN, Links.jellyfinId(episodeId), null, watched, video.postId) {
            jellyfin.setPlayed(episodeId, watched)
        }
    }

    // A JRWI place or mark copied to TubeArchivist or Jellyfin, reported for the coordinator's
    // comparison
    private suspend fun copied(
        target: String,
        id: String,
        position: Double?,
        watched: Boolean?,
        postId: Long,
        write: suspend () -> Unit,
    ) {
        try {
            write()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            sync?.wrote(target, id, position, watched, null, postId.toString(), e)
            throw e
        }
        sync?.wrote(target, id, position, watched, null, postId.toString())
    }

    /** Marks the video's own copy played, once the archive counts the episode as watched. */
    suspend fun markVideoPlayed(item: JrwiItem) {
        runCatching { moveVideo(item, 0.0, finished = true) }
            .onFailure { if (it is CancellationException) throw it }
    }

    /** Hands a position, or watched, on to where the item's video is kept. */
    private suspend fun moveVideo(item: JrwiItem, videoSeconds: Double, finished: Boolean) {
        val video = item.video ?: return
        // The coordinator copies the archive's places itself once it writes them
        if (sync?.coordinatorWrites() == true) return
        val place = videoSeconds.takeUnless { finished }
        val mark = true.takeIf { finished }
        if (video.isYoutube) {
            val youtubeId = video.youtubeId ?: return
            if (!ta.isConfigured) return
            copied(TUBEARCHIVIST, youtubeId, place, mark, video.postId) {
                if (finished) ta.setWatched(youtubeId, true)
                else ta.postProgress(youtubeId, videoSeconds)
            }
            return
        }
        val episodeId = episodeId(item) ?: return
        copied(JELLYFIN, Links.jellyfinId(episodeId), place, mark, video.postId) {
            if (finished) jellyfin.setPlayed(episodeId, true)
            else jellyfin.setPosition(episodeId, videoSeconds)
        }
    }

    /**
     * Saves progress in the archive and tells the lists showing [item]. When the archive can't be
     * reached, the save waits here and goes with the next one, with the time it was made.
     */
    private suspend fun save(
        item: JrwiItem,
        postId: Long,
        position: Double,
        duration: Double?,
        ended: Boolean,
    ): JrwiProgress? {
        val itemId = item.itemId ?: item.id
        // The archive decides when an episode counts as watched (contract v0.22), unless it played
        // to its end; an older archiver is told by the phone app's rule, at 90%
        val finished: Boolean? =
            when {
                ended -> true
                decidesWatched() -> null
                else -> duration != null && duration > 0 && position >= duration * OWN_WATCHED_AT
            }
        return try {
            sendWaiting()
            putProgress(postId, position, duration, finished, null).also {
                // Newer than a save of the same episode that still waited
                if (waiting.remove(itemId) != null) kept?.saveSent(itemId)
                saved[itemId] = it
                kept?.noteProgress(itemId, it)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: JrwiApiException) {
            System.err.println("The archiver refused progress of $postId: ${e.message}")
            null
        } catch (_: IOException) {
            hold(
                itemId,
                HeldSave(postId, position, duration, finished, OffsetDateTime.now().toString()),
            )
            saved[itemId]
        }
    }

    // What the archiver has, from its ping

    private var pinged: Pinged? = null

    private class Pinged(val base: String, val at: Long, val watched: Boolean)

    /** Whether the archiver marks episodes watched itself when a save doesn't say (v0.22). */
    private suspend fun decidesWatched(): Boolean {
        val base = api.baseUrl ?: return false
        val now = System.currentTimeMillis()
        pinged?.let { if (it.base == base && now - it.at < PING_KEPT_MS) return it.watched }
        val watched =
            try {
                api.has(FEATURE_WATCHED)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        // Not kept when it couldn't be read, so it's asked again with the next save
        if (watched != null) pinged = Pinged(base, now, watched)
        return watched == true
    }

    /**
     * `PUT /api/progress/{postId}`, leaving `finished` out when it's null so the archiver decides.
     * The shared API module always sends it, as the phone app does, so this goes out from here.
     */
    private suspend fun putProgress(
        postId: Long,
        position: Double,
        duration: Double?,
        finished: Boolean?,
        madeAt: String?,
    ): JrwiProgress =
        withContext(Dispatchers.IO) {
            val url =
                api.fileUrl("/api/progress/$postId")?.toHttpUrlOrNull()
                    ?: throw IOException("The JRWI archiver is not set up")
            val body = buildJsonObject {
                put("position", position)
                duration?.let { put("duration", it) }
                finished?.let { put("finished", it) }
                madeAt?.let { put("updated_at", it) }
            }
                .toString()
                .toRequestBody(JSON_TYPE)
            val request =
                Request.Builder()
                    .url(url)
                    .put(body)
                    .apply { api.authHeader?.let { header("Authorization", it) } }
                    .build()
            client.newCall(request).execute().use { response ->
                val text = response.body.string()
                if (!response.isSuccessful) {
                    throw JrwiApiException(response.code, "The archiver answered ${response.code}")
                }
                api.json.decodeFromString(JrwiProgress.serializer(), text)
            }
        }

    /** How many seconds before the end an episode counts as watched, from the ping, or null. */
    suspend fun watchedLeft(): Double? =
        withContext(Dispatchers.IO) {
            val url = api.fileUrl("/api/ping")?.toHttpUrlOrNull() ?: return@withContext null
            try {
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    val json = api.json.parseToJsonElement(response.body.string()) as? JsonObject
                    (json?.get("watched_left") as? JsonPrimitive)?.doubleOrNull
                }
            } catch (_: Exception) {
                null
            }
        }

    // Where the archive's videos are on Jellyfin

    private val episodeIds = ConcurrentHashMap<Long, UUID>()
    private val postIds = ConcurrentHashMap<UUID, Long>()

    /** Jellyfin's copy of the item's archived video, or null when Jellyfin doesn't have it. */
    suspend fun episodeId(item: JrwiItem): UUID? {
        val video = item.video?.takeIf { !it.isYoutube } ?: return null
        if (!jellyfin.isSignedIn) return null
        episodeIds[video.postId]?.let {
            return it
        }
        // The coordinator's link table, once it has read Jellyfin whole
        links?.one(Links.Needs.JELLYFIN, jrwiPost = video.postId)?.let { linked ->
            val id = linked.link?.jellyfinFromJrwi?.id?.let { Links.jellyfinId(it) }
            if (id != null) {
                episodeIds[video.postId] = id
                postIds[id] = video.postId
            }
            return id
        }
        return try {
            val showName = showName(item.show)
            val shows = jellyfin.seriesNamed(showName.trim().take(SEARCH_LENGTH))
            // The show of that name first, in case another library has a show like it
            val inOrder = shows.sortedByDescending { it.name.equals(showName, ignoreCase = true) }
            for (show in inOrder) {
                jellyfin.episodeFiles(show.id).forEach { episode ->
                    episode.jrwiPostId()?.let { postId ->
                        episodeIds[postId] = episode.id
                        postIds[episode.id] = postId
                    }
                }
                episodeIds[video.postId]?.let {
                    return it
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            System.err.println("Couldn't look up ${video.postId} on Jellyfin: $e")
            null
        }
    }

    /** The archive's item of a Jellyfin episode, when that episode is one of its videos. */
    suspend fun itemForEpisode(itemId: UUID, known: BaseItemDto? = null): JrwiItem? {
        if (!api.isConfigured) return null
        return try {
            val postId =
                postIds[itemId]
                    ?: (known?.jrwiPostId() ?: linkedPost(itemId, known))?.also {
                        postIds[itemId] = it
                        episodeIds[it] = itemId
                    }
                    ?: return null
            api.getItem(postId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    // The archive's post of a Jellyfin item: from the item when it's at hand, else from the
    // coordinator's link table, else from Jellyfin
    private suspend fun linkedPost(itemId: UUID, known: BaseItemDto?): Long? {
        if (known != null) return null
        links?.one(Links.Needs.JELLYFIN, jellyfinId = Links.jellyfinId(itemId))?.let { linked ->
            return linked.link
                ?.jellyfin
                ?.firstOrNull { it.source == CoordinatorJellyfinLink.SOURCE_JRWI }
                ?.jrwiPost
        }
        return jellyfin.item(itemId).jrwiPostId()
    }

    /** Jellyfin's copy of the item's archived video, when it was looked up before. */
    fun knownEpisodeId(item: JrwiItem): UUID? = item.video?.let { episodeIds[it.postId] }

    /**
     * What the archive has for a TubeArchivist video. For one of its YouTube-only videos, the item,
     * whose place the archive keeps. For the YouTube upload of an episode whose own video is
     * archived, which plays from Jellyfin and keeps its place there, only the YouTube post's
     * transcript, if it has one. Null for any other video.
     */
    suspend fun matchYoutube(youtubeId: String): JrwiMatch? {
        if (!api.isConfigured) return null
        return try {
            // The coordinator's link table, once it has read the archive whole: most of
            // TubeArchivist's videos aren't the archive's, and that's then known without asking it
            links?.one(Links.Needs.JRWI, youtubeId = youtubeId)?.let { linked ->
                return linkedMatch(youtubeId, linked.link?.jrwi ?: return null)
            }
            val items = api.search(youtubeId = youtubeId, pageSize = 5).items
            val own = items.firstOrNull { it.video?.youtubeId == youtubeId }
            when {
                own != null -> JrwiMatch(own, own.transcriptPost(audio = false))
                items.any { it.transcript } ->
                    api.getPosts(youtubeId = youtubeId, pageSize = 5)
                        .items
                        .firstOrNull { it.transcript }
                        ?.let { JrwiMatch(null, it.id) }
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without the archive, a video on this PC is still the episode it was downloaded as
            val episode = kept?.takeIf { it.unreachable(e) }?.episodeOfVideo(youtubeId)
            episode?.let { JrwiMatch(it, it.transcriptPost(audio = false)) }
        }
    }

    // What the archive has for a YouTube video the link table puts in [jrwi], as matchYoutube says
    private suspend fun linkedMatch(youtubeId: String, jrwi: CoordinatorJrwiLink): JrwiMatch? {
        val upload = jrwi.posts.firstOrNull { it.youtubeId == youtubeId }
        val item = api.getItem(upload?.postId ?: jrwi.posts.firstOrNull()?.postId ?: return null)
        return when {
            item.video?.youtubeId == youtubeId ->
                JrwiMatch(item, item.transcriptPost(audio = false))
            item.transcript && upload != null -> JrwiMatch(null, upload.postId)
            else -> null
        }
    }

    /**
     * How to play the item's video: from TubeArchivist when it's only on YouTube, from Jellyfin
     * when it has the archived file, or else straight from the archive. Null when it has no video,
     * or one on YouTube with TubeArchivist not set up.
     */
    suspend fun videoRequest(
        item: JrwiItem,
        fromStart: Boolean = false,
        startSeconds: Double? = null,
    ): PlayerRequest? {
        val video = item.video ?: return null
        if (video.isYoutube) {
            val youtubeId = video.youtubeId?.takeIf { ta.isConfigured } ?: return null
            return PlayerRequest.Ta(youtubeId, fromStart = fromStart, startSeconds = startSeconds)
        }
        val episodeId = episodeId(item)
        return if (
            episodeId != null && !(kept?.hasVideoOf(item) == true && jellyfinIsAway(episodeId))
        ) {
            PlayerRequest.Jellyfin(episodeId.toString(), fromStart, startSeconds)
        } else {
            PlayerRequest.Jrwi(item.id, audio = false, fromStart, startSeconds)
        }
    }

    /**
     * Whether Jellyfin can't be asked about [episodeId] now. Asked only for a video that's on this
     * PC, which then plays without Jellyfin, with its place kept in the archive.
     */
    private suspend fun jellyfinIsAway(episodeId: UUID): Boolean =
        try {
            jellyfin.item(episodeId)
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            true
        }

    /**
     * The item after [item] as its show's page lists it: in its own tab, oldest first, so in
     * Episodes by season and number. Null at the show's end.
     */
    suspend fun nextInShow(item: JrwiItem): JrwiItem? {
        var found = false
        for (page in 1..NEXT_MAX_PAGES) {
            val result =
                api.getShowItems(
                    showId = item.show,
                    tab = item.tab,
                    page = page,
                    order = "asc",
                    pageSize = NEXT_PAGE_SIZE,
                )
            for (entry in result.items) {
                if (found) return entry
                if (entry.id == item.id) found = true
            }
            if (!result.hasMore) break
        }
        return null
    }

    /**
     * Which version [item] plays in when it follows another episode, for one that has both: the
     * app's rule, which knows what's on this PC and what Settings says.
     */
    @Volatile var playsAsAudio: (JrwiItem) -> Boolean = { false }

    /**
     * How [item] plays when it follows another episode: true as audio, false as video, null when it
     * can't (locked, or with neither). With one version, that one; with both, [playsAsAudio].
     */
    fun followsAsAudio(item: JrwiItem): Boolean? {
        if (item.locked) return null
        val audio = item.audio != null
        val video = item.video != null
        return when {
            !audio && !video -> null
            !video -> true
            !audio -> false
            else -> playsAsAudio(item)
        }
    }

    /**
     * The episode the audio goes on to after [item]: the next in its show, or, while the archive
     * can't be reached, the next of those that are on this PC with their audio.
     */
    suspend fun nextToHear(item: JrwiItem): JrwiItem? = nextOrKept(item, audio = true)

    /**
     * The episode the video goes on to after [item]: the next in its show, or, while the archive
     * can't be reached, the next of those that are on this PC with their video.
     */
    suspend fun nextToSee(item: JrwiItem): JrwiItem? = nextOrKept(item, audio = false)

    private suspend fun nextOrKept(item: JrwiItem, audio: Boolean): JrwiItem? =
        try {
            nextInShow(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val pages = kept?.takeIf { it.unreachable(e) } ?: throw e
            pages.nextKept(item, audio)
        }

    /**
     * What can follow [item] (v0.36, `rolled`): the Just Rolled With It meant to be watched now
     * that it has ended, and the next episode, asked from the post of the version that played,
     * [audio] or the video. Null when no Rolled is about it, without the feature, and while the
     * archive can't be reached. Asked without `kind`, which skipped episodes without that version
     * and could offer a post that isn't the next episode; the version is picked here afterwards.
     */
    suspend fun after(item: JrwiItem, audio: Boolean): JrwiAfter? {
        // Every list and post says which Rolled are about an episode, so most need no request
        if (item.rolled.isEmpty() || api.has(JrwiFeature.ROLLED) == false) return null
        val postId = (if (audio) item.audio?.postId else item.video?.postId) ?: item.id
        return try {
            api.getAfter(postId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * The episode after the last one the Just Rolled With It [rolled] is about: where to go on to
     * when a Rolled ends. Null when it covers none, after the show's last episode, without the
     * feature, and while the archive can't be reached.
     */
    suspend fun episodeAfterRolled(rolled: JrwiItem): JrwiItem? {
        val last = rolled.covers.lastOrNull() ?: return null
        if (api.has(JrwiFeature.ROLLED) == false) return null
        return try {
            api.getAfter(last).next
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Whether the picture at [url] can be shown while the archive can't be reached: kept on this PC
     * with a download.
     */
    fun pictureKept(url: String?): Boolean = kept?.local(url) != null

    // Transcripts: the last two read, for a while, so one that gets timed meanwhile is read again

    private class KeptTranscript(val transcript: JrwiTranscript, val at: Long)

    private val transcripts = LinkedHashMap<Long, KeptTranscript>()

    /** The transcript of the post [postId], timed in that post's timeline once it's timed. */
    suspend fun transcript(postId: Long): JrwiTranscript {
        val now = System.currentTimeMillis()
        synchronized(transcripts) {
            transcripts[postId]?.let { if (now - it.at < TRANSCRIPT_KEPT_MS) return it.transcript }
        }
        val read = kept?.transcript(postId) ?: api.getTranscript(postId)
        synchronized(transcripts) {
            transcripts.remove(postId)
            transcripts[postId] = KeptTranscript(read, now)
            while (transcripts.size > TRANSCRIPTS_KEPT) transcripts.remove(transcripts.keys.first())
        }
        return read
    }

    private companion object {
        const val SHOWS_KEPT_MS = 5 * 60_000L
        const val PING_KEPT_MS = 15 * 60_000L
        const val SEARCH_LENGTH = 60
        const val FEATURE_WATCHED = "watched"
        const val OWN_WATCHED_AT = 0.9
        const val NEXT_PAGE_SIZE = 200
        const val NEXT_MAX_PAGES = 10
        const val TRANSCRIPT_KEPT_MS = 10 * 60_000L
        const val TRANSCRIPTS_KEPT = 2
        val JSON_TYPE = "application/json".toMediaType()
    }
}

/**
 * What the archive has for something that plays from elsewhere: its [item], when it keeps the
 * episode's place, and the post whose transcript follows it, if any.
 */
class JrwiMatch(val item: JrwiItem?, val transcriptPost: Long?)

/**
 * The JRWI post ID of a Jellyfin item: the provider ID from the archiver's .nfo file, or else the
 * `[jrwi-<id>]` tag the archiver puts in its file names.
 */
fun BaseItemDto.jrwiPostId(): Long? {
    providerIds
        ?.entries
        ?.firstOrNull { it.key.equals("jrwi", ignoreCase = true) }
        ?.value
        ?.toLongOrNull()
        ?.let {
            return it
        }
    return JrwiApi.postIdInPath(path ?: mediaSources?.firstOrNull()?.path)
}
