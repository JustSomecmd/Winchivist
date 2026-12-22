package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorProgress
import dev.jdtech.jellyfin.coordinator.CoordinatorSessionVideo
import dev.jdtech.jellyfin.coordinator.CoordinatorWatchLater
import dev.jdtech.jellyfin.tubearchivist.TA_WATCH_LATER
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.jellyfin.tubearchivist.TaChannel
import dev.jdtech.jellyfin.tubearchivist.TaPlaylist
import dev.jdtech.jellyfin.tubearchivist.TaPlaylistSession
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.Area
import dev.jdtech.tubedroid.desktop.FollowChanges
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.Section
import dev.jdtech.tubedroid.desktop.WatchHistory
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.coordinator.CoordinatorExtras
import dev.jdtech.tubedroid.desktop.coordinator.LiveUpdates
import dev.jdtech.tubedroid.desktop.coordinator.ProgressSync
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinClient
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.Billboard
import dev.jdtech.tubedroid.desktop.ui.BillboardButton
import dev.jdtech.tubedroid.desktop.ui.BillboardPlay
import dev.jdtech.tubedroid.desktop.ui.BillboardText
import dev.jdtech.tubedroid.desktop.ui.ChannelItem
import dev.jdtech.tubedroid.desktop.ui.ConfirmDialog
import dev.jdtech.tubedroid.desktop.ui.ItemAction
import dev.jdtech.tubedroid.desktop.ui.ListFooter
import dev.jdtech.tubedroid.desktop.ui.ListScrollbar
import dev.jdtech.tubedroid.desktop.ui.MediaCard
import dev.jdtech.tubedroid.desktop.ui.PageBar
import dev.jdtech.tubedroid.desktop.ui.PagePadding
import dev.jdtech.tubedroid.desktop.ui.PagedList
import dev.jdtech.tubedroid.desktop.ui.RoundIconButton
import dev.jdtech.tubedroid.desktop.ui.SectionRow
import dev.jdtech.tubedroid.desktop.ui.ServerSideTheme
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.TaImage
import dev.jdtech.tubedroid.desktop.ui.VideoCard
import dev.jdtech.tubedroid.desktop.ui.VideoThumbnailContent
import dev.jdtech.tubedroid.desktop.ui.errorText
import dev.jdtech.tubedroid.desktop.ui.formatDuration
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What Home shows: channels for the carousel, videos and playlists to carry on with, and the latest
 * videos.
 */
class HomeModel(
    private val api: TaApi,
    private val history: WatchHistory,
    private val jellyfin: JellyfinClient,
    private val scope: CoroutineScope,
    /** The media coordinator's side of progress, when one is set up. */
    private val sync: ProgressSync? = null,
    /** The media coordinator, for Watch Later's playlist and count (contract v0.7). */
    private val coordinator: Coordinator? = null,
    /** Its Continue watching with TubeArchivist's videos on it (contract v0.14). */
    private val extras: CoordinatorExtras? = null,
) {
    var featured by mutableStateOf<List<TaChannel>>(emptyList())
        private set

    /** Videos part way through, and playlists being watched through, most recent first. */
    var continueWatching by mutableStateOf<List<ContinueItem>>(emptyList())
        private set

    private var shown = false

    val latest =
        PagedList(scope, key = TaVideo::youtubeId) { page ->
            api.getVideos(page = page, sort = "downloaded", order = "desc")
        }

    val listState = LazyListState()

    /**
     * Keeps Latest videos current while Home shows: when the coordinator tells of a video
     * downloaded (its stream held, with `video_events`), and otherwise every minute, the newest are
     * read again and put in place when something changed.
     */
    suspend fun followNew(live: LiveUpdates, coordinator: Coordinator?) {
        while (true) {
            if (
                coordinator != null &&
                    live.coordinatorLive.value &&
                    coordinator.has(CoordinatorFeature.VIDEO_EVENTS)
            ) {
                withTimeoutOrNull(TOLD_WAIT_MS) {
                    live.coordinatorEvents.first {
                        it.type == CoordinatorEventType.VIDEO_DOWNLOADED
                    }
                }
            } else {
                delay(LOOK_AGAIN_MS)
            }
            try {
                latest.refreshQuietly()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Shown as it was; the next look may reach TubeArchivist
            }
        }
    }

    /** The playlist behind the Watch Later button, once it's been found. */
    var watchLater by mutableStateOf<TaPlaylist?>(null)
        private set

    /**
     * How many of Watch Later's videos are left to watch, for the tally on its tile. Null until
     * it's counted, and without the playlist.
     */
    var watchLaterLeft by mutableStateOf<Int?>(null)
        private set

    /** True while Watch Later is being looked up or made after a click. */
    var watchLaterBusy by mutableStateOf(false)
        private set

    /** True when Watch Later was clicked but there's no such playlist, to offer to make it. */
    var offerWatchLater by mutableStateOf(false)

    init {
        refresh()
    }

    /**
     * Looks up Watch Later for the button, which shows how many videos are in it and how many of
     * those are left to watch. TubeArchivist counts a video as unwatched until it's marked watched,
     * so one that's partly watched counts, and it only lists the playlist's videos it has.
     */
    fun loadWatchLater() {
        scope.launch {
            // The coordinator's count, the same on every device, when it keeps one
            coordinator?.watchLater()?.let {
                takeWatchLater(it)
                return@launch
            }
            try {
                val found = api.findCustomPlaylist(TA_WATCH_LATER)
                watchLater = found
                watchLaterLeft = found?.let {
                    api.getVideos(playlist = it.id, watch = "unwatched").paginate?.totalHits
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Looked up again when the button is clicked. The tally stays as it was
            }
        }
    }

    /** Watch Later as the coordinator has it, from its answer or its `watch_later_changed`. */
    fun takeWatchLater(told: CoordinatorWatchLater) {
        val id = told.playlistId
        watchLater =
            if (id == null) null
            else
                watchLater?.takeIf { it.id == id }
                    ?: TaPlaylist(id = id, name = told.name.orEmpty())
        watchLaterLeft = told.unwatched.takeIf { id != null }
    }

    /**
     * Opens Watch Later. When it isn't known yet it's looked up first, and when there's no such
     * playlist the page offers to make it.
     */
    fun openWatchLater(onOpen: (playlistId: String) -> Unit, onError: (String) -> Unit) {
        watchLater?.let {
            onOpen(it.id)
            return
        }
        watchLaterAction(onError) {
            val found = api.findCustomPlaylist(TA_WATCH_LATER)
            watchLater = found
            if (found != null) {
                onOpen(found.id)
            } else {
                offerWatchLater = true
            }
        }
    }

    /** Makes the Watch Later playlist and opens it. */
    fun createWatchLater(onOpen: (playlistId: String) -> Unit, onError: (String) -> Unit) {
        offerWatchLater = false
        watchLaterAction(onError) {
            // One may have been made somewhere else since the button was clicked
            val playlist =
                api.findCustomPlaylist(TA_WATCH_LATER) ?: api.createCustomPlaylist(TA_WATCH_LATER)
            watchLater = playlist
            onOpen(playlist.id)
            // Every device's button finds it at once
            coordinator?.watchLaterChanged(playlist.name)?.let(::takeWatchLater)
        }
    }

    private fun watchLaterAction(onError: (String) -> Unit, action: suspend () -> Unit) {
        if (watchLaterBusy) return
        watchLaterBusy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(errorText(e))
            } finally {
                watchLaterBusy = false
            }
        }
    }

    fun refresh() {
        latest.reload()
        loadWatchLater()
        scope.launch {
            try {
                // The coordinator's pick, the same on every device for the day (contract v0.7)
                coordinator?.featuredChannels(FEATURED_COUNT * 2)?.let { picked ->
                    val withArt = picked.filter { it.tvArtUrl != null || it.bannerUrl != null }
                    if (withArt.isNotEmpty()) {
                        featured = withArt.take(FEATURED_COUNT)
                        return@launch
                    }
                }
                val first = api.getChannels(page = 1)
                val lastPage = first.paginate?.lastPage ?: 1
                val other =
                    if (lastPage > 1) api.getChannels(page = (2..lastPage).random()).data
                    else emptyList()
                featured =
                    (first.data + other)
                        .distinctBy { it.id }
                        .filter { it.tvArtUrl != null || it.bannerUrl != null }
                        .shuffled()
                        .take(FEATURED_COUNT)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The carousel is left out when TubeArchivist can't be reached
            }
        }
        loadContinueWatching()
    }

    /**
     * Catches up with what changed while Home was away, such as where videos and playlists were
     * left off. The player saves its last position as it closes, so this waits a moment for that.
     */
    fun onShown() {
        if (!shown) {
            shown = true
            return
        }
        loadWatchLater()
        scope.launch {
            delay(RETURN_DELAY_MS)
            loadContinueWatching()
        }
    }

    /** Reads Latest videos, Continue watching and Watch Later again, after a change somewhere. */
    suspend fun refreshQuietly() {
        loadWatchLater()
        loadContinueWatching()
        latest.refreshQuietly()
    }

    private fun loadContinueWatching() {
        scope.launch {
            try {
                // The coordinator's list, last played first across devices, with each video on it,
                // so one read older than TubeArchivist's first page of started videos shows too
                val fromCoordinator =
                    withTimeoutOrNull(JELLYFIN_TIMEOUT_MS) {
                        try {
                            extras?.continueWithVideos(COORDINATOR_CONTINUE)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                val started = api.getVideos(watch = "continue").data
                val known = started.map { it.youtubeId }.toSet()
                val videos =
                    started +
                        fromCoordinator.orEmpty().mapNotNull { entry ->
                            entry.video?.takeIf {
                                !entry.finished &&
                                    it.player?.watched != true &&
                                    it.youtubeId !in known
                            }
                        }
                // Playlists watched on the phone count too
                history.sync()
                // What was played last comes first, on whichever device that was: by Jellyfin's
                // dates, which the phone app goes by too, and by what this computer played itself.
                // Videos neither knows of come after, in TubeArchivist's order
                val elsewhere = playedElsewhere(fromCoordinator)
                fun playedAt(videoId: String): Long =
                    maxOf(history.lastPlayed(videoId) ?: 0L, elsewhere[videoId] ?: 0L)
                // A playlist takes the place of its video. The coordinator says each one's video
                // to carry on with in one request (contract v0.18); only the playlists it couldn't
                // say are asked of TubeArchivist
                val told = withTimeoutOrNull(JELLYFIN_TIMEOUT_MS) { sessionVideos() }.orEmpty()
                val playlists =
                    history.playlists.take(MAX_PLAYLISTS).mapNotNull { session ->
                        resolvePlaylist(session, told[session.playlistId])?.let {
                            it to maxOf(session.updatedAt, playedAt(session.videoId))
                        }
                    }
                val inPlaylists = playlists.flatMap { (item, _) ->
                    listOf(item.video.youtubeId, item.lastVideoId)
                }
                val single =
                    videos
                        .reversed()
                        .filter { it.youtubeId !in inPlaylists }
                        .map { ContinueItem.Video(it) to playedAt(it.youtubeId) }
                continueWatching =
                    (playlists + single).sortedByDescending { (_, time) -> time }.map { it.first }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {}
        }
    }

    /**
     * When TubeArchivist's videos were last played on any device: the later of the coordinator's
     * Continue watching, where it keeps places, and what Jellyfin knows: the phone app plays them
     * through Jellyfin, and this app tells Jellyfin when it plays one. Empty when neither answers
     * in time.
     */
    private suspend fun playedElsewhere(read: List<CoordinatorProgress>?): Map<String, Long> {
        // The coordinator knows only the saves sent to it since it keeps places, and not every
        // way the phone plays a video, so Jellyfin's dates stay, the later of the two winning.
        // Its list with the videos has the times already, so it isn't asked twice
        val coordinator =
            read?.let { entries ->
                entries
                    .mapNotNull { entry ->
                        val id = entry.youtubeId ?: return@mapNotNull null
                        val at = entry.updatedAt?.let(::epochMillis) ?: return@mapNotNull null
                        id to at
                    }
                    .toMap()
            } ?: withTimeoutOrNull(JELLYFIN_TIMEOUT_MS) { sync?.lastPlayed() }.orEmpty()
        val jellyfin = jellyfinPlayed()
        return (jellyfin.keys + coordinator.keys).associateWith { id ->
            maxOf(jellyfin[id] ?: 0L, coordinator[id] ?: 0L)
        }
    }

    private suspend fun jellyfinPlayed(): Map<String, Long> {
        if (!jellyfin.isSignedIn) return emptyMap()
        return try {
            withTimeoutOrNull(JELLYFIN_TIMEOUT_MS) { jellyfin.taLastPlayed() } ?: emptyMap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /**
     * The video a playlist is at, or the next one if that was watched. Forgets the playlist when it
     * was watched to the end or the video isn't in it anymore.
     */
    private suspend fun resolvePlaylist(
        session: TaPlaylistSession,
        told: CoordinatorSessionVideo?,
    ): ContinueItem.Playlist? {
        // The coordinator's word, when it's about the same place in the playlist
        if (told != null && told.resolved && told.session.videoId == session.videoId) {
            val video = told.video
            if (told.gone || video == null) {
                history.removePlaylist(session.playlistId)
                return null
            }
            return ContinueItem.Playlist(
                playlistId = session.playlistId,
                name = told.playlist?.name?.takeIf { it.isNotBlank() } ?: session.playlistName,
                video = video,
                number = told.number ?: 1,
                count = told.count ?: 1,
                lastVideoId = session.videoId,
            )
        }
        return askPlaylist(session)
    }

    /** Each playlist being watched with its video to carry on with, by the playlist's ID. */
    private suspend fun sessionVideos(): Map<String, CoordinatorSessionVideo> {
        val coordinator = coordinator ?: return emptyMap()
        return try {
            if (!coordinator.has(CoordinatorFeature.PLAYLIST_SESSION_VIDEOS)) return emptyMap()
            coordinator.api.getPlaylistSessionVideos().associateBy { it.session.playlistId }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private suspend fun askPlaylist(session: TaPlaylistSession): ContinueItem.Playlist? =
        try {
            val playlist = api.getPlaylist(session.playlistId)
            val entries = playlist.entries.filter { it.downloaded }
            var index = entries.indexOfFirst { it.youtubeId == session.videoId }
            var video = entries.getOrNull(index)?.let { api.getVideo(it.youtubeId) }
            if (video?.player?.watched == true) {
                index++
                video = entries.getOrNull(index)?.let { api.getVideo(it.youtubeId) }
            }
            if (video == null) {
                history.removePlaylist(session.playlistId)
                null
            } else {
                ContinueItem.Playlist(
                    playlistId = playlist.id,
                    name = playlist.name.ifBlank { session.playlistName },
                    video = video,
                    number = index + 1,
                    count = entries.size,
                    lastVideoId = session.videoId,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    companion object {
        private const val FEATURED_COUNT = 10
        private const val MAX_PLAYLISTS = 5
        private const val COORDINATOR_CONTINUE = 20
        private const val RETURN_DELAY_MS = 1_000L

        /** How long Home waits for the coordinator's word before looking for itself. */
        private const val TOLD_WAIT_MS = 5 * 60_000L

        /** How often Latest videos is looked at again without the coordinator's word. */
        private const val LOOK_AGAIN_MS = 60_000L

        // Longer than this and the row shows without Jellyfin's dates
        private const val JELLYFIN_TIMEOUT_MS = 5_000L
    }
}

/** Something on Home's Continue watching row. */
sealed interface ContinueItem {
    val key: String

    data class Video(val video: TaVideo) : ContinueItem {
        override val key: String
            get() = "video:" + video.youtubeId
    }

    /**
     * A playlist being watched through, at [video], number [number] of its [count] videos.
     * [lastVideoId] is the video last played in it.
     */
    data class Playlist(
        val playlistId: String,
        val name: String,
        val video: TaVideo,
        val number: Int,
        val count: Int,
        val lastVideoId: String,
    ) : ContinueItem {
        override val key: String
            get() = "playlist:$playlistId"
    }
}

@Composable
fun HomeScreen() {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val model =
        rememberPageModel("home") { scope ->
            HomeModel(
                app.api,
                app.history,
                app.jellyfin,
                scope,
                app.progress,
                app.coordinator,
                app.coordinatorExtras,
            )
        }
    LaunchedEffect(Unit) { model.onShown() }
    FollowChanges("home", Area.VIDEOS, Area.CONTINUE, Area.PLAYLISTS) { model.refreshQuietly() }
    // New downloads into Latest videos as they come
    LaunchedEffect(Unit) { model.followNew(app.live, app.coordinator) }
    // Watch Later's count as it changes, from any device (contract v0.7)
    LaunchedEffect(Unit) {
        app.live.coordinatorEvents.collect { event ->
            event.watchLater
                ?.takeIf { event.type == CoordinatorEventType.WATCH_LATER_CHANGED }
                ?.let(model::takeWatchLater)
        }
    }
    val openPlaylist: (String) -> Unit = { navigator.open(Route.Playlist(it)) }
    Column(modifier = Modifier.fillMaxSize()) {
        PageBar(title = "Home", onBack = null) { RefreshButton(onClick = model::refresh) }
        HomeContent(
            model = model,
            onWatchLater = { model.openWatchLater(openPlaylist, navigator::message) },
        )
    }

    if (model.offerWatchLater) {
        ConfirmDialog(
            title = "No Watch Later playlist",
            text =
                "TubeArchivist doesn't have a playlist called $TA_WATCH_LATER yet. " +
                    "Do you want to make it now?",
            confirmLabel = "Make it",
            onConfirm = { model.createWatchLater(openPlaylist, navigator::message) },
            onDismiss = { model.offerWatchLater = false },
        )
    }
}

/** TubeArchivist's numbers: what's archived, how much was watched, downloads and channels. */
class StatsPageModel(
    private val api: TaApi,
    scope: CoroutineScope,
    coordinator: Coordinator? = null,
) {
    val stats = StatsModel(api, scope, coordinator)
    var version by mutableStateOf<String?>(null)
        private set

    init {
        scope.launch {
            try {
                version = api.ping(api.baseUrl.orEmpty(), api.token.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {}
        }
    }
}

/** The server's stats, in the server's colors as all of the server's pages. */
@Composable
fun StatsScreen() {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val model =
        rememberPageModel("stats") { scope -> StatsPageModel(app.api, scope, app.coordinator) }
    LaunchedEffect(Unit) { model.stats.onShown() }
    ServerSideTheme(onServer = true) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                PageBar(title = "Stats", onBack = null) {
                    RefreshButton(onClick = model.stats::refresh)
                }
                TaHomeStatsPage(
                    stats = model.stats.stats,
                    version = model.version,
                    onRefresh = model.stats::refresh,
                    onChannelClick = { navigator.open(Route.Channel(it)) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/**
 * Home as Jellyfin has it: rows that scroll sideways. My media first, with the libraries and Watch
 * Later, then what to carry on with, the latest videos and the channels.
 */
@Composable
fun HomeContent(model: HomeModel, onWatchLater: () -> Unit) {
    val navigator = LocalNavigator.current
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = model.listState,
            verticalArrangement = Arrangement.spacedBy(28.dp),
            contentPadding = PaddingValues(top = Spacings.small, bottom = Spacings.large),
            modifier = Modifier.fillMaxSize(),
        ) {
            // Always there, so the list starts at it when it fills in after the rest
            item(key = "up-next") {
                upNext(model)?.let { next ->
                    UpNextBillboard(
                        next = next,
                        onWatchLater = onWatchLater,
                        watchLaterLeft = model.watchLaterLeft,
                        modifier = Modifier.padding(horizontal = PagePadding),
                    )
                }
            }
            if (model.continueWatching.isNotEmpty()) {
                item(key = "continue") {
                    // Back at its start when a refresh has something else played last
                    SectionRow(
                        "Continue watching",
                        first = model.continueWatching.firstOrNull()?.key,
                    ) {
                        items(model.continueWatching, key = { it.key }) { item ->
                            when (item) {
                                is ContinueItem.Video ->
                                    VideoCard(
                                        video = item.video,
                                        onClick = {
                                            navigator.open(Route.Video(item.video.youtubeId))
                                        },
                                        modifier = Modifier.width(ROW_CARD_WIDTH),
                                    )
                                is ContinueItem.Playlist ->
                                    PlaylistResumeCard(
                                        item = item,
                                        onPlay = {
                                            navigator.play(
                                                PlayerRequest.Ta(
                                                    videoId = item.video.youtubeId,
                                                    playlistId = item.playlistId,
                                                )
                                            )
                                        },
                                        onOpenPlaylist = {
                                            navigator.open(Route.Playlist(item.playlistId))
                                        },
                                        modifier = Modifier.width(ROW_CARD_WIDTH),
                                    )
                            }
                        }
                    }
                }
            }
            item(key = "latest") {
                SectionRow(
                    "Latest videos",
                    onTitleClick = { navigator.select(Section.VIDEOS) },
                ) {
                    items(model.latest.items.take(LATEST_IN_ROW), key = { it.youtubeId }) { video ->
                        VideoCard(
                            video = video,
                            onClick = { navigator.open(Route.Video(video.youtubeId)) },
                            modifier = Modifier.width(ROW_CARD_WIDTH),
                        )
                    }
                }
                if (model.latest.items.isEmpty())
                    ListFooter(model.latest, emptyText = "No videos yet")
            }
            if (model.featured.isNotEmpty()) {
                item(key = "channels") {
                    SectionRow(
                        "Channels",
                        onTitleClick = { navigator.select(Section.CHANNELS) },
                    ) {
                        items(model.featured, key = { it.id }) { channel ->
                            ChannelItem(
                                channel = channel,
                                onClick = { navigator.open(Route.Channel(channel.id)) },
                                modifier = Modifier.width(CHANNEL_CARD_WIDTH),
                            )
                        }
                    }
                }
            }
        }
        ListScrollbar(model.listState)
    }
}

/** What Home's "Up next" shows: the last thing played, and otherwise the newest video. */
private class UpNext(
    val video: TaVideo,
    val eyebrow: String,
    val playlistId: String? = null,
    val resume: Boolean,
)

private fun upNext(model: HomeModel): UpNext? =
    when (val first = model.continueWatching.firstOrNull()) {
        is ContinueItem.Video -> UpNext(first.video, "Up next · Continue watching", resume = true)
        is ContinueItem.Playlist ->
            UpNext(
                first.video,
                "Up next · ${first.number} of ${first.count} in ${first.name}",
                playlistId = first.playlistId,
                resume = true,
            )
        null -> model.latest.items.firstOrNull()?.let { UpNext(it, "Newest video", resume = false) }
    }

/**
 * Home's "Up next", across the top: the video's picture large, its title, channel and time left,
 * and buttons to carry on, open Watch Later or open the video's page.
 */
@Composable
private fun UpNextBillboard(
    next: UpNext,
    onWatchLater: () -> Unit,
    watchLaterLeft: Int?,
    modifier: Modifier,
) {
    val navigator = LocalNavigator.current
    val video = next.video
    val player = video.player
    val length = player?.duration ?: 0.0
    val position = player?.position ?: 0.0
    val play = {
        navigator.play(PlayerRequest.Ta(videoId = video.youtubeId, playlistId = next.playlistId))
    }
    Billboard(
        eyebrow = next.eyebrow,
        title = video.title,
        accent = MaterialTheme.colorScheme.primary,
        onClick = { navigator.open(Route.Video(video.youtubeId)) },
        progress = if (length > 0 && position > 0) (position / length).toFloat() else null,
        modifier = modifier,
        picture = { TaImage(path = video.thumbUrl, modifier = Modifier.fillMaxSize()) },
        byline = {
            video.channel?.let { channel ->
                TaImage(
                    path = channel.thumbUrl,
                    modifier = Modifier.size(24.dp).clip(CircleShape),
                )
                BillboardText(channel.name)
            }
            if (length > 0) {
                val left = (length - position).coerceAtLeast(0.0)
                BillboardText(
                    if (position > 0) "· ${formatDuration(left)} left"
                    else "· ${formatDuration(length)}"
                )
            }
        },
        buttons = {
            BillboardPlay(
                label = if (next.resume && position > 0) "Resume" else "Play",
                accent = MaterialTheme.colorScheme.primary,
                onClick = play,
            )
            // With how many are left in it, as the library's tile for it had
            BillboardButton(
                label =
                    watchLaterLeft?.takeIf { it > 0 }?.let { "$TA_WATCH_LATER · $it" }
                        ?: TA_WATCH_LATER,
                icon = "ic_clock",
                onClick = onWatchLater,
            )
            BillboardButton(
                label = "Details",
                icon = "ic_info",
                onClick = { navigator.open(Route.Video(video.youtubeId)) },
            )
        },
    )
}

val ROW_CARD_WIDTH = 300.dp
val CHANNEL_CARD_WIDTH = 170.dp
private const val LATEST_IN_ROW = 24

/**
 * A playlist being watched through, on Continue watching: the video it's at, with the playlist's
 * name and how far into it that is. Clicking opens the playlist; its play button carries on from
 * there.
 */
@Composable
private fun PlaylistResumeCard(
    item: ContinueItem.Playlist,
    onPlay: () -> Unit,
    onOpenPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MediaCard(
        title = item.name,
        subtitle = item.video.title,
        onClick = onOpenPlaylist,
        onPlay = onPlay,
        actions =
            listOf(ItemAction("Carry on", onPlay), ItemAction("Open playlist", onOpenPlaylist)),
        modifier = modifier,
    ) {
        VideoThumbnailContent(item.video)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier.align(Alignment.TopStart)
                    .padding(Spacings.small)
                    .background(Color.Black.copy(alpha = 0.75f), MaterialTheme.shapes.extraSmall)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            AppIcon(
                name = "ic_list_video",
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = "${item.number} of ${item.count}",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
            )
        }
    }
}

/** How wide video cards are at least, so wider windows fit more side by side. */
val VIDEO_CARD_MIN_WIDTH = 260.dp

/** A round button with the refresh icon, for the header. */
@Composable
fun RefreshButton(onClick: () -> Unit) {
    RoundIconButton(icon = "ic_refresh", label = "Refresh", onClick = onClick)
}

// An ISO time in milliseconds, or null
private fun epochMillis(iso: String): Long? = runCatching {
    java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
}
    .getOrNull()
