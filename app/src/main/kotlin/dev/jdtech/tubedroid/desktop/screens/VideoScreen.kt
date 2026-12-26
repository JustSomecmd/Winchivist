package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorWriteTarget.TUBEARCHIVIST
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.jellyfin.tubearchivist.TaChannel
import dev.jdtech.jellyfin.tubearchivist.TaComment
import dev.jdtech.jellyfin.tubearchivist.TaPlaylist
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.Area
import dev.jdtech.tubedroid.desktop.FollowChanges
import dev.jdtech.tubedroid.desktop.KeptPages
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalCanGoBack
import dev.jdtech.tubedroid.desktop.LocalDownload
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.PageChanges
import dev.jdtech.tubedroid.desktop.Playlists
import dev.jdtech.tubedroid.desktop.PageName
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.coordinator.ProgressSync
import dev.jdtech.tubedroid.desktop.coordinator.SeenVideos
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinClient
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.AlsoDownloadedOn
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.ColumnScrollbar
import dev.jdtech.tubedroid.desktop.ui.ConfirmDialog
import dev.jdtech.tubedroid.desktop.ui.DetailHeader
import dev.jdtech.tubedroid.desktop.ui.DetailMoreButton
import dev.jdtech.tubedroid.desktop.ui.InfoRow
import dev.jdtech.tubedroid.desktop.ui.ItemAction
import dev.jdtech.tubedroid.desktop.ui.KeptNotice
import dev.jdtech.tubedroid.desktop.ui.ManageButton
import dev.jdtech.tubedroid.desktop.ui.PageBar
import dev.jdtech.tubedroid.desktop.ui.PagePadding
import dev.jdtech.tubedroid.desktop.ui.PageState
import dev.jdtech.tubedroid.desktop.ui.SectionCard
import dev.jdtech.tubedroid.desktop.ui.SectionRow
import dev.jdtech.tubedroid.desktop.ui.SectionTitle
import dev.jdtech.tubedroid.desktop.ui.ServerSideTheme
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.TaAvatar
import dev.jdtech.tubedroid.desktop.ui.TaImage
import dev.jdtech.tubedroid.desktop.ui.Tooltip
import dev.jdtech.tubedroid.desktop.ui.VideoCard
import dev.jdtech.tubedroid.desktop.ui.VideoThumbnail
import dev.jdtech.tubedroid.desktop.ui.anyDate
import dev.jdtech.tubedroid.desktop.ui.errorText
import dev.jdtech.tubedroid.desktop.ui.formatCount
import dev.jdtech.tubedroid.desktop.ui.formatDuration
import dev.jdtech.tubedroid.desktop.ui.formatSize
import dev.jdtech.tubedroid.desktop.ui.fullDate
import dev.jdtech.tubedroid.desktop.ui.openInBrowser
import dev.jdtech.tubedroid.desktop.ui.rememberLinkedText
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class VideoModel(
    private val api: TaApi,
    private val pages: KeptPages,
    private val scope: CoroutineScope,
    val videoId: String,
    /** The media coordinator's side of progress, when one is set up. */
    private val sync: ProgressSync? = null,
    /** The media coordinator, told when Watch Later changes (contract v0.7). */
    private val coordinator: Coordinator? = null,
    /** Jellyfin, whose favourite on the video's copy there is the page's "liked". */
    private val jellyfin: JellyfinClient? = null,
    /** Seen across devices: opening the page marks the video seen (contract v0.12). */
    private val seen: SeenVideos? = null,
    /** Tells every page of a change made here, and shows a mark at once. */
    private val changes: PageChanges? = null,
    /** Changes playlists, through the coordinator when it can. */
    private val playlists: Playlists? = null,
) {
    var video by mutableStateOf<TaVideo?>(null)
        private set

    /** Whether the video's copy in Jellyfin is a favourite; null while there's none to mark. */
    var liked by mutableStateOf<Boolean?>(null)
        private set

    private var copy: UUID? = null

    /** Finds the video's copy in Jellyfin and whether it's a favourite there. */
    fun loadLiked() {
        val client = jellyfin?.takeIf { it.isSignedIn } ?: return
        val video = video ?: return
        scope.launch {
            try {
                val id =
                    copy
                        ?: client.taEpisodeId(
                            videoId = video.youtubeId,
                            title = video.title,
                            channelId = video.channel?.id,
                            channelName = video.channel?.name,
                        )
                        ?: return@launch
                copy = id
                liked = client.item(id).userData?.isFavorite == true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Without Jellyfin there's nothing to mark
            }
        }
    }

    fun setLiked(like: Boolean, onMessage: (String) -> Unit) {
        val client = jellyfin ?: return
        val id = copy ?: return
        val before = liked
        liked = like
        scope.launch {
            try {
                client.setFavorite(id, like)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                liked = before
                onMessage(errorText(e))
            }
        }
    }

    /** TubeArchivist can't be reached, and the page is as it was kept with the download. */
    var fromThisPc by mutableStateOf(false)
        private set

    var comments by mutableStateOf<List<TaComment>?>(null)
        private set

    var similar by mutableStateOf<List<TaVideo>>(emptyList())
        private set

    var customPlaylists by mutableStateOf<List<TaPlaylist>?>(null)
        private set

    var metricSizes by mutableStateOf(false)
        private set

    var loading by mutableStateOf(true)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var onServer by mutableStateOf(false)
    var deleted by mutableStateOf(false)
        private set

    val scroll = ScrollState(0)
    val serverScroll = ScrollState(0)

    init {
        // Only as the page first opens: one marked unseen here stays so when it reloads
        seen?.markSeen(videoId)
        load()
    }

    fun markUnseen(onMessage: (String) -> Unit) {
        seen?.markUnseen(videoId) ?: return
        onMessage("Marked as not seen")
    }

    fun load() {
        loading = true
        error = null
        scope.launch {
            try {
                var kept = false
                video = pages.video(videoId) { kept = true }
                fromThisPc = kept
                if (!kept) loadLiked()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
            } finally {
                loading = false
            }
        }
        scope.launch { comments = quietly { pages.comments(videoId) } ?: emptyList() }
        scope.launch { similar = quietly { api.getSimilar(videoId) }.orEmpty() }
        scope.launch { metricSizes = api.usesMetricSizes() }
    }

    fun setWatched(watched: Boolean, onMessage: (String) -> Unit) {
        // Shown at once here and on every page: with the coordinator writing marks, TubeArchivist
        // only has it a moment later, so reading it back now would still say the old one
        changes?.marked(videoId, watched)
        scope.launch {
            try {
                // The coordinator keeps the mark too, and writes it itself once it writes places
                sync?.save(youtubeId = videoId, position = 0.0, finished = watched)
                try {
                    if (sync?.coordinatorWrites() != true) {
                        try {
                            api.setWatched(videoId, watched)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            sync?.wrote(TUBEARCHIVIST, videoId, null, watched, null, error = e)
                            throw e
                        }
                        sync?.wrote(TUBEARCHIVIST, videoId, null, watched, null)
                    }
                    pages.placeTaken(videoId, if (watched) 0.0 else null, watched)
                } catch (e: IOException) {
                    // On a page from this PC, it waits here until TubeArchivist can be told
                    if (!fromThisPc || !pages.unreachable(e)) throw e
                    pages.holdWatched(videoId, watched)
                }
                var kept = false
                val read = pages.video(videoId) { kept = true }
                // Unwatched starts again from the start, so the page says Play at once
                video =
                    if (watched) read
                    else
                        read?.let {
                            it.copy(player = it.player?.copy(position = 0.0, progress = 0.0))
                        }
                fromThisPc = kept
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                changes?.unmarked(videoId)
                onMessage(errorText(e))
            }
        }
    }

    /** Reads the video again without showing that it does, after a change somewhere. */
    suspend fun refreshQuietly() {
        if (loading || deleted) return
        var kept = false
        val read = quietly { pages.video(videoId) { kept = true } } ?: return
        video = read
        fromThisPc = kept
        if (customPlaylists != null) {
            customPlaylists = quietly { api.getPlaylists(type = "custom").data } ?: customPlaylists
        }
    }

    fun loadCustomPlaylists() {
        scope.launch {
            customPlaylists = quietly { api.getPlaylists(type = "custom").data }.orEmpty()
        }
    }

    fun setInPlaylist(playlist: TaPlaylist, inPlaylist: Boolean, onMessage: (String) -> Unit) {
        scope.launch {
            try {
                val done =
                    if (playlists != null) {
                        if (inPlaylist) playlists.add(playlist.id, listOf(videoId))
                        else playlists.remove(playlist.id, listOf(videoId))
                    } else {
                        Playlists.Changed(
                            if (inPlaylist) api.addToCustomPlaylist(playlist.id, videoId)
                            else api.removeFromCustomPlaylist(playlist.id, videoId),
                            null,
                        )
                    }
                val updated = done.playlist
                customPlaylists =
                    if (updated != null) {
                        customPlaylists?.map { if (it.id == updated.id) updated else it }
                    } else {
                        quietly { api.getPlaylists(type = "custom").data } ?: customPlaylists
                    }
                onMessage(
                    done.message
                        ?: if (inPlaylist) "Added to ${playlist.name}"
                        else "Taken out of ${playlist.name}"
                )
                changes?.changed(Area.PLAYLISTS)
                coordinator?.watchLaterChanged(playlist.name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(errorText(e))
            }
        }
    }

    fun createPlaylist(name: String, onMessage: (String) -> Unit) {
        scope.launch {
            try {
                val withVideo =
                    if (playlists != null) {
                        val done = playlists.make(name, listOf(videoId))
                        done.message?.let(onMessage)
                        done.playlist
                    } else {
                        api.addToCustomPlaylist(api.createCustomPlaylist(name).id, videoId)
                    }
                customPlaylists =
                    if (withVideo != null) customPlaylists.orEmpty() + withVideo
                    else quietly { api.getPlaylists(type = "custom").data } ?: customPlaylists
                onMessage("Made $name and added the video")
                changes?.changed(Area.PLAYLISTS)
                coordinator?.watchLaterChanged(name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(errorText(e))
            }
        }
    }

    fun runAction(action: VideoAction, onMessage: (String) -> Unit) {
        scope.launch {
            try {
                onMessage(api.runVideoAction(action, listOf(videoId)))
                if (action == VideoAction.DELETE) deleted = true
                changes?.changed(Area.VIDEOS, Area.CHANNELS, Area.PLAYLISTS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(errorText(e))
            }
        }
    }

    private suspend fun <T> quietly(load: suspend () -> T): T? =
        try {
            load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
}

@Composable
fun VideoScreen(videoId: String, playlistId: String?) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val model =
        rememberPageModel("video") { scope ->
            VideoModel(
                app.api,
                app.pages,
                scope,
                videoId,
                app.progress,
                app.coordinator,
                app.jellyfin,
                app.seen,
                app.changes,
                app.playlists,
            )
        }
    FollowChanges("video", Area.VIDEOS, Area.PLAYLISTS) { model.refreshQuietly() }
    val canGoBack = LocalCanGoBack.current
    PageName(model.video?.title)

    ServerSideTheme(onServer = model.onServer) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                PageBar(title = null, onBack = if (canGoBack) navigator::back else null) {
                    // The video on the server, in the server's colors
                    ManageButton(
                        on = model.onServer,
                        onClick = { model.onServer = !model.onServer },
                    )
                    OpenInWebButton("/video/$videoId/")
                }
                if (model.fromThisPc) {
                    KeptNotice(
                        "TubeArchivist can't be reached. This is the video as it was kept with " +
                            "its download."
                    )
                }
                val video = model.video
                when {
                    model.deleted ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("This video was deleted from the server.")
                        }
                    video == null ->
                        PageState(
                            loading = model.loading,
                            error = model.error,
                            onRetry = model::load,
                        )
                    else ->
                        AnimatedContent(
                            targetState = model.onServer,
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            label = "video side",
                        ) { server ->
                            if (server) VideoServerSide(model, video)
                            else
                                VideoContent(
                                    model = model,
                                    video = video,
                                    onPlay = { fromStart ->
                                        navigator.play(
                                            PlayerRequest.Ta(video.youtubeId, playlistId, fromStart)
                                        )
                                    },
                                )
                        }
                }
            }
        }
    }
}

/**
 * The video as Jellyfin shows an item: the thumbnail as the backdrop and the poster, the title with
 * its facts, round buttons, the channel and description, then similar videos and comments.
 */
@Composable
fun VideoContent(model: VideoModel, video: TaVideo, onPlay: (fromStart: Boolean) -> Unit) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    var saveDialog by remember { mutableStateOf(false) }
    var descriptionExpanded by rememberSaveable { mutableStateOf(false) }
    val download = app.downloads.stateOf(video.youtubeId)
    // A mark made here shows at once, before TubeArchivist has it
    val player = app.changes.apply(video).player
    val watched = player?.watched == true
    val position = player?.position?.takeIf { !watched && it > 5 }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().verticalScroll(model.scroll)) {
            DetailHeader(
                title = video.title,
                info = videoInfo(video),
                backdrop = {
                    TaImage(path = video.thumbUrl, modifier = Modifier.fillMaxSize().blur(16.dp))
                },
                // The thumbnail is only a picture: Play is the button under the title
                poster = { VideoThumbnail(video = video, modifier = Modifier.fillMaxWidth()) },
                posterWidth = 440.dp,
                titleWeight = FontWeight.Bold,
                underTitle = {
                    video.channel?.let { channel ->
                        VideoChannel(channel) { navigator.open(Route.Channel(channel.id)) }
                    }
                    AlsoDownloadedOn(
                        youtubeId = video.youtubeId,
                        modifier = Modifier.padding(top = Spacings.small),
                    )
                },
                buttons = {
                    WideButton(
                        icon = "ic_play",
                        label = position?.let { minutesLeft(video, it) } ?: "Play",
                        onClick = { onPlay(false) },
                        main = true,
                    )
                    SquareButton(
                        icon = "ic_check",
                        label = if (watched) "Mark as unwatched" else "Mark as watched",
                        on = watched,
                        onClick = { model.setWatched(!watched, navigator::message) },
                    )
                    model.liked?.let { liked ->
                        SquareButton(
                            icon = if (liked) "ic_heart_filled" else "ic_heart",
                            label =
                                if (liked) "Liked: take it off Jellyfin's favourites"
                                else "Like: a favourite in Jellyfin",
                            on = liked,
                            onClick = { model.setLiked(!liked, navigator::message) },
                        )
                    }
                    WideButton(
                        icon = "ic_list_plus",
                        label = "Add to list",
                        onClick = {
                            model.loadCustomPlaylists()
                            saveDialog = true
                        },
                    )
                    DownloadButton(
                        download = download,
                        canDownload = video.mediaUrl != null,
                        onDownload = { app.downloads.start(video) },
                        onCancel = { app.downloads.cancel(video.youtubeId) },
                        onPause = { app.downloads.pause(video.youtubeId) },
                        onResume = { app.downloads.resume(video.youtubeId) },
                    )
                    DetailMoreButton(
                        actions =
                            listOfNotNull(
                                ItemAction("Play from the start") { onPlay(true) }
                                    .takeIf { position != null },
                                ItemAction("Mark as unseen") {
                                        model.markUnseen(navigator::message)
                                    }
                                    .takeIf { app.seen.canUnmark },
                                download
                                    ?.takeIf { it.state == LocalDownload.State.DONE }
                                    ?.let {
                                        ItemAction("Show in folder") {
                                            runCatching {
                                                java.awt.Desktop.getDesktop()
                                                    .open(it.file.parentFile)
                                            }
                                        }
                                    },
                                video.channel?.let { channel ->
                                    ItemAction("Go to ${channel.name}") {
                                        navigator.open(Route.Channel(channel.id))
                                    }
                                },
                                ItemAction("Manage on the server") { model.onServer = true },
                                ItemAction("Open in TubeArchivist") {
                                    app.api
                                        .mediaUrl("/video/${video.youtubeId}/")
                                        ?.let(::openInBrowser)
                                },
                            )
                    )
                },
                details = {
                    if (download != null) DownloadProgress(download)
                    video.description
                        ?.takeIf { it.isNotBlank() }
                        ?.let { description ->
                            Text(
                                text = rememberLinkedText(description),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = if (descriptionExpanded) Int.MAX_VALUE else 5,
                                overflow = TextOverflow.Ellipsis,
                                modifier =
                                    Modifier.padding(top = Spacings.small)
                                        .widthIn(max = 900.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable { descriptionExpanded = !descriptionExpanded }
                                        .animateContentSize(),
                            )
                        }
                },
            )
            if (model.similar.isNotEmpty()) {
                SectionRow(
                    title = "More like this",
                    modifier = Modifier.padding(top = Spacings.large),
                ) {
                    items(model.similar, key = { it.youtubeId }) { similar ->
                        VideoCard(
                            video = similar,
                            onClick = { navigator.open(Route.Video(similar.youtubeId)) },
                            modifier = Modifier.width(ROW_CARD_WIDTH),
                        )
                    }
                }
            }
            Column(
                modifier =
                    Modifier.padding(horizontal = PagePadding, vertical = Spacings.large)
                        .widthIn(max = 1000.dp)
            ) {
                Comments(model.comments)
            }
        }
        ColumnScrollbar(model.scroll)
    }

    if (saveDialog) {
        SaveToPlaylistDialog(model = model, onDismiss = { saveDialog = false })
    }
}

/**
 * Downloading the video to this PC, as round buttons: start, pause and go on, or show the file,
 * each with one beside it that takes the video off this PC again.
 */
@Composable
private fun DownloadButton(
    download: LocalDownload?,
    canDownload: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
) {
    when (download?.state) {
        LocalDownload.State.QUEUED,
        LocalDownload.State.RUNNING -> {
            WideButton(
                icon = "ic_pause",
                label =
                    download.progress?.let { "Downloading ${(it * 100).toInt()}%" }
                        ?: "Waiting to download",
                onClick = onPause,
            )
            SquareButton(icon = "ic_x", label = "Cancel the download", onClick = onCancel)
        }
        LocalDownload.State.PAUSED,
        LocalDownload.State.FAILED -> {
            WideButton(
                icon = "ic_download",
                label = if (download.state == LocalDownload.State.FAILED) "Try again" else "Go on",
                onClick = if (download.kept != null) onResume else onDownload,
            )
            if (download.kept != null) {
                SquareButton(icon = "ic_x", label = "Cancel the download", onClick = onCancel)
            }
        }
        LocalDownload.State.DONE ->
            if (download.kept != null) {
                WideButton(icon = "ic_trash", label = "Delete", onClick = onCancel)
            }
        else ->
            WideButton(
                icon = "ic_download",
                label = "Download",
                onClick = onDownload,
                enabled = canDownload,
            )
    }
}

/** "23 mins left" in a video that was started. */
private fun minutesLeft(video: TaVideo, position: Double): String {
    val length = video.player?.duration?.takeIf { it > 0 } ?: return "Resume"
    val minutes = ((length - position) / 60).toInt().coerceAtLeast(1)
    return "$minutes ${if (minutes == 1) "min" else "mins"} left"
}

/** A wide button with its icon and label, the main one filled in the accent. */
@Composable
private fun WideButton(
    icon: String,
    label: String,
    onClick: () -> Unit,
    main: Boolean = false,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        color =
            if (main) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
        contentColor =
            if (main) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f),
        modifier = Modifier.height(48.dp).widthIn(min = if (main) 180.dp else 140.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            modifier = Modifier.padding(horizontal = 18.dp),
        ) {
            AppIcon(name = icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (main) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/** A square button for a mark, red while it's on: watched, liked. */
@Composable
private fun SquareButton(icon: String, label: String, onClick: () -> Unit, on: Boolean = false) {
    Tooltip(label) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
            modifier = Modifier.size(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                AppIcon(
                    name = icon,
                    contentDescription = label,
                    tint = if (on) MarkRed else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

// The red of a mark that's on, as on the phone
private val MarkRed = Color(0xFFE5484D)

@Composable
fun DownloadProgress(download: LocalDownload) {
    Column(modifier = Modifier.padding(top = Spacings.small).widthIn(max = 420.dp)) {
        when (download.state) {
            LocalDownload.State.QUEUED,
            LocalDownload.State.RUNNING -> {
                val progress = download.progress
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    text = "Saving to ${download.file.parent}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LocalDownload.State.PAUSED ->
                Text(
                    text = "The download is paused",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            LocalDownload.State.DONE ->
                Text(
                    text = "Saved as ${download.file.path}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            LocalDownload.State.FAILED ->
                Text(
                    text = "The download failed: ${download.error.orEmpty()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            LocalDownload.State.CANCELLED -> {}
        }
    }
}

@Composable
private fun Comments(comments: List<TaComment>?) {
    val count = comments?.sumOf { 1 + it.replies.size }
    SectionTitle(
        if (count != null && count > 0) "Comments ($count)" else "Comments",
        Modifier.padding(top = Spacings.medium),
    )
    when {
        comments == null -> CircularProgressIndicator(modifier = Modifier.padding(Spacings.medium))
        comments.isEmpty() ->
            Text(
                text = "No comments saved",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        else -> comments.forEach { CommentItem(it) }
    }
}

@Composable
private fun CommentItem(comment: TaComment) {
    var showReplies by rememberSaveable(comment.id) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        CommentBody(comment)
        if (comment.replies.isNotEmpty()) {
            TextButton(
                onClick = { showReplies = !showReplies },
                modifier = Modifier.padding(start = 40.dp),
            ) {
                Text(if (showReplies) "Hide replies" else "Show ${comment.replies.size} replies")
            }
            if (showReplies) {
                Column(modifier = Modifier.padding(start = 40.dp)) {
                    comment.replies.forEach { CommentBody(it) }
                }
            }
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = Spacings.extraSmall))
    }
}

@Composable
private fun CommentBody(comment: TaComment) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = Spacings.small)) {
        TaAvatar(path = comment.authorThumbnail, size = 32.dp)
        Spacer(Modifier.width(Spacings.small))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = comment.author,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (comment.authorIsUploader) FontWeight.Bold else null,
                    color =
                        if (comment.authorIsUploader) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                comment.timeText?.let {
                    Text(
                        text = " • $it",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = rememberLinkedText(comment.text),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacings.extraSmall),
                modifier = Modifier.padding(top = Spacings.extraSmall),
            ) {
                AppIcon(
                    name = "ic_thumbs_up",
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = formatCount(comment.likeCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (comment.isFavorited) {
                    Text(
                        text = " • Hearted by the creator",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Puts the video in or takes it out of TubeArchivist's own playlists, or makes a new one. */
@Composable
private fun SaveToPlaylistDialog(model: VideoModel, onDismiss: () -> Unit) {
    val navigator = LocalNavigator.current
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        TextInputDialog(
            title = "New playlist",
            label = "Name",
            confirmLabel = "Make",
            onConfirm = { name ->
                if (name.isNotBlank()) model.createPlaylist(name.trim(), navigator::message)
            },
            onDismiss = { creating = false },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save to playlist") },
        text = {
            val playlists = model.customPlaylists
            when {
                playlists == null -> CircularProgressIndicator()
                playlists.isEmpty() -> Text("You have no playlists of your own yet.")
                else ->
                    LazyColumn(modifier = Modifier.height(320.dp)) {
                        items(playlists, key = { it.id }) { playlist ->
                            val inPlaylist = playlist.entries.any { it.youtubeId == model.videoId }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .clickable {
                                            model.setInPlaylist(
                                                playlist,
                                                !inPlaylist,
                                                navigator::message,
                                            )
                                        }
                                        .padding(vertical = Spacings.small),
                            ) {
                                androidx.compose.material3.Checkbox(
                                    checked = inPlaylist,
                                    onCheckedChange = {
                                        model.setInPlaylist(playlist, it, navigator::message)
                                    },
                                )
                                Text(playlist.name, modifier = Modifier.weight(1f))
                            }
                        }
                    }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { TextButton(onClick = { creating = true }) { Text("New playlist") } },
    )
}

/** The video's side on the server: its file, streams, subtitles and what can be done to it. */
@Composable
private fun VideoServerSide(model: VideoModel, video: TaVideo) {
    val navigator = LocalNavigator.current
    var confirm by remember { mutableStateOf<VideoAction?>(null) }
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacings.medium),
            modifier =
                Modifier.fillMaxSize().verticalScroll(model.serverScroll).padding(Spacings.default),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacings.medium)) {
                SectionCard("File", modifier = Modifier.weight(1f)) {
                    video.mediaUrl?.let { InfoRow("Path", it) }
                    video.mediaSize?.let { InfoRow("Size", formatSize(it, model.metricSizes)) }
                    video.player
                        ?.duration
                        ?.takeIf { it > 0 }
                        ?.let { InfoRow("Length", formatDuration(it)) }
                    video.dateDownloaded?.let {
                        InfoRow("Downloaded", anyDate(it.toString()).orEmpty())
                    }
                    video.streams.forEach { stream ->
                        val size =
                            if (stream.width != null && stream.height != null)
                                " ${stream.width}×${stream.height}"
                            else ""
                        val rate = stream.bitrate?.let { " · ${it / 1000} kbit/s" }.orEmpty()
                        InfoRow(
                            stream.type.replaceFirstChar { it.uppercase() },
                            "${stream.codec}$size$rate",
                        )
                    }
                    if (video.subtitles.isNotEmpty()) {
                        InfoRow(
                            "Subtitles",
                            video.subtitles.joinToString { sub ->
                                sub.name
                                    ?: sub.lang + if (sub.source == "auto") " (automatic)" else ""
                            },
                        )
                    }
                }
                SectionCard("Details", modifier = Modifier.weight(1f)) {
                    InfoRow("Video ID", video.youtubeId)
                    video.type?.let { InfoRow("Type", it.replaceFirstChar { c -> c.uppercase() }) }
                    fullDate(video.published)?.let { InfoRow("Published", it) }
                    anyDate(video.lastRefresh)?.let { InfoRow("Last refreshed", it) }
                    video.active?.let { InfoRow("On YouTube", if (it) "Yes" else "No, removed") }
                    if (video.category.isNotEmpty())
                        InfoRow("Category", video.category.joinToString())
                    if (video.tags.isNotEmpty()) InfoRow("Tags", video.tags.take(12).joinToString())
                    video.stats?.dislikeCount?.let { InfoRow("Dislikes", formatCount(it)) }
                }
            }
            SectionCard("Actions") {
                Text(
                    text =
                        "Reindex looks the video up on YouTube again. Redownload replaces its file. Delete removes it and its file from the server.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacings.medium))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacings.small)) {
                    VideoAction.entries.forEach { action ->
                        OutlinedButton(onClick = { confirm = action }) { Text(action.label) }
                    }
                }
            }
        }
        ColumnScrollbar(model.serverScroll)
    }
    confirm?.let { action ->
        ConfirmDialog(
            title = "${action.label} this video?",
            text =
                action.confirm
                    .replace("the videos", "the video")
                    .replace("their files", "its file"),
            confirmLabel = action.label,
            onConfirm = { model.runAction(action, navigator::message) },
            onDismiss = { confirm = null },
        )
    }
}

/** The facts under the title, as on Jellyfin: the date, the length, views and likes. */
private fun videoInfo(video: TaVideo): List<String> =
    listOfNotNull(
        fullDate(video.published),
        video.player?.duration?.takeIf { it > 0 }?.let { formatDuration(it) },
        video.stats?.viewCount?.let { "${formatCount(it)} views" },
        video.stats?.likeCount?.let { "${formatCount(it)} likes" },
    )

/** The video's channel: its picture, its name in large type and its subscribers, to open it. */
@Composable
private fun VideoChannel(channel: TaChannel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacings.medium),
        modifier =
            Modifier.padding(vertical = Spacings.small)
                .clip(MaterialTheme.shapes.medium)
                .clickable(onClick = onClick)
                .padding(end = Spacings.medium),
    ) {
        Box(
            modifier =
                Modifier.size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            TaImage(path = channel.thumbUrl, modifier = Modifier.fillMaxSize())
        }
        Column {
            Text(
                text = channel.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            channel.subs?.let {
                Text(
                    text = "${formatCount(it)} subscribers",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
