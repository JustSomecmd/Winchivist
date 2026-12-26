package dev.jdtech.tubedroid.desktop.player

import dev.jdtech.jellyfin.jrwi.JrwiItem
import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.jrwi.JrwiMatch
import dev.jdtech.tubedroid.desktop.jrwi.JrwiRepository
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * A JRWI episode played straight from the archive: its audio, or its archived video when Jellyfin
 * doesn't have it. Where it got to is kept in the archive, under the version's own post, and for
 * the audio it's handed on to the video's copy when it's paused or left. The audio goes on to the
 * next episode of its show.
 */
internal class JrwiPlaybackSource(
    private val repository: JrwiRepository,
    private val request: PlayerRequest.Jrwi,
) : PlaybackSource {
    // Each thing played with its episode, as a save can come in after the next one has started
    private val items = ConcurrentHashMap<String, JrwiItem>()
    private var lastSaved = 0L

    // The archive's time on each thing's place when it last took this player's save
    private val told = ConcurrentHashMap<String, String>()

    // The episode after the one playing, looked up once: its ID, then what follows it, if anything
    private var following: Pair<Long, JrwiItem?>? = null

    // The archive couldn't be reached for the episode, which then plays as it's kept on this PC
    private var away = false

    // What can follow an episode when a Just Rolled With It is about it, asked once as it starts:
    // the episode's ID, the Rolled meant for now that has audio, and the next episode with audio
    private class Rolled(val after: Long, val rolled: JrwiItem?, val next: JrwiItem?)

    @Volatile private var rolled: Rolled? = null

    // The Rolled whose next in following is the episode kept from the question at an episode's
    // end, rather than the next Rolled in its tab
    @Volatile private var episodeKeptFor: Long? = null

    override suspend fun first(): PlayItem {
        val item = repository.item(request.postId) { away = true }
        return play(item, fromStart = request.fromStart, startAt = request.startSeconds)
    }

    private suspend fun play(item: JrwiItem, fromStart: Boolean, startAt: Double?): PlayItem {
        val api = repository.api
        val audio = request.audio
        val address =
            (if (audio) item.audio?.url else item.video?.url)
                ?: error("The archive has no file for this version")
        val resume =
            when {
                startAt != null -> startAt.takeIf { it > 1 }
                fromStart -> null
                else -> {
                    // Without the archive, from where this PC last knew it to be
                    val saved =
                        if (away) repository.lastKnown(item, audio)
                        else repository.progressOrKnown(item, audio)
                    saved?.takeIf { !it.finished && it.position > 5 }?.position
                }
            }
        val postId = (if (audio) item.audio?.postId else item.video?.postId) ?: item.id
        val id = "jrwi:${item.id}:${if (audio) "audio" else "video"}"
        items[id] = item
        return PlayItem(
            id = id,
            title = item.title,
            subtitle = repository.showName(item.show),
            url = api.fileUrl(address) ?: error("The JRWI archiver isn't set up"),
            header = api.authHeader?.let { "Authorization: $it" },
            resumeSeconds = resume,
            // For the sound, the archive's picture for audio players when it has one (v0.37).
            // Away from the archive, only when it's kept on this PC: else the episode's own
            picture =
                api.fileUrl(if (audio) item.audio?.image else null)?.takeIf {
                    !away || repository.pictureKept(it)
                } ?: api.fileUrl(item.thumbnail),
            route = Route.JrwiPost(postId),
            jrwi = item,
            jrwiAudio = audio,
            transcriptPost = item.transcriptPost(audio),
        )
    }

    /**
     * The episode after [current] in its show and tab, as the show's page lists it, when it can
     * play in either version. Only the audio goes on through the show.
     */
    private suspend fun nextEpisode(current: PlayItem): JrwiItem? {
        if (!request.audio) return null
        val item = items[current.id] ?: return null
        following?.let { (id, next) -> if (id == item.id) return next }
        val next = repository.nextToHear(item)?.takeIf { repository.followsAsAudio(it) != null }
        following = item.id to next
        return next
    }

    // Whether [next] plays here, as audio, rather than as its video in the video player
    private fun asAudio(next: JrwiItem): Boolean = repository.followsAsAudio(next) == true

    override suspend fun nextTitle(current: PlayItem): String? = nextEpisode(current)?.title

    override suspend fun upNext(current: PlayItem): UpNext? =
        nextEpisode(current)?.let {
            UpNext(it.title, repository.api.fileUrl(it.thumbnail), elsewhere = !asAudio(it))
        }

    override suspend fun next(current: PlayItem): PlayItem? {
        val next = nextEpisode(current)?.takeIf(::asAudio) ?: return null
        // From where it was left, or else from its start
        return play(whole(next), fromStart = false, startAt = null)
    }

    override suspend fun handOff(current: PlayItem, picked: Pick?): PlayerRequest? {
        if (!request.audio) return null
        val item = items[current.id] ?: return null
        val video =
            when (picked) {
                null -> nextEpisode(current)?.takeIf { !asAudio(it) }
                // A Rolled follows the same rule, so one with only its video goes there too
                Pick.ROLLED -> rolledAfter(item).rolled?.takeIf { !asAudio(it) }
                Pick.NEXT -> rolledAfter(item).next?.takeIf { !asAudio(it) }
                Pick.NEXT_OTHER ->
                    rolledAfter(item).next?.takeIf { asAudio(it) && it.video != null }
            } ?: return null
        return repository.videoRequest(video)
    }

    private suspend fun rolledAfter(item: JrwiItem): Rolled {
        rolled?.let { if (it.after == item.id) return it }
        val playable = { it: JrwiItem -> it.takeIf { repository.followsAsAudio(it) != null } }
        if (item.covers.isNotEmpty()) {
            // A Rolled ending: the next Rolled in its tab, and the episode after those it's about,
            // kept from the question at that episode's end when it was played from there
            val nextRolled =
                try {
                    repository.nextToHear(item)?.let(playable)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            val episode =
                following?.takeIf { it.first == item.id && episodeKeptFor == item.id }?.second
                    ?: repository.episodeAfterRolled(item)?.let(playable)
            return Rolled(item.id, nextRolled, episode).also { rolled = it }
        }
        val answer = repository.after(item, audio = true)
        return Rolled(
                item.id,
                answer?.rolledNow?.firstNotNullOfOrNull(playable),
                answer?.next?.let(playable),
            )
            .also { rolled = it }
    }

    override suspend fun afterChoice(current: PlayItem): AfterChoice? {
        if (!request.audio) return null
        val item = items[current.id] ?: return null
        val after = rolledAfter(item)
        val api = repository.api
        val afterRolled = item.covers.isNotEmpty()
        // After a Rolled about the show's last episode there's nothing to choose between
        if (afterRolled && after.next == null) return null
        if (!afterRolled && after.rolled == null) return null
        val next = after.next
        return AfterChoice(
            rolled =
                after.rolled?.let {
                    UpNext(it.title, api.fileUrl(it.thumbnail), elsewhere = !asAudio(it))
                },
            rolledWatched = after.rolled?.progress?.finished == true,
            next =
                next?.let { UpNext(it.title, api.fileUrl(it.thumbnail), elsewhere = !asAudio(it)) },
            afterRolled = afterRolled,
            otherVersion = next != null && next.audio != null && next.video != null,
        )
    }

    override suspend fun choose(current: PlayItem, picked: Pick): PlayItem? {
        val item = items[current.id] ?: return null
        val after = rolledAfter(item)
        val chosen =
            when (picked) {
                Pick.ROLLED -> after.rolled?.takeIf(::asAudio)
                Pick.NEXT -> after.next?.takeIf(::asAudio)
                Pick.NEXT_OTHER -> after.next?.takeIf { !asAudio(it) && it.audio != null }
            } ?: return null
        // After a Rolled chosen at an episode's end, on to the episode after this one, not the
        // Rolled's own next. A Rolled chosen at a Rolled's end works its own out at its end
        if (picked == Pick.ROLLED && item.covers.isEmpty()) {
            following = chosen.id to after.next
            episodeKeptFor = chosen.id
        }
        return play(whole(chosen), fromStart = false, startAt = null)
    }

    // The show's list leaves out what only a single item has, its transcript among them, so an
    // item is read on its own before it plays; as listed when that fails
    private suspend fun whole(listed: JrwiItem): JrwiItem =
        try {
            repository.item(listed.audio?.postId ?: listed.id) { away = true }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            listed
        }

    override suspend fun progress(item: PlayItem, report: PlaybackReport) {
        val now = System.currentTimeMillis()
        if (!report.paused && now - lastSaved < JRWI_SAVE_INTERVAL_MS) return
        lastSaved = now
        save(item, report, ended = false, handOff = report.paused)
    }

    override suspend fun stopped(item: PlayItem, report: PlaybackReport) {
        save(item, report, ended = false, handOff = true)
    }

    override suspend fun ended(item: PlayItem) {
        save(item, PlaybackReport(seconds = 0.0, paused = true), ended = true, handOff = true)
    }

    private suspend fun save(
        play: PlayItem,
        report: PlaybackReport,
        ended: Boolean,
        handOff: Boolean,
    ) {
        val item = items[play.id] ?: return
        if (request.audio) {
            repository.audioPlayed(item, report.seconds, report.duration, ended, handOff)
        } else {
            repository.videoPlayed(item, report.seconds, report.duration, ended)
        }
        told.noteSave(play.id, repository, item)
    }

    override suspend fun newerPlace(item: PlayItem): Double? {
        val episode = items[item.id] ?: return null
        return archiveMovedOn(repository, episode, request.audio, told, item.id)
    }
}

// Remembers the archive's time on [item]'s place after this player's save, or forgets it when the
// save hasn't got through: it then can't be told from another device's
private fun MutableMap<String, String>.noteSave(
    key: String,
    repository: JrwiRepository,
    item: JrwiItem,
) {
    val at = repository.keptFor(item)?.updatedAt
    if (at != null) put(key, at) else remove(key)
}

/**
 * Where the archive has [episode] now, in the timeline of its video or, with [audio], its audio,
 * when something other than this player saved that: the archive's time on it is then another than
 * the one it gave this player's last save, kept in [told] under [key]. Times are compared rather
 * than places, so it needs no margin and not this PC's clock. Null when nothing else saved since,
 * when this player hasn't saved yet, when the archive counts the episode as finished or has it at
 * its start, and when the archive can't be reached.
 */
private suspend fun archiveMovedOn(
    repository: JrwiRepository,
    episode: JrwiItem,
    audio: Boolean,
    told: MutableMap<String, String>,
    key: String,
): Double? {
    val mine = told[key] ?: return null
    val theirs = repository.progress(episode, audio) ?: return null
    val at = theirs.updatedAt ?: return null
    if (at == mine) return null
    // Known from here on, so it's gone to once
    told[key] = at
    return theirs.position.takeIf { !theirs.finished && it > 0 }
}

/**
 * Keeps a JRWI episode's place in the archive as well while its video plays from Jellyfin or
 * TubeArchivist, wherever it was started from. [find] gives what the archive has for what plays, or
 * null when it isn't one of the archive's. With [resume], it starts from the archive's position,
 * being the newest, as every app and the web app save there.
 */
internal class JrwiLinkedSource(
    private val inner: PlaybackSource,
    private val repository: JrwiRepository,
    private val resume: Boolean,
    private val find: suspend (PlayItem) -> JrwiMatch?,
) : PlaybackSource by inner {
    private val items = ConcurrentHashMap<String, JrwiItem>()
    private var lastSaved = 0L

    // The archive's time on each thing's place when it last took this player's save
    private val told = ConcurrentHashMap<String, String>()

    override suspend fun first(): PlayItem = link(inner.first(), resume = resume)

    override suspend fun next(current: PlayItem): PlayItem? =
        inner.next(current)?.let { link(it, resume = false) }

    override suspend fun playlistItem(videoId: String): PlayItem? =
        inner.playlistItem(videoId)?.let { link(it, resume = true) }

    /** The same thing again, still the archive's episode it was. */
    override suspend fun reload(current: PlayItem, seconds: Double): PlayItem? =
        inner
            .reload(current, seconds)
            ?.copy(
                jrwi = current.jrwi,
                jrwiAudio = current.jrwiAudio,
                transcriptPost = current.transcriptPost,
                route = current.route,
            )

    private suspend fun link(play: PlayItem, resume: Boolean): PlayItem {
        val match =
            try {
                find(play)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return play
        // Only the lines, for a video whose place the archive doesn't keep
        val item = match.item ?: return play.copy(transcriptPost = match.transcriptPost)
        items[play.id] = item
        val linked =
            play.copy(
                jrwi = item,
                transcriptPost = match.transcriptPost,
                route = Route.JrwiPost(item.video?.postId ?: item.id),
            )
        if (!resume) return linked
        val saved = repository.progressOrKnown(item, audio = false) ?: return linked
        return if (!saved.finished && saved.position > 5) {
            linked.copy(resumeSeconds = saved.position)
        } else {
            linked
        }
    }

    override suspend fun progress(item: PlayItem, report: PlaybackReport) {
        inner.progress(item, report)
        archive(item, report, always = report.paused)
    }

    override suspend fun stopped(item: PlayItem, report: PlaybackReport) {
        inner.stopped(item, report)
        archive(item, report, always = true)
    }

    override suspend fun ended(item: PlayItem) {
        inner.ended(item)
        items[item.id]?.let { repository.videoPlayed(it, 0.0, null, ended = true) }
    }

    /**
     * For one of the archive's episodes the archive is asked, as its pages start the episode from
     * the archive's place; for anything else, the server it plays from.
     */
    override suspend fun newerPlace(item: PlayItem): Double? {
        val episode = items[item.id] ?: return inner.newerPlace(item)
        return archiveMovedOn(repository, episode, audio = false, told, item.id)
    }

    private suspend fun archive(play: PlayItem, report: PlaybackReport, always: Boolean) {
        val item = items[play.id] ?: return
        val now = System.currentTimeMillis()
        if (!always && now - lastSaved < JRWI_SAVE_INTERVAL_MS) return
        lastSaved = now
        val nowWatched =
            repository.videoPlayed(item, report.seconds, report.duration, ended = false)
        told.noteSave(play.id, repository, item)
        // The archive decides when an episode counts as watched; the video's own copy follows
        if (nowWatched) repository.markVideoPlayed(item)
    }
}

/**
 * Where [request] plays from and reports back to, for either player. With the JRWI archive
 * connected, an episode of its that plays from TubeArchivist or Jellyfin keeps its place in the
 * archive too, and brings its transcript.
 */
internal fun playbackSource(app: AppGraph, request: PlayerRequest): PlaybackSource {
    val source = FromThisPc(serverSource(app, request), app)
    return if (app.settings.isJrwiConfigured) ThroughShow(source, app) else source
}

/**
 * Goes through a JRWI show. After the video of one of the archive's episodes, what plays next is
 * the show's next episode, as the show's page lists them: the item after it in its own tab, so in
 * Episodes by season and number, across seasons. That's in place of what [start] would go on to,
 * which is the next file of Jellyfin's season, or nothing for a video straight from the archive.
 * The Up next card and Autoplay then go through the show as they do through a playlist.
 *
 * The next episode plays from wherever its own page would play it (TubeArchivist, Jellyfin or the
 * archive itself, and this PC's copy first), from where the archive has it. So each thing played is
 * reported to the source it came from.
 *
 * Left as they were: a playlist, whose own order comes first; an episode's audio, which goes
 * through the show by itself; and anything that isn't the archive's. It stops at the show's end and
 * before an item without a video, as the audio stops before one without audio.
 */
private class ThroughShow(private val start: PlaybackSource, private val app: AppGraph) :
    PlaybackSource by start {
    // Where each thing played came from. The next episode can be another server's
    private val owners = ConcurrentHashMap<String, PlaybackSource>()

    // Where what plays now came from
    @Volatile private var playing: PlaybackSource = start

    // What follows an episode, looked up once: the episode's ID, the next one, how its video plays
    // here and its audio in the audio player, and whether it plays as audio when nothing else is
    // asked for
    private data class Following(
        val after: Long,
        val item: JrwiItem?,
        val request: PlayerRequest?,
        val audio: PlayerRequest? = null,
        val asAudio: Boolean = false,
    )

    @Volatile private var following: Following? = null

    // What can follow an episode when a Just Rolled With It is about it, asked once as it starts:
    // the Rolled meant for now and the next episode, each with how it plays
    // What follows an episode or a Rolled: the Rolled meant for now (or the next Rolled), how it
    // plays as its video here and its audio in the audio player, and which of the two by the rule
    private class Rolled(
        val after: Long,
        val rolled: JrwiItem?,
        val rolledRequest: PlayerRequest?,
        val next: Following,
        val rolledAudio: PlayerRequest? = null,
        val rolledAsAudio: Boolean = false,
    )

    /** A Rolled that can play in either version, with both its requests and which it plays in. */
    private suspend fun rolledOf(after: Long, rolled: JrwiItem?, next: Following): Rolled {
        val asAudio =
            rolled?.let { app.jrwi.followsAsAudio(it) } ?: return Rolled(after, null, null, next)
        val video = rolled.takeIf { it.video != null }?.let { app.jrwi.videoRequest(it) }
        val audio = rolled.audio?.let { PlayerRequest.Jrwi(it.postId, audio = true) }
        if (video == null && audio == null) return Rolled(after, null, null, next)
        return Rolled(
            after,
            rolled,
            video,
            next,
            audio,
            rolledAsAudio = audio != null && (asAudio || video == null),
        )
    }

    @Volatile private var rolled: Rolled? = null

    // The Rolled whose next in following is the episode kept from the question at an episode's
    // end, rather than the next Rolled in its tab
    @Volatile private var episodeKeptFor: Long? = null

    private fun of(item: PlayItem): PlaybackSource = owners[item.id] ?: start

    private fun PlayItem.from(source: PlaybackSource): PlayItem {
        owners[id] = source
        playing = source
        return this
    }

    /** The archive's episode whose video [current] is, when the show says what follows it. */
    private fun episode(current: PlayItem): JrwiItem? =
        current.jrwi?.takeIf { !current.jrwiAudio && !start.isPlaylist }

    private suspend fun after(episode: JrwiItem): Following {
        following?.let { if (it.after == episode.id) return it }
        return following(episode.id, app.jrwi.nextToSee(episode)).also { following = it }
    }

    /**
     * How [next] can follow the episode [after]: its video here, its audio in the audio player, and
     * which of the two plays unless the other is asked for.
     */
    private suspend fun following(after: Long, next: JrwiItem?): Following {
        val asAudio =
            next?.let { app.jrwi.followsAsAudio(it) } ?: return Following(after, null, null)
        val video = next.takeIf { it.video != null }?.let { app.jrwi.videoRequest(it) }
        val audio = next.audio?.let { PlayerRequest.Jrwi(it.postId, audio = true) }
        // As audio by the rule, or when the video can't play here
        return Following(
            after,
            next,
            video,
            audio,
            asAudio = audio != null && (asAudio || video == null),
        )
    }

    // The next episode when there's one that can play. Null too when it can't be found out now
    private suspend fun playable(episode: JrwiItem): Following? =
        try {
            after(episode).takeIf { it.request != null }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    override suspend fun first(): PlayItem = start.first().from(start)

    private suspend fun rolledAfter(episode: JrwiItem): Rolled {
        rolled?.let { if (it.after == episode.id) return it }
        if (episode.covers.isNotEmpty()) return rolledEnd(episode).also { rolled = it }
        val answer = app.jrwi.after(episode, audio = false)
        // A Rolled in whichever version it has: most have only their audio
        val item = answer?.rolledNow?.firstOrNull { app.jrwi.followsAsAudio(it) != null }
        // With no Rolled about it, the show's own next, as the show's page lists it
        val next =
            if (answer != null) answer.next
            else
                try {
                    app.jrwi.nextToSee(episode)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
        return rolledOf(episode.id, item, following(episode.id, next)).also { rolled = it }
    }

    // A Rolled ending: the next Rolled in its tab, and the episode after those it's about, kept
    // from the question at that episode's end when it was played from there
    private suspend fun rolledEnd(rolled: JrwiItem): Rolled {
        val playable = { it: JrwiItem -> it.takeIf { app.jrwi.followsAsAudio(it) != null } }
        val kept = following?.takeIf { it.after == rolled.id && episodeKeptFor == rolled.id }
        val nextRolled =
            try {
                // The Rolled's own next in its tab, not the episode kept for it
                app.jrwi.nextToSee(rolled)?.let(playable)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        val next = kept ?: following(rolled.id, app.jrwi.episodeAfterRolled(rolled))
        return rolledOf(rolled.id, nextRolled, next)
    }

    /**
     * "Where to next?" at the end of every episode of a show, as on the phone: the Rolled meant for
     * now, if any, and the next episode in the version it plays in, with the other version offered.
     */
    override suspend fun afterChoice(current: PlayItem): AfterChoice? {
        val episode = episode(current) ?: return null
        val after = rolledAfter(episode)
        val rolled = after.rolled
        val following = after.next
        val next = following.item?.takeIf { following.request != null || following.audio != null }
        val afterRolled = episode.covers.isNotEmpty()
        // After a Rolled about the show's last episode there's nothing to choose between
        if (afterRolled && next == null) return null
        if (rolled == null && next == null) return null
        val api = app.jrwi.api
        return AfterChoice(
            rolled =
                rolled?.let {
                    UpNext(it.title, api.fileUrl(it.thumbnail), elsewhere = after.rolledAsAudio)
                },
            rolledWatched = rolled?.progress?.finished == true,
            next =
                next?.let {
                    UpNext(it.title, api.fileUrl(it.thumbnail), elsewhere = following.asAudio)
                },
            afterRolled = afterRolled,
            otherVersion = following.request != null && following.audio != null,
        )
    }

    override suspend fun choose(current: PlayItem, picked: Pick): PlayItem? {
        val episode = episode(current) ?: return null
        val after = rolledAfter(episode)
        val next = after.next
        val request =
            when (picked) {
                Pick.ROLLED -> after.rolledRequest?.takeIf { !after.rolledAsAudio }
                Pick.NEXT -> next.request?.takeIf { !next.asAudio }
                Pick.NEXT_OTHER -> next.request?.takeIf { next.asAudio }
            } ?: return null
        // After a Rolled chosen at an episode's end, on to the episode after this one, not the
        // Rolled's own next. A Rolled chosen at a Rolled's end works its own out at its end
        after.rolled
            ?.takeIf { picked == Pick.ROLLED && episode.covers.isEmpty() }
            ?.let {
                following = next.copy(after = it.id)
                episodeKeptFor = it.id
            }
        val source = FromThisPc(serverSource(app, request), app)
        return source.first().from(source)
    }

    /** The next episode's audio, when that's what was picked or plays unless asked otherwise. */
    override suspend fun handOff(current: PlayItem, picked: Pick?): PlayerRequest? {
        val episode = episode(current) ?: return of(current).handOff(current, picked)
        val after = rolledAfter(episode)
        val next = after.next
        return when (picked) {
            Pick.ROLLED -> after.rolledAudio?.takeIf { after.rolledAsAudio }
            Pick.NEXT -> next.audio?.takeIf { next.asAudio }
            Pick.NEXT_OTHER -> next.audio?.takeIf { !next.asAudio }
            else -> null
        }
    }

    override suspend fun nextTitle(current: PlayItem): String? {
        val episode = episode(current) ?: return of(current).nextTitle(current)
        return playable(episode)?.item?.title
    }

    override suspend fun upNext(current: PlayItem): UpNext? {
        val episode = episode(current) ?: return of(current).upNext(current)
        val next = playable(episode)?.item ?: return null
        return UpNext(next.title, app.jrwi.api.fileUrl(next.thumbnail))
    }

    override suspend fun next(current: PlayItem): PlayItem? {
        val episode = episode(current)
        if (episode == null) {
            val source = of(current)
            return source.next(current)?.from(source)
        }
        val request = playable(episode)?.request ?: return null
        val source = FromThisPc(serverSource(app, request), app)
        return source.first().from(source)
    }

    override val hasQualities: Boolean
        get() = playing.hasQualities

    override suspend fun reload(current: PlayItem, seconds: Double): PlayItem? {
        val source = of(current)
        return source.reload(current, seconds)?.from(source)
    }

    override suspend fun playlistItem(videoId: String): PlayItem? =
        start.playlistItem(videoId)?.from(start)

    override suspend fun started(item: PlayItem, report: PlaybackReport) =
        of(item).started(item, report)

    override suspend fun progress(item: PlayItem, report: PlaybackReport) =
        of(item).progress(item, report)

    override suspend fun stopped(item: PlayItem, report: PlaybackReport) =
        of(item).stopped(item, report)

    override suspend fun ended(item: PlayItem) = of(item).ended(item)

    override suspend fun newerPlace(item: PlayItem): Double? = of(item).newerPlace(item)
}

/**
 * Plays the copy on this PC of what [inner] would stream, when Winchivist downloaded it and it's
 * still there, with the subtitle files that were kept with it. Everything else stays [inner]'s:
 * what plays next, where the place is saved and the segments to skip.
 */
private class FromThisPc(private val inner: PlaybackSource, private val app: AppGraph) :
    PlaybackSource by inner {
    override suspend fun first(): PlayItem = onThisPc(inner.first())

    override suspend fun next(current: PlayItem): PlayItem? =
        inner.next(current)?.let { onThisPc(it) }

    override suspend fun choose(current: PlayItem, picked: Pick): PlayItem? =
        inner.choose(current, picked)?.let { onThisPc(it) }

    override suspend fun reload(current: PlayItem, seconds: Double): PlayItem? =
        inner.reload(current, seconds)?.let { onThisPc(it) }

    override suspend fun playlistItem(videoId: String): PlayItem? =
        inner.playlistItem(videoId)?.let { onThisPc(it) }

    /** The header stays, for the subtitles that still come from the server. */
    private suspend fun onThisPc(item: PlayItem): PlayItem {
        val file = withContext(Dispatchers.IO) { fileOf(item) } ?: return item
        val subtitles =
            item.subtitles.map { subtitle ->
                app.pages.local(subtitle.url)?.let { subtitle.copy(url = it.absolutePath) }
                    ?: subtitle
            }
        return item.copy(url = file.absolutePath, subtitles = subtitles)
    }

    private fun fileOf(item: PlayItem): File? {
        val downloads = app.downloads
        // The archive's episode in the version that plays, wherever it would be streamed from
        item.jrwi?.let { episode ->
            val id = app.jrwiDownloads.idOf(episode, item.jrwiAudio)
            id?.let(downloads::fileOf)?.let {
                return it
            }
        }
        // A TubeArchivist video, or else a file straight from the archive
        return downloads.fileOf(item.id)
            ?: item.url.toHttpUrlOrNull()?.let { downloads.fileOf("jrwi:$it") }
    }
}

private fun serverSource(app: AppGraph, request: PlayerRequest): PlaybackSource {
    val linked = app.settings.isJrwiConfigured
    val resume = !request.fromStart && request.startSeconds == null
    return when (request) {
        is PlayerRequest.Ta -> {
            val plain =
                TaPlaybackSource(
                    app.api,
                    app.settings,
                    app.history,
                    request,
                    app.jellyfin,
                    app.pages,
                    app.progress,
                    app.changes,
                    app.playlists,
                )
            if (linked) {
                JrwiLinkedSource(plain, app.jrwi, resume) { play -> app.jrwi.matchYoutube(play.id) }
            } else {
                plain
            }
        }
        is PlayerRequest.Jellyfin -> {
            val plain = JellyfinPlaybackSource(app.jellyfin, app.settings, request, app.progress)
            if (linked) {
                JrwiLinkedSource(plain, app.jrwi, resume) { play ->
                    app.jrwi.itemForEpisode(UUID.fromString(play.id))?.let { item ->
                        JrwiMatch(item, item.transcriptPost(audio = false))
                    }
                }
            } else {
                plain
            }
        }
        is PlayerRequest.Jrwi -> JrwiPlaybackSource(app.jrwi, request)
    }
}

// How often a playing episode's place is saved in the archive, as the phone app does
private const val JRWI_SAVE_INTERVAL_MS = 15_000L
