package dev.jdtech.tubedroid.desktop.player

import dev.jdtech.jellyfin.coordinator.CoordinatorWriteTarget
import dev.jdtech.jellyfin.jrwi.JrwiItem
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.jellyfin.tubearchivist.TaChannel
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.jellyfin.tubearchivist.loadPlaylist
import dev.jdtech.tubedroid.desktop.AppSettings
import dev.jdtech.tubedroid.desktop.KeptPages
import dev.jdtech.tubedroid.desktop.PageChanges
import dev.jdtech.tubedroid.desktop.Playlists
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.WatchHistory
import dev.jdtech.tubedroid.desktop.coordinator.Links
import dev.jdtech.tubedroid.desktop.coordinator.ProgressSync
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinClient
import dev.jdtech.tubedroid.desktop.jellyfin.Languages
import dev.jdtech.tubedroid.desktop.jellyfin.tubeArchivistId
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.MediaSegmentType
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType

/**
 * What to play: a TubeArchivist video, a movie or episode on Jellyfin, or a JRWI episode straight
 * from its archive.
 */
sealed interface PlayerRequest {
    /** Starts at the beginning even when it was watched part of the way. */
    val fromStart: Boolean

    /**
     * Starts at this moment whatever was saved, such as when the sound is handed over to the video
     * or the other way round.
     */
    val startSeconds: Double?

    /** A TubeArchivist video, and the playlist it's played from, if any. */
    data class Ta(
        val videoId: String,
        val playlistId: String? = null,
        override val fromStart: Boolean = false,
        override val startSeconds: Double? = null,
        /**
         * The playlist's videos in the order to play them, as sorted or shuffled on its page; null
         * for the playlist's own order.
         */
        val order: List<String>? = null,
    ) : PlayerRequest

    /** A movie or episode on Jellyfin. Episodes go on to the next one. */
    data class Jellyfin(
        val itemId: String,
        override val fromStart: Boolean = false,
        override val startSeconds: Double? = null,
    ) : PlayerRequest

    /**
     * A JRWI episode straight from the archive, by any of its posts' IDs: its audio, or with
     * [audio] false its archived video, for when Jellyfin doesn't have it.
     */
    data class Jrwi(
        val postId: Long,
        val audio: Boolean,
        override val fromStart: Boolean = false,
        override val startSeconds: Double? = null,
    ) : PlayerRequest

    /** The same, from [seconds] in. */
    fun startingAt(seconds: Double): PlayerRequest =
        when (this) {
            is Ta -> copy(fromStart = false, startSeconds = seconds)
            is Jellyfin -> copy(fromStart = false, startSeconds = seconds)
            is Jrwi -> copy(fromStart = false, startSeconds = seconds)
        }
}

/** A subtitle file next to the video, which mpv adds as a track. */
internal data class ExternalSubtitle(val url: String, val title: String, val language: String?)

/** One thing to play, from either server, as the player needs it. */
internal data class PlayItem(
    val id: String,
    val title: String,
    /** The channel, or the show and episode. */
    val subtitle: String?,
    val url: String,
    /** The header that signs mpv's requests in. */
    val header: String?,
    val resumeSeconds: Double?,
    val subtitles: List<ExternalSubtitle> = emptyList(),
    val segments: List<SkipSegment> = emptyList(),
    /** The audio track to start with, as mpv numbers them; null leaves it to mpv. */
    val audioTrack: Int? = null,
    /** The subtitle track to start with, as mpv numbers them; 0 is none, null leaves it to mpv. */
    val subtitleTrack: Int? = null,
    val trickplay: Trickplay? = null,
    /** A picture of it, for the audio player. */
    val picture: String? = null,
    /** The page of what plays. */
    val route: Route? = null,
    /** The JRWI archive's episode this is, when it's one, and whether it's that one's audio. */
    val jrwi: JrwiItem? = null,
    val jrwiAudio: Boolean = false,
    /** The post whose transcript follows what plays, timed in its timeline, or null. */
    val transcriptPost: Long? = null,
)

/**
 * Jellyfin's preview pictures for the seek bar: [count] pictures of [width] by [height], one every
 * [intervalMs], laid out [columns] by [rows] in each tile.
 */
internal data class Trickplay(
    val width: Int,
    val height: Int,
    val columns: Int,
    val rows: Int,
    val count: Int,
    val intervalMs: Int,
    val tileUrl: (index: Int) -> String,
)

/** Where the player is and what it plays, as told to the server. */
internal data class PlaybackReport(
    val seconds: Double,
    val paused: Boolean,
    val muted: Boolean = false,
    /** From 0 to 100. */
    val volume: Int = 100,
    /** mpv's audio and subtitle tracks; null when there's none or it's off. */
    val audioId: Int? = null,
    val subtitleId: Int? = null,
    /** How long what plays is, as the player has it, or null while it isn't known. */
    val duration: Double? = null,
)

/**
 * What plays next: its title, and its picture where there is one. With [elsewhere], it plays in the
 * other player: a JRWI episode that follows as audio after a video, or the other way round.
 */
internal data class UpNext(val title: String, val picture: String?, val elsewhere: Boolean = false)

/** Which of "Where to next?"'s answers was picked. */
internal enum class Pick {
    /** The Just Rolled With It, or after a Rolled, the next Rolled. */
    ROLLED,
    /** The next episode, in the version it plays in by default. */
    NEXT,
    /** The next episode in its other version: the audio for the video, or the other way round. */
    NEXT_OTHER,
}

/**
 * Where to go after a JRWI episode: the Just Rolled With It meant for now, if any, [rolledWatched]
 * when it was watched to its end already, and the next episode, null after the show's last, with
 * [UpNext.elsewhere] when its version plays in the other player.
 *
 * With [afterRolled], what ended was a Rolled: [rolled] is then the next Rolled in its tab, null
 * when there's none that plays here, and [next] the episode after the last one it's about.
 */
internal data class AfterChoice(
    val rolled: UpNext?,
    val rolledWatched: Boolean,
    val next: UpNext?,
    val afterRolled: Boolean = false,
    /** Whether [next] can also play in its other version, offered as a button of its own. */
    val otherVersion: Boolean = false,
)

/** Where the player's videos come from, and where it reports back to: TubeArchivist or Jellyfin. */
internal interface PlaybackSource {
    suspend fun first(): PlayItem

    /** What plays after [current], if anything, by its title; the whole item loads when it's up. */
    suspend fun nextTitle(current: PlayItem): String?

    /** What plays after [current], with its picture where there is one, for the Up next card. */
    suspend fun upNext(current: PlayItem): UpNext? = nextTitle(current)?.let { UpNext(it, null) }

    /** Whether the stream's quality can be chosen, which Jellyfin's can. */
    val hasQualities: Boolean
        get() = false

    /**
     * [current] again from [seconds] in, as the settings now say to stream it, such as after the
     * quality was changed. Null when there's nothing to load again.
     */
    suspend fun reload(current: PlayItem, seconds: Double): PlayItem? = null

    suspend fun next(current: PlayItem): PlayItem?

    /**
     * When [current] is a JRWI episode to be asked about at its end: the Rolled meant for now and
     * the next episode, to ask which plays. Null for anything else.
     */
    suspend fun afterChoice(current: PlayItem): AfterChoice? = null

    /**
     * What was [picked] after [current], when it plays in this player: its Rolled (or after a
     * Rolled, the next Rolled), or the next episode in one of its versions. After a Rolled chosen
     * at an episode's end, [next] goes on to the episode after [current], not the Rolled's own
     * next. Null when it plays in the other player, which [handOff] then says.
     */
    suspend fun choose(current: PlayItem, picked: Pick): PlayItem? =
        if (picked == Pick.NEXT) next(current) else null

    /**
     * What plays after [current] when it plays in the other player: as [picked] in "Where to
     * next?", or with null, what Up next and the next button play. Null when it plays here.
     */
    suspend fun handOff(current: PlayItem, picked: Pick?): PlayerRequest? = null

    suspend fun started(item: PlayItem, report: PlaybackReport) {}

    suspend fun progress(item: PlayItem, report: PlaybackReport)

    suspend fun stopped(item: PlayItem, report: PlaybackReport) =
        progress(item, report.copy(paused = true))

    /** Played to the end: marked as watched. */
    suspend fun ended(item: PlayItem)

    /**
     * Where another device left [item], in seconds in what plays, when one saved its place on the
     * server since this player last did. Null when none did, when this player hasn't saved a place
     * yet, when the server has it at its start or as watched, and when it can't be told.
     */
    suspend fun newerPlace(item: PlayItem): Double? = null

    /** Whether this plays a playlist, which can start over after its last video. */
    val isPlaylist: Boolean
        get() = false

    /** The playlist's name and its videos in order, for the playlist beside the video. */
    val playlistName: String
        get() = ""

    val playlistVideos: List<TaVideo>
        get() = emptyList()

    /** Loads the playlist again, with how far each video was watched. */
    suspend fun refreshPlaylist() {}

    /** One of the playlist's videos, picked from the playlist, or null if it isn't in it. */
    suspend fun playlistItem(videoId: String): PlayItem? = null

    /** Whether the playlist starts over after its last video. */
    var loop: Boolean
        get() = false
        set(_) {}
}

internal class TaPlaybackSource(
    private val api: TaApi,
    private val settings: AppSettings,
    private val history: WatchHistory,
    private val request: PlayerRequest.Ta,
    /** Told when a video plays here, so every device knows what was played last. */
    private val jellyfin: JellyfinClient? = null,
    /** What's kept on this PC, which stands in while TubeArchivist can't be reached. */
    private val pages: KeptPages? = null,
    /** The media coordinator's side of progress, when one is set up. */
    private val sync: ProgressSync? = null,
    /** Shows where it's got to, and that it's watched, on every page at once. */
    private val changes: PageChanges? = null,
    /** Reads playlists through the coordinator when it can. */
    private val playlists: Playlists? = null,
) : PlaybackSource {
    // This player's own ID, as its saves to the coordinator name it
    private val player = sync?.newPlayer()

    // When the coordinator last kept this player's save of each video
    private val kept = ConcurrentHashMap<String, String>()

    private var playlist: List<TaVideo> = emptyList()
    private var name = ""
    // The channel of each video played, for finding the video in Jellyfin
    private val channels = ConcurrentHashMap<String, TaChannel>()

    // Where this player last told TubeArchivist each video was, once it took it
    private val told = ConcurrentHashMap<String, Double>()

    override val playlistName: String
        get() = name

    override val isPlaylist: Boolean
        get() = playlist.isNotEmpty()

    override val playlistVideos: List<TaVideo>
        get() = playlist

    override suspend fun refreshPlaylist() {
        val playlistId = request.playlistId ?: return
        val (loaded, videos) = loadPlaylist(playlistId)
        name = loaded.name
        if (videos.isNotEmpty()) playlist = inOrder(videos)
    }

    // Through the coordinator when it can, in one request
    private suspend fun loadPlaylist(playlistId: String) =
        playlists?.load(playlistId) ?: api.loadPlaylist(playlistId)

    /** The playlist's videos in the order its page asked for; any it didn't know of after. */
    private fun inOrder(videos: List<TaVideo>): List<TaVideo> {
        val order = request.order ?: return videos
        val place = order.withIndex().associate { (i, id) -> id to i }
        return videos.sortedBy { place[it.youtubeId] ?: Int.MAX_VALUE }
    }

    override suspend fun playlistItem(videoId: String): PlayItem? {
        if (playlist.none { it.youtubeId == videoId }) return null
        return video(videoId).toPlayItem(fromStart = false)
    }

    /** The whole video, or as it's kept on this PC while TubeArchivist can't be reached. */
    private suspend fun video(id: String): TaVideo = pages?.video(id) ?: api.getVideo(id)

    override var loop = false

    override suspend fun first(): PlayItem {
        // Whether the coordinator writes places itself now, asked again as each player opens
        sync?.coordinatorWrites(fresh = true)
        val video = video(request.videoId)
        request.playlistId?.let { id ->
            runCatching { loadPlaylist(id) }
                .getOrNull()
                ?.let { (loaded, videos) ->
                    name = loaded.name
                    playlist = inOrder(videos)
                }
        }
        val item = video.toPlayItem(fromStart = request.fromStart)
        val startAt = request.startSeconds ?: return item
        return item.copy(resumeSeconds = startAt.takeIf { it > 1 })
    }

    /**
     * Notes the video as played, and the playlist as being at it, for Continue watching. Jellyfin
     * is told too: TubeArchivist doesn't keep when a video was played, so the apps go by Jellyfin's
     * dates to put what was played last first, on whichever device that was.
     */
    override suspend fun started(item: PlayItem, report: PlaybackReport) {
        history.played(item.id)
        request.playlistId?.let { history.updatePlaylist(it, playlistName, item.id) }
        // The coordinator keeps when each was played, once it writes places itself
        if (!writesHere()) return
        val episode = jellyfinEpisode(item) ?: return
        jellyfin?.notePlayedNow(episode)
    }

    // Whether this PC writes places and marks to TubeArchivist and Jellyfin, or leaves that to the
    // coordinator, which does once its progress_writes is on
    private suspend fun writesHere(): Boolean = sync?.coordinatorWrites() != true

    // The place goes to the coordinator too, which keeps it with this player's ID
    private suspend fun toCoordinator(
        item: PlayItem,
        seconds: Double,
        duration: Double?,
        finished: Boolean?,
    ) {
        val sync = sync ?: return
        sync
            .save(
                youtubeId = item.id,
                position = seconds,
                duration = duration,
                player = player,
                finished = finished,
            )
            ?.updatedAt
            ?.let { kept[item.id] = it }
    }

    // Each write to TubeArchivist or Jellyfin, for the coordinator's comparison
    private fun wrote(
        target: String,
        id: String,
        position: Double?,
        watched: Boolean?,
        played: String? = null,
        error: Throwable? = null,
    ) {
        sync?.wrote(target, id, position, watched, player, played, error)
    }

    /** Jellyfin's copy of the video, or null when not signed in to Jellyfin or it has none. */
    private suspend fun jellyfinEpisode(item: PlayItem): UUID? {
        val jellyfin = jellyfin?.takeIf { it.isSignedIn } ?: return null
        val channel = channels[item.id]
        return try {
            jellyfin.taEpisodeId(item.id, item.title, channel?.id, channel?.name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The playlist's video after [current], or its first after its last when it loops. */
    private fun nextVideo(current: PlayItem): TaVideo? {
        val index = playlist.indexOfFirst { it.youtubeId == current.id }
        if (index < 0) return null
        return playlist.getOrNull(index + 1) ?: playlist.firstOrNull()?.takeIf { loop }
    }

    override suspend fun nextTitle(current: PlayItem): String? = nextVideo(current)?.title

    override suspend fun upNext(current: PlayItem): UpNext? =
        nextVideo(current)?.let { UpNext(it.title, api.mediaUrl(it.thumbUrl)) }

    override suspend fun next(current: PlayItem): PlayItem? {
        val next = nextVideo(current) ?: return null
        // Starting over plays each video from its start again
        val startingOver = playlist.lastOrNull()?.youtubeId == current.id
        // The playlist's entries are short; the player needs the whole video
        return video(next.youtubeId).toPlayItem(fromStart = startingOver)
    }

    override suspend fun progress(item: PlayItem, report: PlaybackReport) {
        changes?.placed(item.id, report.seconds, finished = false)
        toCoordinator(item, report.seconds, report.duration, finished = null)
        if (writesHere()) {
            try {
                api.postProgress(item.id, report.seconds)
                wrote(CoordinatorWriteTarget.TUBEARCHIVIST, item.id, report.seconds, null)
            } catch (e: IOException) {
                wrote(
                    CoordinatorWriteTarget.TUBEARCHIVIST,
                    item.id,
                    report.seconds,
                    null,
                    error = e,
                )
                // The place waits on this PC until TubeArchivist can be told
                pages?.takeIf { it.unreachable(e) }?.holdPlace(item.id, report.seconds)
                throw e
            }
        }
        told[item.id] = report.seconds
        val pages = pages ?: return
        // The page kept on this PC follows when the player stops, rather than every few seconds
        pages.placeTaken(item.id, seconds = report.seconds.takeIf { report.paused })
        if (pages.holdsForTubeArchivist) pages.sendHeld()
    }

    /**
     * TubeArchivist keeps a video's place without saying when it was saved, so another device's
     * save shows as a place away from the one this player last told it.
     */
    override suspend fun newerPlace(item: PlayItem): Double? {
        // The coordinator knows which device and tab saved each place, and when
        val sync = sync
        // A save it doesn't have, such as the phone's of TubeArchivist's copy in Jellyfin, is
        // still found in TubeArchivist below, which the apps write to until the coordinator does
        if (sync != null && player != null && sync.keeps()) {
            sync.newer(item.id, null, player, kept[item.id])?.let { newer ->
                newer.updatedAt?.let { kept[item.id] = it }
                val place = newer.position
                if (place != null && !newer.finished && place > 0) {
                    told[item.id] = place
                    return place
                }
            }
        }
        val mine = told[item.id] ?: return null
        val player = api.getVideo(item.id).player ?: return null
        val theirs = player.position ?: return null
        if (player.watched || theirs <= 0 || abs(theirs - mine) <= SAME_PLACE_SECONDS) return null
        // Known from here on, so it's gone to once
        told[item.id] = theirs
        return theirs
    }

    /** Where it was left goes to Jellyfin's copy too, as it does when the phone app plays it. */
    override suspend fun stopped(item: PlayItem, report: PlaybackReport) {
        progress(item, report.copy(paused = true))
        if (!writesHere()) return
        val episode = jellyfinEpisode(item) ?: return
        val id = Links.jellyfinId(episode)
        try {
            jellyfin?.setPosition(episode, report.seconds)
            wrote(CoordinatorWriteTarget.JELLYFIN, id, report.seconds, null, played = item.id)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            wrote(CoordinatorWriteTarget.JELLYFIN, id, report.seconds, null, item.id, e)
            throw e
        }
    }

    override suspend fun ended(item: PlayItem) {
        changes?.placed(item.id, null, finished = true)
        toCoordinator(item, 0.0, null, finished = true)
        if (writesHere()) {
            try {
                api.setWatched(item.id, true)
                wrote(CoordinatorWriteTarget.TUBEARCHIVIST, item.id, null, true)
                pages?.placeTaken(item.id, seconds = 0.0, watched = true)
            } catch (e: IOException) {
                wrote(CoordinatorWriteTarget.TUBEARCHIVIST, item.id, null, true, error = e)
                // That it's watched waits on this PC until TubeArchivist can be told
                val kept = pages?.takeIf { it.unreachable(e) } ?: throw e
                kept.holdWatched(item.id, watched = true)
            }
            // Jellyfin's copy is watched too; a playlist carries on whether or not Jellyfin answers
            try {
                jellyfinEpisode(item)?.let { episode ->
                    val id = Links.jellyfinId(episode)
                    try {
                        jellyfin?.setPlayed(episode, true)
                        wrote(CoordinatorWriteTarget.JELLYFIN, id, null, true, played = item.id)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        wrote(CoordinatorWriteTarget.JELLYFIN, id, null, true, item.id, e)
                        throw e
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        } else {
            pages?.placeTaken(item.id, seconds = 0.0, watched = true)
        }
        // The playlist carries on from the next video next time, and is done after its last
        val playlistId = request.playlistId ?: return
        if (playlist.isEmpty()) return
        val next = nextVideo(item)
        if (next != null) {
            history.updatePlaylist(playlistId, playlistName, next.youtubeId)
        } else {
            history.removePlaylist(playlistId)
        }
    }

    private fun TaVideo.toPlayItem(fromStart: Boolean): PlayItem {
        val url = api.mediaUrl(mediaUrl) ?: error("TubeArchivist has no file for this video")
        channel?.let { channels[youtubeId] = it }
        val resume =
            player?.position?.takeIf { position ->
                val length = player?.duration ?: 0.0
                !fromStart &&
                    player?.watched != true &&
                    position > 5 &&
                    (length <= 0 || position < length - 10)
            }
        return PlayItem(
            id = youtubeId,
            title = title,
            subtitle = channel?.name,
            url = url,
            header = api.authHeader?.let { "Authorization: $it" },
            resumeSeconds = resume,
            subtitles =
                subtitles.orEmpty().mapNotNull { subtitle ->
                    val subtitleUrl = api.mediaUrl(subtitle.mediaUrl) ?: return@mapNotNull null
                    ExternalSubtitle(
                        url = subtitleUrl,
                        title =
                            (subtitle.name ?: subtitle.lang) +
                                if (subtitle.source == "auto") " (automatic)" else "",
                        language = subtitle.lang,
                    )
                },
            segments =
                if (settings.sponsorBlock == AppSettings.SPONSORBLOCK_OFF) emptyList()
                else skipSegments(),
            picture = api.mediaUrl(thumbUrl),
            route = Route.Video(youtubeId, request.playlistId),
        )
    }

    private fun TaVideo.skipSegments(): List<SkipSegment> =
        sponsorblock?.segments.orEmpty().mapNotNull { segment ->
            val start = segment.segment.getOrNull(0) ?: return@mapNotNull null
            val end = segment.segment.getOrNull(1) ?: return@mapNotNull null
            // Segments that only mark a point, such as highlights, can't be skipped
            if (end - start < 1.0 || segment.actionType == "poi") return@mapNotNull null
            SkipSegment(
                start,
                end,
                segment.category,
                auto = settings.sponsorBlock == AppSettings.SPONSORBLOCK_AUTO,
            )
        }
}

/**
 * Jellyfin's movies and episodes, played straight from the file on the server, as Jellyfin's own
 * desktop app does: Jellyfin is asked how to play each one first, which gives the file, the tracks
 * the user's settings pick and a play session, and the tracks picked are told back to it.
 */
internal class JellyfinPlaybackSource(
    private val client: JellyfinClient,
    private val settings: AppSettings,
    private val request: PlayerRequest.Jellyfin,
    /** The media coordinator's side of progress, when one is set up. */
    private val sync: ProgressSync? = null,
) : PlaybackSource {
    private val items = mutableMapOf<String, BaseItemDto>()

    // This player's own ID, as its saves to the coordinator name it
    private val player = sync?.newPlayer()

    // When the coordinator last kept this player's save of each item
    private val kept = ConcurrentHashMap<String, String>()

    override val hasQualities: Boolean
        get() = true

    override suspend fun reload(current: PlayItem, seconds: Double): PlayItem? =
        items[current.id]?.toPlayItem(fromStart = false, startAt = seconds)

    /** How each item plays, from what Jellyfin said: its file, play session and tracks. */
    private class Playing(
        val mediaSourceId: String,
        val playSessionId: String?,
        /** Jellyfin's number for each audio track, in mpv's order. */
        val audioIndexes: List<Int>,
        /** Jellyfin's number for each subtitle track, in mpv's order: the file's, then the rest. */
        val subtitleIndexes: List<Int>,
        /** Jellyfin converts it to a lower quality, with one sound track and subtitles as files. */
        val converted: Boolean = false,
    )

    private val playing = mutableMapOf<String, Playing>()

    override suspend fun first(): PlayItem {
        // Whether the coordinator writes places itself now, asked again as each player opens
        sync?.coordinatorWrites(fresh = true)
        val item = client.item(UUID.fromString(request.itemId))
        return item.toPlayItem(fromStart = request.fromStart, startAt = request.startSeconds)
    }

    /** The episode after this one in the show, across seasons. */
    private suspend fun nextEpisode(current: PlayItem): BaseItemDto? {
        val item = items[current.id] ?: return null
        if (item.type != BaseItemKind.EPISODE) return null
        val seriesId = item.seriesId ?: return null
        val episodes = client.episodes(seriesId)
        val index = episodes.indexOfFirst { it.id == item.id }
        return if (index >= 0) episodes.getOrNull(index + 1) else null
    }

    override suspend fun nextTitle(current: PlayItem): String? =
        nextEpisode(current)?.let { episodeTitle(it, settings.hideEpisodeNumbers) }

    override suspend fun upNext(current: PlayItem): UpNext? =
        nextEpisode(current)?.let {
            UpNext(episodeTitle(it, settings.hideEpisodeNumbers), it.picture())
        }

    override suspend fun next(current: PlayItem): PlayItem? {
        val next = nextEpisode(current) ?: return null
        // The list of episodes leaves out the files; the whole item has them
        return client.item(next.id).toPlayItem(fromStart = true)
    }

    override suspend fun started(item: PlayItem, report: PlaybackReport) {
        client.reportStart(state(item, report))
    }

    // Jellyfin's play session is told as before, which its converted streams need; the place goes
    // to the coordinator too
    override suspend fun progress(item: PlayItem, report: PlaybackReport) {
        toCoordinator(item, report.seconds, report.duration, finished = null)
        reported(item, report.seconds) { client.reportProgress(state(item, report)) }
        told[item.id] = report.seconds
    }

    override suspend fun stopped(item: PlayItem, report: PlaybackReport) {
        toCoordinator(item, report.seconds, report.duration, finished = null)
        reported(item, report.seconds) { client.reportStop(state(item, report)) }
        told[item.id] = report.seconds
    }

    private suspend fun toCoordinator(
        item: PlayItem,
        seconds: Double,
        duration: Double?,
        finished: Boolean?,
    ) {
        val sync = sync ?: return
        sync
            .save(
                jellyfinId = UUID.fromString(item.id),
                position = seconds,
                duration = duration,
                player = player,
                finished = finished,
            )
            ?.updatedAt
            ?.let { kept[item.id] = it }
    }

    /**
     * What a TubeArchivist video or a JRWI episode in Jellyfin is, for the coordinator's
     * comparison; null for Jellyfin's own movies and episodes, whose places the coordinator only
     * keeps.
     */
    private fun copyOf(item: PlayItem): String? =
        items[item.id]?.tubeArchivistId()
            ?: item.jrwi?.let { (it.video?.postId ?: it.id).toString() }

    // A write that carries a place of a TubeArchivist video or a JRWI episode, reported as such
    private suspend fun reported(
        item: PlayItem,
        seconds: Double?,
        watched: Boolean? = null,
        write: suspend () -> Unit,
    ) {
        val played = copyOf(item)
        val id = Links.jellyfinId(UUID.fromString(item.id))
        try {
            write()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (played != null) {
                sync?.wrote(
                    CoordinatorWriteTarget.JELLYFIN,
                    id,
                    seconds,
                    watched,
                    player,
                    played,
                    e,
                )
            }
            throw e
        }
        if (played != null) {
            sync?.wrote(CoordinatorWriteTarget.JELLYFIN, id, seconds, watched, player, played)
        }
    }

    // Where this player last told Jellyfin each item was, once it took it
    private val told = ConcurrentHashMap<String, Double>()

    /**
     * Jellyfin's place for the item away from the one this player last told it: another device's.
     * At its start it's left alone, which is where Jellyfin puts a video played to its end or
     * barely begun.
     */
    override suspend fun newerPlace(item: PlayItem): Double? {
        // The coordinator knows which device and tab saved each place, and when
        val sync = sync
        // What it doesn't have is still found in Jellyfin below
        if (sync != null && player != null && sync.keeps()) {
            val youtubeId = items[item.id]?.tubeArchivistId()
            sync.newer(youtubeId, UUID.fromString(item.id), player, kept[item.id])?.let { newer ->
                newer.updatedAt?.let { kept[item.id] = it }
                val place = newer.position
                if (place != null && !newer.finished && place > 0) {
                    told[item.id] = place
                    return place
                }
            }
        }
        val mine = told[item.id] ?: return null
        val userData = client.item(UUID.fromString(item.id)).userData ?: return null
        val theirs = JellyfinClient.seconds(userData.playbackPositionTicks)
        if (theirs <= 0 || abs(theirs - mine) <= SAME_PLACE_SECONDS) return null
        told[item.id] = theirs
        return theirs
    }

    override suspend fun ended(item: PlayItem) {
        toCoordinator(item, 0.0, null, finished = true)
        // A TubeArchivist video's or a JRWI episode's mark is the coordinator's to write once its
        // progress_writes is on; Jellyfin's own items keep theirs here
        if (copyOf(item) != null && sync?.coordinatorWrites() == true) return
        reported(item, null, watched = true) { client.setPlayed(UUID.fromString(item.id), true) }
    }

    /** What's playing, with mpv's tracks put back into Jellyfin's numbers. */
    private fun state(item: PlayItem, report: PlaybackReport): JellyfinClient.PlayState {
        val info = playing[item.id]
        return JellyfinClient.PlayState(
            itemId = UUID.fromString(item.id),
            seconds = report.seconds,
            paused = report.paused,
            muted = report.muted,
            volume = report.volume,
            mediaSourceId = info?.mediaSourceId,
            playSessionId = info?.playSessionId,
            audioStreamIndex = report.audioId?.let { info?.audioIndexes?.getOrNull(it - 1) },
            subtitleStreamIndex =
                if (report.subtitleId == null) -1
                else info?.subtitleIndexes?.getOrNull(report.subtitleId - 1),
            converted = info?.converted == true,
        )
    }

    private suspend fun BaseItemDto.toPlayItem(
        fromStart: Boolean,
        startAt: Double? = null,
    ): PlayItem {
        items[id.toString()] = this
        val position = JellyfinClient.seconds(userData?.playbackPositionTicks)
        val resume =
            if (startAt != null) startAt.takeIf { it > 1 }
            else position.takeIf { !fromStart && it > 5 }
        val info = client.playbackInfo(id, resume)
        val source = info.mediaSources.firstOrNull() ?: error("Jellyfin has no file for this")
        val sourceId = source.id ?: id.toString().replace("-", "")

        // mpv numbers each kind of track from 1 in the file's order, and the separate subtitle
        // files after the file's own, in the order they're added
        val streams = source.mediaStreams.orEmpty().sortedBy { it.index }
        val audio = streams.filter { it.type == MediaStreamType.AUDIO && !it.isExternal }
        val inFile = streams.filter { it.type == MediaStreamType.SUBTITLE && !it.isExternal }
        val separate = streams.filter {
            it.type == MediaStreamType.SUBTITLE && it.isExternal && !it.deliveryUrl.isNullOrBlank()
        }
        val audioIndexes = audio.map { it.index }
        val subtitleIndexes = (inFile + separate).map { it.index }
        val title =
            if (type == BaseItemKind.EPISODE) episodeTitle(this, settings.hideEpisodeNumbers)
            else name.orEmpty()

        // A language picked in Settings comes before Jellyfin's own choice, when the file has it
        val audioLanguage = Languages.code(settings.audioLanguage)
        val audioIndex =
            audio
                .firstOrNull {
                    audioLanguage != null && Languages.code(it.language) == audioLanguage
                }
                ?.index ?: source.defaultAudioStreamIndex
        val subtitleLanguage = Languages.code(settings.subtitleLanguage)
        fun wanted(tracks: List<MediaStream>): MediaStream? {
            if (subtitleLanguage == null) return null
            val inLanguage = tracks.filter { Languages.code(it.language) == subtitleLanguage }
            // The whole of what's said, rather than only the signs and foreign lines
            return inLanguage.firstOrNull { !it.isForced } ?: inLanguage.firstOrNull()
        }

        // A lower quality is Jellyfin's to make: one stream with the sound track its settings
        // pick, and the subtitles as files. When the server offers none, the file plays as it is
        val quality = StreamQuality.fromKey(settings.streamQuality)
        val converted =
            if (quality == StreamQuality.ORIGINAL) {
                null
            } else {
                try {
                    client.convertedStream(id, sourceId, quality, audioIndex)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    System.err.println("Jellyfin gave no converted stream: $e")
                    null
                }
            }
        if (converted != null) {
            playing[id.toString()] =
                Playing(
                    mediaSourceId = sourceId,
                    playSessionId = info.playSessionId,
                    audioIndexes = listOfNotNull(audioIndex),
                    subtitleIndexes = converted.subtitles.map { it.index },
                    converted = true,
                )
            return PlayItem(
                id = id.toString(),
                title = title,
                subtitle = seriesName ?: productionYear?.toString(),
                url = converted.url,
                header = client.authHeader,
                resumeSeconds = resume,
                subtitles =
                    converted.subtitles.map { stream ->
                        ExternalSubtitle(
                            url = client.serverUrl(stream.deliveryUrl.orEmpty()),
                            title =
                                stream.displayTitle
                                    ?: stream.title
                                    ?: stream.language
                                    ?: "Subtitles",
                            language = stream.language,
                        )
                    },
                segments = skipSegments(),
                subtitleTrack =
                    wanted(converted.subtitles)
                        ?.let { converted.subtitles.indexOf(it) }
                        ?.takeIf { it >= 0 }
                        ?.plus(1),
                trickplay = trickplay(sourceId),
                picture = picture(),
                route = Route.JellyfinItem(id.toString()),
            )
        }
        playing[id.toString()] =
            Playing(sourceId, info.playSessionId, audioIndexes, subtitleIndexes)

        return PlayItem(
            id = id.toString(),
            title = title,
            subtitle = seriesName ?: productionYear?.toString(),
            url = client.streamUrl(id, sourceId, info.playSessionId),
            header = client.authHeader,
            resumeSeconds = resume,
            subtitles =
                separate.map { stream ->
                    ExternalSubtitle(
                        url = client.serverUrl(stream.deliveryUrl.orEmpty()),
                        title =
                            stream.displayTitle ?: stream.title ?: stream.language ?: "Subtitles",
                        language = stream.language,
                    )
                },
            segments = skipSegments(),
            // Jellyfin picks the tracks by the user's language and subtitle settings there, unless
            // a language is picked here
            audioTrack = audioIndex?.let { audioIndexes.indexOf(it) }?.takeIf { it >= 0 }?.plus(1),
            subtitleTrack =
                when (
                    val index =
                        wanted(inFile + separate)?.index ?: source.defaultSubtitleStreamIndex
                ) {
                    null -> null
                    -1 -> 0
                    else -> subtitleIndexes.indexOf(index).takeIf { it >= 0 }?.plus(1)
                },
            trickplay = trickplay(sourceId),
            picture = picture(),
            route = Route.JellyfinItem(id.toString()),
        )
    }

    /** The item's own picture, or its show's for an episode without one. */
    private fun BaseItemDto.picture(): String? =
        client.imageUrl(id, ImageType.PRIMARY, imageTags?.get(ImageType.PRIMARY), PICTURE_WIDTH)
            ?: seriesId?.let { client.imageUrl(it, ImageType.PRIMARY, seriesPrimaryImageTag, 600) }

    /**
     * Intros, credits and the like that Jellyfin knows of, to skip with a button or without being
     * asked, as the settings say.
     */
    private suspend fun BaseItemDto.skipSegments(): List<SkipSegment> {
        if (settings.mediaSegments == AppSettings.SPONSORBLOCK_OFF) return emptyList()
        val auto = settings.mediaSegments == AppSettings.SPONSORBLOCK_AUTO
        return try {
            client.segments(id).mapNotNull { segment ->
                val category =
                    when (segment.type) {
                        MediaSegmentType.INTRO -> "intro"
                        MediaSegmentType.OUTRO -> "outro"
                        MediaSegmentType.RECAP -> "recap"
                        MediaSegmentType.PREVIEW -> "preview"
                        MediaSegmentType.COMMERCIAL -> "commercial"
                        else -> return@mapNotNull null
                    }
                val start = JellyfinClient.seconds(segment.startTicks)
                val end = JellyfinClient.seconds(segment.endTicks)
                if (end - start < 1.0) null else SkipSegment(start, end, category, auto)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Older servers have none
            emptyList()
        }
    }

    /** The smallest of the preview picture sizes, which is plenty for the seek bar. */
    private fun BaseItemDto.trickplay(sourceId: String): Trickplay? {
        if (!settings.trickplay) return null
        val sizes = trickplay?.get(sourceId) ?: trickplay?.values?.firstOrNull() ?: return null
        val info = sizes.values.minByOrNull { it.width } ?: return null
        if (info.thumbnailCount <= 0 || info.interval <= 0) return null
        val itemId = id
        return Trickplay(
            width = info.width,
            height = info.height,
            columns = info.tileWidth,
            rows = info.tileHeight,
            count = info.thumbnailCount,
            intervalMs = info.interval,
        ) { index ->
            client.trickplayTileUrl(itemId, sourceId, info.width, index)
        }
    }
}

private const val PICTURE_WIDTH = 800

/** Such as "S2:E5 · The Long Night", or the name alone with [hideNumbers]. */
internal fun episodeTitle(item: BaseItemDto, hideNumbers: Boolean): String {
    if (hideNumbers) return item.name.orEmpty()
    val number =
        listOfNotNull(
                item.parentIndexNumber?.let { "S$it" },
                item.indexNumber?.let { "E$it" },
            )
            .joinToString(":")
    return listOf(number, item.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
}

// How far a server's place has to be from the one this player told it to count as another device's
private const val SAME_PLACE_SECONDS = 10.0
