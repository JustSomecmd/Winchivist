package dev.jdtech.tubedroid.desktop.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.jdtech.jellyfin.tubearchivist.TaChannel
import dev.jdtech.jellyfin.tubearchivist.TaPlaylist
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.coordinator.SeenVideos
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import kotlinx.coroutines.flow.distinctUntilChanged
import dev.jdtech.tubedroid.desktop.screens.videoActions
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuArea

/** An image from TubeArchivist, by the path the API gives, such as /cache/videos/... */
@Composable
fun TaImage(
    path: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val api = LocalApp.current.api
    AsyncImage(
        model = pictureFrom(api.mediaUrl(path)),
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
    )
}

/**
 * What the picture at [url] is loaded from: the copy that was kept with a download when there's
 * one, which needs no server, and otherwise the address itself.
 */
@Composable
fun pictureFrom(url: String?): Any? = url?.let { LocalApp.current.pages.local(it) ?: it }

/** A line across a page that's shown as it's kept on this PC, as its server can't be reached. */
@Composable
fun KeptNotice(text: String, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = Spacings.medium, vertical = 8.dp),
    ) {
        AppIcon(
            name = "ic_download",
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun TaAvatar(path: String?, size: Dp, modifier: Modifier = Modifier) {
    TaImage(path = path, modifier = modifier.size(size).clip(CircleShape))
}

/** A label on top of a picture, such as a video's length. */
@Composable
fun OverlayLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        modifier =
            modifier
                .background(Color.Black.copy(alpha = 0.75f), MaterialTheme.shapes.extraSmall)
                .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

/**
 * A video's thumbnail with its length, watched tick and how far it was watched, and a mark at the
 * bottom left when it's on this PC.
 */
@Composable
fun VideoThumbnail(video: TaVideo, modifier: Modifier = Modifier) {
    Box(modifier = modifier.aspectRatio(16f / 9f).clip(CardShape)) { VideoThumbnailContent(video) }
}

/** What a video's thumbnail shows, inside a card's picture. */
@Composable
fun BoxScope.VideoThumbnailContent(shown: TaVideo) {
    // A mark made since TubeArchivist's copy was read shows at once
    val video = LocalApp.current.changes.apply(shown)
    TaImage(path = video.thumbUrl, modifier = Modifier.fillMaxSize())
    val player = video.player
    if (player != null && player.duration > 0) {
        OverlayLabel(
            text = formatDuration(player.duration),
            modifier = Modifier.align(Alignment.BottomEnd).padding(Spacings.small),
        )
    }
    if (player?.watched == true) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.align(Alignment.TopEnd).padding(Spacings.small),
        ) {
            AppIcon(
                name = "ic_check",
                contentDescription = "Watched",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.padding(4.dp).size(14.dp),
            )
        }
    }
    if (LocalApp.current.downloads.isKept(video.youtubeId)) {
        Surface(
            shape = CircleShape,
            color = Color.Black.copy(alpha = 0.7f),
            // At the bottom left: the top corners are the playlist's count and the watched tick
            modifier = Modifier.align(Alignment.BottomStart).padding(Spacings.small),
        ) {
            AppIcon(
                name = "ic_download",
                contentDescription = "On this PC",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(4.dp).size(14.dp),
            )
        }
    }
    val progress = player?.progress
    if (player?.watched != true && progress != null && progress > 0) {
        Box(
            modifier =
                Modifier.align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color.Black.copy(alpha = 0.4f))
        ) {
            Box(
                modifier =
                    Modifier.fillMaxWidth((progress / 100).toFloat().coerceIn(0f, 1f))
                        .height(4.dp)
                        .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

/**
 * A video as a card, as Jellyfin shows episodes: the thumbnail, then the title and the channel. The
 * play button on hover plays it straight away.
 */
@Composable
fun VideoCard(
    video: TaVideo,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showChannel: Boolean = true,
    actions: List<ItemAction> = emptyList(),
) {
    val navigator = LocalNavigator.current
    MediaCard(
        title = video.title,
        subtitle = videoSubtitle(video, showChannel),
        onClick = onClick,
        onPlay = { navigator.play(PlayerRequest.Ta(videoId = video.youtubeId)) },
        // Every video can be saved to Watch Later or a playlist from its menu
        actions = actions + videoActions(video),
        modifier = modifier,
    ) {
        VideoThumbnailContent(video)
    }
}

/** A video in a list: a small thumbnail with the title beside it. */
@Composable
fun VideoRow(
    video: TaVideo,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int? = null,
    /** More in its right-click menu, before saving to a playlist. */
    actions: List<ItemAction> = emptyList(),
    /** What sits at the row's end, such as a ⋮ button. */
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val all = actions + videoActions(video)
    ContextMenuArea(items = { all.map { ContextMenuItem(it.label, it.onClick) } }) {
        VideoRowContent(video, onClick, modifier, index, trailing)
    }
}

@Composable
private fun VideoRowContent(
    video: TaVideo,
    onClick: () -> Unit,
    modifier: Modifier,
    index: Int?,
    trailing: @Composable RowScope.() -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .clip(CardShape)
                .opensTabs(onClick)
                .clickable(onClick = onClick)
                .padding(Spacings.extraSmall),
    ) {
        index?.let {
            Text(
                text = "$it",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(32.dp),
            )
        }
        VideoThumbnail(video = video, modifier = Modifier.width(168.dp))
        Spacer(Modifier.width(Spacings.medium))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = video.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = videoSubtitle(video, showChannel = true),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

fun videoSubtitle(video: TaVideo, showChannel: Boolean): String {
    val parts = mutableListOf<String>()
    if (showChannel) video.channel?.name?.let { parts.add(it) }
    video.stats?.viewCount?.let { parts.add("${formatCount(it)} views") }
    relativeDate(video.published)?.let { parts.add(it) }
    return parts.joinToString(" • ")
}

/** A channel as a square card with its picture, its name and how many subscribe to it. */
@Composable
fun ChannelItem(
    channel: TaChannel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Under the subscribers, such as its newest download's age and its size on the server. */
    detail: String? = null,
    /** How many of its videos haven't been opened yet, on any device; nothing for 0 or null. */
    unseen: Int? = null,
) {
    MediaCard(
        title = channel.name,
        subtitle = channel.subs?.let { "${formatCount(it)} subscribers" },
        onClick = onClick,
        aspectRatio = 1f,
        modifier = modifier,
        detail = detail,
    ) {
        TaImage(path = channel.thumbUrl, modifier = Modifier.fillMaxSize())
        unseen
            ?.takeIf { it > 0 }
            ?.let { count ->
                Text(
                    text = SeenVideos.badge(count),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier =
                        Modifier.align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .semantics { contentDescription = "$count not seen" },
                )
            }
    }
}

/** A playlist as a card: its picture with how many videos it has, its name and channel. */
@Composable
fun PlaylistCard(playlist: TaPlaylist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val navigator = LocalNavigator.current
    val first = playlist.entries.firstOrNull { it.downloaded }
    MediaCard(
        title = playlist.name,
        subtitle = playlist.channelName,
        onClick = onClick,
        onPlay =
            first?.let { entry ->
                {
                    navigator.play(
                        PlayerRequest.Ta(
                            videoId = entry.youtubeId,
                            playlistId = playlist.id,
                            fromStart = true,
                        )
                    )
                }
            },
        modifier = modifier,
    ) {
        TaImage(path = playlist.thumbUrl, modifier = Modifier.fillMaxSize())
        if (playlist.entries.isNotEmpty()) {
            OverlayLabel(
                text = "${playlist.entries.size} videos",
                modifier = Modifier.align(Alignment.BottomEnd).padding(Spacings.small),
            )
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Medium,
        modifier = modifier.padding(vertical = Spacings.small),
    )
}

/** Loading spinner, error with retry, or a note when empty, for the end of a list. */
@Composable
fun ListFooter(
    loading: Boolean,
    error: String?,
    isEmpty: Boolean,
    onRetry: () -> Unit,
    emptyText: String? = null,
) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(Spacings.medium),
        contentAlignment = Alignment.Center,
    ) {
        when {
            loading -> CircularProgressIndicator()
            error != null ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = onRetry) { Text("Retry") }
                }
            isEmpty && emptyText != null ->
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    }
}

@Composable
fun <T> ListFooter(list: PagedList<T>, emptyText: String? = null) {
    ListFooter(
        loading = list.loading,
        error = list.error,
        isEmpty = list.items.isEmpty() && list.endReached,
        onRetry = list::loadMore,
        emptyText = emptyText,
    )
}

/**
 * Calls [onLoadMore] when the grid is scrolled close to its end, and again after each page while
 * the end is still in sight, so a wide window fills without scrolling.
 */
@Composable
fun LoadMoreEffect(state: LazyGridState, onLoadMore: () -> Unit) {
    val current by rememberUpdatedState(onLoadMore)
    LaunchedEffect(state) {
        snapshotFlow {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            val nearEnd =
                info.totalItemsCount > 0 && last >= info.totalItemsCount - LOAD_MORE_THRESHOLD
            // How many there are while near the end, so a page that arrives and still leaves the
            // end in sight asks for the next one, until the window is full or the list ends
            if (nearEnd) info.totalItemsCount else -1
        }
            .distinctUntilChanged()
            .collect { count -> if (count >= 0) current() }
    }
}

@Composable
fun LoadMoreEffect(state: LazyListState, onLoadMore: () -> Unit) {
    val current by rememberUpdatedState(onLoadMore)
    LaunchedEffect(state) {
        snapshotFlow {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            val nearEnd =
                info.totalItemsCount > 0 && last >= info.totalItemsCount - LOAD_MORE_THRESHOLD
            // How many there are while near the end, so a page that arrives and still leaves the
            // end in sight asks for the next one, until the window is full or the list ends
            if (nearEnd) info.totalItemsCount else -1
        }
            .distinctUntilChanged()
            .collect { count -> if (count >= 0) current() }
    }
}

private const val LOAD_MORE_THRESHOLD = 6

/**
 * The first row of a list whose other rows come and go. A lazy list holds on to the row at its top
 * by its key, so one that starts as only its footer follows the footer down once the rows arrive,
 * and a row that's added above the first one stays out of sight. With this always first, a list at
 * its top stays at its top.
 */
fun LazyListScope.listTop() {
    item(key = LIST_TOP, contentType = LIST_TOP) { Spacer(Modifier.height(1.dp)) }
}

fun LazyGridScope.gridTop() {
    item(key = LIST_TOP, span = { GridItemSpan(maxLineSpan) }, contentType = LIST_TOP) {
        Spacer(Modifier.height(1.dp))
    }
}

private const val LIST_TOP = "list-top"

/** A scroll bar along the right edge, as desktop apps have. */
@Composable
fun BoxScope.GridScrollbar(state: LazyGridState) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 2.dp),
    )
}

@Composable
fun BoxScope.ListScrollbar(state: LazyListState) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 2.dp),
    )
}

@Composable
fun BoxScope.ColumnScrollbar(state: ScrollState) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 2.dp),
    )
}

/** Text with web addresses that can be clicked. */
@Composable
fun rememberLinkedText(text: String): AnnotatedString {
    val linkColor = MaterialTheme.colorScheme.primary
    return remember(text, linkColor) {
        val styles = TextLinkStyles(style = SpanStyle(color = linkColor))
        buildAnnotatedString {
            var last = 0
            urlPattern.findAll(text).forEach { match ->
                append(text.substring(last, match.range.first))
                val url = match.value.trimEnd('.', ',', ')', '!', '?', ':', ';')
                // Opened by the app's own rule, not handed to Windows as it is
                withLink(LinkAnnotation.Url(url, styles) { openInBrowser(url) }) { append(url) }
                last = match.range.first + url.length
            }
            append(text.substring(last))
        }
    }
}

private val urlPattern = Regex("""https?://[^\s<>"]+""")

/** Asks before something that can't be undone, such as deleting videos from the server. */
@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                }
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A centered spinner or error for a page that loads as a whole. */
@Composable
fun PageState(loading: Boolean, error: String?, onRetry: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (loading) {
            CircularProgressIndicator()
        } else if (error != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text = error, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

/** A name and its value, for details such as a video's file on the server. */
@Composable
fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(200.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}

/** A card with a title, for the server sides of pages. */
@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(Spacings.medium)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = Spacings.small),
            )
            content()
        }
    }
}

/** Reaches past the list's padding on both sides, so a banner runs from edge to edge. */
fun Modifier.bleed(horizontal: Dp): Modifier = layout { measurable, constraints ->
    val sides = horizontal.roundToPx()
    val width = constraints.maxWidth + sides * 2
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-sides, 0) }
}
