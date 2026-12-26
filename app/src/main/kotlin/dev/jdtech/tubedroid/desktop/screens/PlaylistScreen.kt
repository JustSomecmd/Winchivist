package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorPlaylistEvent
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.jellyfin.tubearchivist.TaPlaylist
import dev.jdtech.jellyfin.tubearchivist.TaPlaylistOrder
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.jellyfin.tubearchivist.loadPlaylist
import dev.jdtech.tubedroid.desktop.Area
import dev.jdtech.tubedroid.desktop.FollowChanges
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalCanGoBack
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.PageChanges
import dev.jdtech.tubedroid.desktop.PageName
import dev.jdtech.tubedroid.desktop.Playlists
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.ConfirmDialog
import dev.jdtech.tubedroid.desktop.ui.DetailButton
import dev.jdtech.tubedroid.desktop.ui.DetailHeader
import dev.jdtech.tubedroid.desktop.ui.DetailMoreButton
import dev.jdtech.tubedroid.desktop.ui.ItemAction
import dev.jdtech.tubedroid.desktop.ui.ListScrollbar
import dev.jdtech.tubedroid.desktop.ui.OrderMenu
import dev.jdtech.tubedroid.desktop.ui.PageBar
import dev.jdtech.tubedroid.desktop.ui.PagePadding
import dev.jdtech.tubedroid.desktop.ui.PageState
import dev.jdtech.tubedroid.desktop.ui.SectionTitle
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.TaImage
import dev.jdtech.tubedroid.desktop.ui.VideoRow
import dev.jdtech.tubedroid.desktop.ui.errorText
import dev.jdtech.tubedroid.desktop.ui.formatPlaytime
import dev.jdtech.tubedroid.desktop.ui.openInBrowser
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PlaylistModel(
    private val api: TaApi,
    private val scope: CoroutineScope,
    val playlistId: String,
    /** Tells every page of a change made here. */
    private val changes: PageChanges? = null,
    /** Reads and changes playlists, through the coordinator when it can. */
    private val playlists: Playlists? = null,
) {
    var playlist by mutableStateOf<TaPlaylist?>(null)
        private set

    var videos by mutableStateOf<List<TaVideo>>(emptyList())
        private set

    var loading by mutableStateOf(true)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    val listState = LazyListState()

    init {
        load()
    }

    fun load() {
        loading = true
        error = null
        scope.launch {
            try {
                val (loadedPlaylist, loadedVideos) = read()
                playlist = loadedPlaylist
                videos = loadedVideos
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
            } finally {
                loading = false
            }
        }
    }

    /** Reads the playlist again without showing that it does, after a change somewhere. */
    suspend fun refreshQuietly() {
        if (loading) return
        try {
            val (loadedPlaylist, loadedVideos) = read()
            playlist = loadedPlaylist
            if (loadedVideos != videos) videos = loadedVideos
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Shown as it was
        }
    }

    private suspend fun read() = playlists?.load(playlistId) ?: api.loadPlaylist(playlistId)

    /** Whether it's one of TubeArchivist's own, which can be changed. */
    val isOwn: Boolean
        get() = playlist?.type == "custom"

    /** The order it's shown and played in on this PC. */
    var order by mutableStateOf(playlists?.orderOf(playlistId) ?: TaPlaylistOrder.PLAYLIST)
        private set

    fun pickOrder(order: TaPlaylistOrder) {
        this.order = order
        playlists?.setOrder(playlistId, order)
    }

    /** The videos in the order picked here. */
    val shown: List<TaVideo>
        get() = order.apply(videos)

    /** What was just taken out, while it can be put back. */
    var undo by mutableStateOf<Undo?>(null)
        private set

    /** Videos taken out of the playlist, and where the first one was, for putting them back. */
    data class Undo(val what: String, val videoIds: List<String>, val after: String?)

    /** Runs a change, says what it came to, and reads the playlist again. */
    private fun changing(
        onMessage: (String) -> Unit,
        done: String?,
        change: suspend () -> Playlists.Changed?,
    ) {
        scope.launch {
            try {
                val answer = change()
                (answer?.message ?: done)?.let(onMessage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("It didn't go through: ${errorText(e)}")
            }
            refreshQuietly()
        }
    }

    fun move(videoId: String, after: String?, onMessage: (String) -> Unit) {
        val playlists = playlists ?: return
        // Shown moved at once
        val moving = videos.firstOrNull { it.youtubeId == videoId } ?: return
        val rest = videos.filter { it.youtubeId != videoId }
        val at = if (after == null) 0 else rest.indexOfFirst { it.youtubeId == after } + 1
        videos = rest.toMutableList().apply { add(at.coerceIn(0, size), moving) }
        changing(onMessage, null) { playlists.move(playlistId, videoId, after) }
    }

    /** Moves a video one place up or down in the playlist's own order. */
    fun step(videoId: String, by: Int, onMessage: (String) -> Unit) {
        val index = videos.indexOfFirst { it.youtubeId == videoId }
        val target = index + by
        if (index < 0 || target !in videos.indices) return
        val without = videos.filter { it.youtubeId != videoId }
        move(videoId, if (target == 0) null else without[target - 1].youtubeId, onMessage)
    }

    fun remove(videoIds: List<String>, what: String, onMessage: (String) -> Unit) {
        val playlists = playlists ?: return
        val first = videos.indexOfFirst { it.youtubeId in videoIds }
        val after = videos.getOrNull(first - 1)?.youtubeId
        videos = videos.filter { it.youtubeId !in videoIds }
        undo = Undo(what, videoIds, after)
        changing(onMessage, null) { playlists.remove(playlistId, videoIds) }
    }

    fun putBack(onMessage: (String) -> Unit) {
        val playlists = playlists ?: return
        val back = undo ?: return
        undo = null
        changing(onMessage, "Put back") {
            playlists.add(playlistId, back.videoIds, after = back.after, atTop = back.after == null)
        }
    }

    fun dropUndo() {
        undo = null
    }

    /** Takes out every video that's watched, with the marks made since. */
    fun removeWatched(onMessage: (String) -> Unit) {
        val watched =
            videos
                .filter { (changes?.apply(it) ?: it).player?.watched == true }
                .map { it.youtubeId }
        if (watched.isEmpty()) {
            onMessage("Nothing in it is watched")
            return
        }
        remove(watched, "${watched.size} watched", onMessage)
    }

    /** Renames it; TubeArchivist gives it a new ID, which [onRenamed] opens. */
    fun rename(name: String, onMessage: (String) -> Unit, onRenamed: (String) -> Unit) {
        val playlists = playlists ?: return
        scope.launch {
            try {
                val done = playlists.rename(playlistId, name)
                onMessage(done.message ?: "Renamed to $name")
                done.playlist?.id?.takeIf { it != playlistId }?.let(onRenamed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("Couldn't rename it: ${errorText(e)}")
            }
        }
    }

    fun delete(onMessage: (String) -> Unit, onDeleted: () -> Unit) {
        val playlists = playlists ?: return
        val name = playlist?.name
        scope.launch {
            try {
                val done = playlists.delete(playlistId)
                onMessage(done.message ?: "Deleted ${name ?: "the playlist"}; its videos stay")
                onDeleted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("Couldn't delete it: ${errorText(e)}")
            }
        }
    }

    /** A new playlist of TubeArchivist's own with these videos, in the order shown. */
    fun copy(name: String, onMessage: (String) -> Unit) {
        val playlists = playlists ?: return
        changing(onMessage, "Made $name") { playlists.make(name, shown.map { it.youtubeId }) }
    }

    fun setSubscribed(subscribed: Boolean, onMessage: (String) -> Unit) {
        scope.launch {
            try {
                api.setPlaylistSubscribed(playlistId, subscribed)
                playlist = playlist?.copy(subscribed = subscribed)
                changes?.changed(Area.PLAYLISTS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(errorText(e))
            }
        }
    }

    /** The first video not watched yet, to carry on with, or the first one. */
    val nextVideo: TaVideo?
        get() {
            // With the marks made since the playlist was read
            val marked = shown.map { changes?.apply(it) ?: it }
            return marked.firstOrNull { it.player?.watched != true } ?: marked.firstOrNull()
        }
}

@Composable
fun PlaylistScreen(playlistId: String) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val model =
        rememberPageModel("playlist") { scope ->
            PlaylistModel(app.api, scope, playlistId, app.changes, app.playlists)
        }
    FollowChanges("playlist", Area.PLAYLISTS, Area.VIDEOS) { model.refreshQuietly() }
    // Renamed on another device: the page goes to its new ID; deleted: it closes
    LaunchedEffect(playlistId) {
        app.playlists.renamedOrDeleted.collect { change ->
            if (change.playlistId != playlistId) return@collect
            val newId = change.newId
            navigator.back()
            if (change.what == CoordinatorPlaylistEvent.RENAMED && newId != null) {
                navigator.open(Route.Playlist(newId))
            } else {
                navigator.message(
                    "The playlist was deleted on ${change.device ?: "another device"}"
                )
            }
        }
    }
    // A removal can be put back for a while
    LaunchedEffect(model.undo) {
        if (model.undo != null) {
            delay(UNDO_MS)
            model.dropUndo()
        }
    }
    val canGoBack = LocalCanGoBack.current
    PageName(model.playlist?.name)

    Column(modifier = Modifier.fillMaxSize()) {
        PageBar(title = null, onBack = if (canGoBack) navigator::back else null) {
            OpenInWebButton("/playlist/$playlistId/")
            RefreshButton(onClick = model::load)
        }
        val playlist = model.playlist
        if (playlist == null) {
            PageState(loading = model.loading, error = model.error, onRetry = model::load)
            return@Column
        }
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = model.listState,
                contentPadding = PaddingValues(bottom = Spacings.large),
                verticalArrangement = Arrangement.spacedBy(Spacings.extraSmall),
            ) {
                item(key = "header") {
                    PlaylistHeader(model = model, playlist = playlist, playlistId = playlistId)
                }
                item(key = "videos_title") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacings.medium),
                        modifier =
                            Modifier.padding(
                                    start = PagePadding,
                                    end = PagePadding,
                                    top = Spacings.large,
                                    bottom = Spacings.small,
                                )
                                .widthIn(max = 1100.dp),
                    ) {
                        SectionTitle(text = "Videos", modifier = Modifier.weight(1f))
                        OrderMenu(
                            options = TaPlaylistOrder.entries,
                            selected = model.order,
                            label = ::orderName,
                            onSelect = model::pickOrder,
                        )
                    }
                }
                model.undo?.let { undo ->
                    item(key = "undo") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier =
                                Modifier.padding(horizontal = PagePadding).widthIn(max = 1100.dp),
                        ) {
                            Text(
                                text = "Took ${undo.what} out",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { model.putBack(navigator::message) }) {
                                Text("Undo")
                            }
                        }
                    }
                }
                // Moving videos is in the playlist's own order, where the places are its own
                val canMove = model.isOwn && model.order == TaPlaylistOrder.PLAYLIST
                val shown = model.shown
                itemsIndexed(shown, key = { _, video -> video.youtubeId }) { index, video ->
                    val rowActions =
                        if (!model.isOwn) emptyList()
                        else
                            listOfNotNull(
                                ItemAction("Move up") {
                                        model.step(video.youtubeId, -1, navigator::message)
                                    }
                                    .takeIf { canMove && index > 0 },
                                ItemAction("Move down") {
                                        model.step(video.youtubeId, 1, navigator::message)
                                    }
                                    .takeIf { canMove && index < shown.lastIndex },
                                ItemAction("Move to the top") {
                                        model.move(video.youtubeId, null, navigator::message)
                                    }
                                    .takeIf { canMove && index > 0 },
                                ItemAction("Move to the bottom") {
                                        model.move(
                                            video.youtubeId,
                                            shown.last().youtubeId,
                                            navigator::message,
                                        )
                                    }
                                    .takeIf { canMove && index < shown.lastIndex },
                                ItemAction("Take out of this playlist") {
                                    model.remove(
                                        listOf(video.youtubeId),
                                        "\"${video.title}\"",
                                        navigator::message,
                                    )
                                },
                            )
                    VideoRow(
                        video = video,
                        index = index + 1,
                        onClick = { navigator.open(Route.Video(video.youtubeId, playlistId)) },
                        actions = rowActions,
                        trailing = { if (rowActions.isNotEmpty()) RowMoreButton(rowActions) },
                        modifier =
                            Modifier.padding(horizontal = PagePadding).widthIn(max = 1100.dp),
                    )
                }
                if (model.videos.isEmpty()) {
                    item {
                        Text(
                            text = "No downloaded videos in this playlist",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = PagePadding),
                        )
                    }
                }
            }
            ListScrollbar(model.listState)
        }
    }
}

/**
 * The playlist as Jellyfin shows one: its picture as backdrop and poster, its name and numbers, and
 * round buttons to play it, download it, subscribe to it and more.
 */
@Composable
private fun PlaylistHeader(model: PlaylistModel, playlist: TaPlaylist, playlistId: String) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val next = model.nextVideo
    val shown = model.shown
    val length = shown.sumOf { it.player?.duration ?: 0.0 }
    var dialog by remember { mutableStateOf<String?>(null) }
    // Played in the order shown here, which the player follows
    fun play(first: TaVideo, order: List<TaVideo>, fromStart: Boolean = false) {
        navigator.play(
            PlayerRequest.Ta(
                first.youtubeId,
                playlistId,
                fromStart = fromStart,
                order = order.map { it.youtubeId },
            )
        )
    }
    DetailHeader(
        title = playlist.name,
        info =
            listOfNotNull(
                playlist.channelName,
                "${shown.size} videos",
                length.takeIf { it > 0 }?.let { formatPlaytime(it.toLong()) },
                if (playlist.type == "custom") "Made here" else "From YouTube",
            ),
        backdrop = {
            TaImage(path = playlist.thumbUrl, modifier = Modifier.fillMaxSize().blur(16.dp))
        },
        poster = {
            TaImage(
                path = playlist.thumbUrl,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            )
        },
        posterWidth = 400.dp,
        buttons = {
            val carryOn = next != null && next != shown.firstOrNull()
            DetailButton(
                icon = "ic_play",
                label = if (carryOn) "Carry on with ${next?.title}" else "Play all",
                onClick = { next?.let { play(it, shown) } },
                main = true,
                enabled = next != null,
            )
            if (carryOn) {
                DetailButton(
                    icon = "ic_rotate_ccw",
                    label = "Play from the start",
                    onClick = { shown.firstOrNull()?.let { play(it, shown, fromStart = true) } },
                )
            }
            DetailButton(
                icon = "ic_shuffle",
                label = "Shuffle",
                onClick = {
                    val mixed = shown.shuffled()
                    mixed.firstOrNull()?.let { play(it, mixed, fromStart = true) }
                },
                enabled = shown.size > 1,
            )
            DetailButton(
                icon = "ic_download",
                label = "Download all to this PC",
                onClick = {
                    shown.forEach { video -> app.downloads.startById(video.youtubeId) }
                    navigator.message("Downloading ${shown.size} videos to this PC")
                },
                enabled = shown.isNotEmpty(),
            )
            if (playlist.type != "custom") {
                DetailButton(
                    icon = if (playlist.subscribed) "ic_heart_filled" else "ic_heart",
                    label = if (playlist.subscribed) "Subscribed: unsubscribe" else "Subscribe",
                    onClick = { model.setSubscribed(!playlist.subscribed, navigator::message) },
                    on = playlist.subscribed,
                )
            }
            val ids = shown.map { it.youtubeId }
            DetailMoreButton(
                actions =
                    listOfNotNull(
                        ItemAction("Save all to $WATCH_LATER") {
                                app.picker.saveToWatchLater(ids, navigator::message)
                            }
                            .takeIf { ids.isNotEmpty() && playlist.name != WATCH_LATER },
                        ItemAction("Save all to a playlist…") {
                                app.picker.pick(ids, "${ids.size} videos from ${playlist.name}")
                            }
                            .takeIf { ids.isNotEmpty() },
                        ItemAction("Copy to a new playlist…") { dialog = "copy" }
                            .takeIf { ids.isNotEmpty() },
                        ItemAction("Take out the watched ones") {
                                model.removeWatched(navigator::message)
                            }
                            .takeIf { model.isOwn },
                        // Both apps and the coordinator find Watch Later by its name
                        ItemAction("Rename…") { dialog = "rename" }
                            .takeIf { model.isOwn && playlist.name != WATCH_LATER },
                        ItemAction("Delete playlist…") { dialog = "delete" }.takeIf { model.isOwn },
                        ItemAction("Open in TubeArchivist") {
                            app.api.mediaUrl("/playlist/$playlistId/")?.let(::openInBrowser)
                        },
                    )
            )
        },
        details = {
            playlist.description
                ?.takeIf { it.isNotBlank() && it != NO_DESCRIPTION }
                ?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 900.dp),
                    )
                }
        },
    )
    when (dialog) {
        "copy" ->
            TextInputDialog(
                title = "Copy to a new playlist",
                label = "Name",
                confirmLabel = "Make it",
                initial = "${playlist.name} (copy)",
                onConfirm = { name ->
                    dialog = null
                    if (name.isNotBlank()) model.copy(name.trim(), navigator::message)
                },
                onDismiss = { dialog = null },
            )
        "rename" ->
            TextInputDialog(
                title = "Rename playlist",
                label = "Name",
                confirmLabel = "Rename",
                initial = playlist.name,
                onConfirm = { name ->
                    dialog = null
                    if (name.isNotBlank() && name.trim() != playlist.name) {
                        model.rename(name.trim(), navigator::message) { newId ->
                            navigator.back()
                            navigator.open(Route.Playlist(newId))
                        }
                    }
                },
                onDismiss = { dialog = null },
            )
        "delete" ->
            ConfirmDialog(
                title = "Delete ${playlist.name}?",
                text = "The playlist goes from TubeArchivist on every device. Its videos stay.",
                confirmLabel = "Delete",
                onConfirm = {
                    dialog = null
                    model.delete(navigator::message) { navigator.back() }
                },
                onDismiss = { dialog = null },
            )
    }
}

/** A row's ⋮, with the same as its right-click menu. */
@Composable
private fun RowMoreButton(actions: List<ItemAction>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            AppIcon(
                name = "ic_more_vertical",
                contentDescription = "More",
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    onClick = {
                        open = false
                        action.onClick()
                    },
                )
            }
        }
    }
}

private fun orderName(order: TaPlaylistOrder): String =
    when (order) {
        TaPlaylistOrder.PLAYLIST -> "Playlist order"
        TaPlaylistOrder.PLAYLIST_REVERSED -> "Reversed"
        TaPlaylistOrder.NEWEST -> "Newest"
        TaPlaylistOrder.OLDEST -> "Oldest"
        TaPlaylistOrder.MOST_VIEWED -> "Most viewed"
        TaPlaylistOrder.LONGEST -> "Longest"
        TaPlaylistOrder.SHORTEST -> "Shortest"
        TaPlaylistOrder.TITLE -> "Title"
    }

private const val UNDO_MS = 8_000L

/**
 * What TubeArchivist gives as the description of a playlist made by hand, in any app: it keeps
 * `false` there for "none", and its API writes that out as this word. It isn't a description.
 */
private const val NO_DESCRIPTION = "False"
