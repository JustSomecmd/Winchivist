package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.toBitmap
import dev.jdtech.jellyfin.jrwi.JrwiItem
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.Kept
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalDownload
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.Navigator
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.jrwi.JrwiBar
import dev.jdtech.tubedroid.desktop.jrwi.JrwiImage
import dev.jdtech.jellyfin.jrwi.JrwiShow
import dev.jdtech.tubedroid.desktop.jrwi.JrwiLook
import dev.jdtech.tubedroid.desktop.jrwi.JrwiPage
import dev.jdtech.tubedroid.desktop.jrwi.JrwiShape
import dev.jdtech.tubedroid.desktop.jrwi.JrwiTheme
import dev.jdtech.tubedroid.desktop.jrwi.ShowColours
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.CardShape
import dev.jdtech.tubedroid.desktop.ui.GridScrollbar
import dev.jdtech.tubedroid.desktop.ui.ItemAction
import dev.jdtech.tubedroid.desktop.ui.MediaCard
import dev.jdtech.tubedroid.desktop.ui.OverlayLabel
import dev.jdtech.tubedroid.desktop.ui.PageBar
import dev.jdtech.tubedroid.desktop.ui.PagePadding
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.TaImage
import dev.jdtech.tubedroid.desktop.ui.Tooltip
import dev.jdtech.tubedroid.desktop.ui.formatDuration
import dev.jdtech.tubedroid.desktop.ui.formatSize
import dev.jdtech.tubedroid.desktop.ui.pictureFrom
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// What Winchivist downloaded to this PC and keeps track of: a page for TubeArchivist's videos by
// channel, and one for the archive's episodes by show, each with what's still on its way at the top

/** TubeArchivist's videos on this PC, by channel. */
@Composable
fun OnThisPcScreen() {
    Column(modifier = Modifier.fillMaxSize()) {
        PageBar(title = "On this PC", onBack = null)
        OnThisPc(service = Kept.TUBEARCHIVIST)
    }
}

/** The archive's episodes on this PC, by show, in the archive's look. */
@Composable
fun JrwiOnThisPcScreen() {
    JrwiTheme {
        JrwiPage {
            Column(modifier = Modifier.fillMaxSize()) {
                JrwiBar(title = "On this PC", onBack = null)
                OnThisPc(service = Kept.JRWI)
            }
        }
    }
}

/**
 * What's listed under one heading: a channel's videos, or a show's episodes. [id] is the channel's
 * or the show's, for its picture.
 */
private data class KeptGroup(
    val name: String,
    val route: Route?,
    val items: List<Kept>,
    val id: String? = null,
)

// Which sections are open, kept while the page is
private class OpenSections {
    val open = mutableStateMapOf<String, Boolean>()
}

// The pictures over the sections: each show's from the archive, each channel's banner from
// TubeArchivist, read once while the page is, and nothing for one that can't be read
private class SectionPictures {
    val pictures = mutableStateMapOf<String, String?>()
    /** Each channel's colours, from its banner once it has loaded. */
    val colours = mutableStateMapOf<String, ShowColours>()
}

@Composable
private fun OnThisPc(service: String) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val archive = service == Kept.JRWI
    val grid = rememberPageModel("on-this-pc-$service") { LazyGridState() }
    // What was deleted in Explorer since stops showing here
    LaunchedEffect(Unit) { app.downloads.recheck() }
    val whole = app.downloads.onThisPc(service)
    val coming = app.downloads.unfinished(service)
    // The archive's in its own order of shows, an episode under every show it's listed in
    val shows = if (archive) app.jrwi.shows else emptyList()
    LaunchedEffect(archive) {
        if (archive) runCatching { app.jrwi.loadShows() }
    }
    val groups = remember(whole, archive, shows) { grouped(whole, archive, shows) }
    val sections = rememberPageModel("on-this-pc-open-$service") { OpenSections() }
    val pictures = rememberPageModel("on-this-pc-pictures-$service") { SectionPictures() }
    val marks = rememberPageModel("on-this-pc-marks-$service") { scope -> TileMarks(app, scope) }
    LaunchedEffect(groups.map { it.id }) {
        groups
            .mapNotNull { it.id }
            .filter { it !in pictures.pictures }
            .forEach { id ->
                pictures.pictures[id] =
                    try {
                        if (archive) {
                            app.jrwi
                                .loadShows()
                                .firstOrNull { it.id == id }
                                ?.let { show -> show.banner ?: show.image ?: show.poster }
                        } else {
                            app.api.getChannel(id).bannerUrl
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
            }
    }
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = grid,
            // Each channel or show one card, as many across as the window fits
            columns = GridCells.Adaptive(minSize = GROUP_MIN_WIDTH),
            contentPadding = PaddingValues(PagePadding),
            horizontalArrangement = Arrangement.spacedBy(Spacings.large),
            verticalArrangement = Arrangement.spacedBy(Spacings.large),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "folder", span = { GridItemSpan(maxLineSpan) }) {
                FolderLine(whole, archive)
            }
            if (coming.isNotEmpty()) {
                item(key = "coming", span = { GridItemSpan(maxLineSpan) }) {
                    ComingCard(service, coming, archive)
                }
            }
            if (whole.isEmpty() && coming.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text =
                            if (archive) {
                                "Nothing downloaded yet. An episode's page, and a show's, has a " +
                                    "download button."
                            } else {
                                "Nothing downloaded yet. A video's page, and a playlist's, has a " +
                                    "download button."
                            },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = Spacings.large),
                    )
                }
            }
            items(groups, key = { "group:" + (it.id ?: it.name) }) { group ->
                GroupCard(
                    group = group,
                    picture = group.id?.let { pictures.pictures[it] },
                    archive = archive,
                    open = sections.open[group.name] == true,
                    onToggle = { sections.open[group.name] = sections.open[group.name] != true },
                    onOpenPage = { group.route?.let(navigator::open) },
                    marks = marks,
                    colours = pictures.colours,
                )
            }
        }
        GridScrollbar(grid)
    }
}

/** How much is on this PC and where, with a button that opens the folder. */
@Composable
private fun FolderLine(whole: List<Kept>, archive: Boolean) {
    val app = LocalApp.current
    val folder = app.settings.downloadFolder
    val size = whole.sumOf { it.size ?: 0L }
    val count =
        when {
            whole.isEmpty() -> "Downloads go to $folder"
            archive -> "${counted(whole.size, "episode")} · ${formatSize(size, true)} in $folder"
            else -> "${counted(whole.size, "video")} · ${formatSize(size, true)} in $folder"
        }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = count,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { runCatching { java.awt.Desktop.getDesktop().open(File(folder)) } }) {
            Text("Open folder")
        }
    }
}

/**
 * The downloads still to finish, in the order they're fetched, each with what can be done to it.
 */
@Composable
private fun ComingCard(service: String, coming: List<LocalDownload>, archive: Boolean) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val shape = if (archive) JrwiShape else RoundedCornerShape(12.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(Spacings.small),
        modifier =
            Modifier.fillMaxWidth()
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(Spacings.medium),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Downloads in progress · ${coming.size}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (coming.any { it.active }) {
                TextButton(onClick = { app.downloads.pauseAll(service) }) { Text("Pause all") }
            } else {
                TextButton(onClick = { app.downloads.resumeAll(service) }) {
                    Text("Go on with all")
                }
            }
        }
        coming.forEach { download ->
            ComingRow(
                download = download,
                onOpen = { download.route?.let(navigator::open) },
                onPause = { app.downloads.pause(download.id) },
                onResume = { app.downloads.resume(download.id) },
                onRemove = { app.downloads.remove(download.id) },
            )
        }
    }
}

@Composable
private fun ComingRow(
    download: LocalDownload,
    onOpen: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val failed = download.state == LocalDownload.State.FAILED
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f).clickable(onClick = onOpen)) {
            Text(
                text = download.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = comingText(download),
                style = MaterialTheme.typography.bodySmall,
                color = if (failed) colors.error else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (download.state == LocalDownload.State.RUNNING) {
                val progress = download.progress
                val bar = Modifier.fillMaxWidth().padding(top = 6.dp)
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress }, modifier = bar)
                } else {
                    LinearProgressIndicator(modifier = bar)
                }
            }
        }
        Spacer(Modifier.width(Spacings.small))
        if (download.active) {
            RowButton(icon = "ic_pause", label = "Pause", onClick = onPause)
        } else {
            RowButton(
                icon = if (failed) "ic_refresh" else "ic_play",
                label = if (failed) "Try again" else "Go on",
                onClick = onResume,
            )
        }
        RowButton(icon = "ic_x", label = "Take it off this PC", onClick = onRemove)
    }
}

@Composable
private fun RowButton(icon: String, label: String, onClick: () -> Unit) {
    Tooltip(label) {
        IconButton(onClick = onClick) {
            AppIcon(name = icon, contentDescription = label, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * A channel's or a show's downloads as one card, as the phone has them: its banner across the top
 * with its name, how many downloads and their size and a button to its page, then its downloads as
 * a grid of tiles. Closed, it shows [CLOSED_ROWS] rows and "N more"; a click on the banner or that
 * line opens it. A channel's card takes its colour from its banner, a show's from the show's
 * colours.
 */
@Composable
private fun GroupCard(
    group: KeptGroup,
    picture: String?,
    archive: Boolean,
    open: Boolean,
    onToggle: () -> Unit,
    onOpenPage: () -> Unit,
    marks: TileMarks,
    colours: MutableMap<String, ShowColours>,
) {
    val app = LocalApp.current
    val colors = MaterialTheme.colorScheme
    val shape = if (archive) JrwiShape else RoundedCornerShape(14.dp)
    val tint = group.id?.let { id -> if (archive) app.jrwiLook.coloursOf(id) else colours[id] }
    val background = tint?.main ?: colors.surfaceContainer
    val onCard = if (tint != null) Color.White else colors.onSurface
    val muted = if (tint != null) Color.White.copy(alpha = 0.78f) else colors.onSurfaceVariant
    val accent = tint?.accent ?: colors.primary
    val size = group.items.sumOf { it.size ?: 0L }
    Column(modifier = Modifier.fillMaxWidth().clip(shape).background(background)) {
        Box(
            modifier = Modifier.fillMaxWidth().height(BANNER_HEIGHT).clickable(onClick = onToggle)
        ) {
            if (picture != null) {
                if (archive) {
                    JrwiImage(path = picture, modifier = Modifier.fillMaxSize())
                } else {
                    BannerPicture(
                        path = picture,
                        onColours = { found -> group.id?.let { colours[it] = found } },
                    )
                }
                // Into the card's own colour at the foot, and darker behind the name
                Box(
                    modifier =
                        Modifier.fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    1f to background.copy(alpha = 0.95f),
                                )
                            )
                            .background(
                                Brush.horizontalGradient(
                                    0f to Color.Black.copy(alpha = 0.55f),
                                    0.7f to Color.Transparent,
                                )
                            )
                )
            }
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier =
                    Modifier.fillMaxSize()
                        .padding(horizontal = Spacings.large, vertical = Spacings.medium),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (picture != null) Color.White else onCard,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text =
                            "${counted(group.items.size, "download")} · ${formatSize(size, true)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (picture != null) Color.White.copy(alpha = 0.85f) else muted,
                    )
                }
                if (group.route != null) {
                    TextButton(onClick = onOpenPage) {
                        Text(
                            if (archive) "Open show" else "Open channel",
                            color = if (picture != null) Color.White else onCard,
                        )
                    }
                }
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(Spacings.medium)) {
            val columns =
                ((maxWidth + Spacings.medium) / (TILE_MIN_WIDTH + Spacings.medium))
                    .toInt()
                    .coerceAtLeast(2)
            val closedCount = columns * CLOSED_ROWS
            val shown = if (open) group.items else group.items.take(closedCount)
            Column(verticalArrangement = Arrangement.spacedBy(Spacings.medium)) {
                shown.chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacings.medium)) {
                        row.forEach { kept ->
                            Box(modifier = Modifier.weight(1f)) { KeptCard(kept, archive, marks) }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (group.items.size > closedCount) {
                    Text(
                        text = if (open) "Show fewer" else "${group.items.size - closedCount} more",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        modifier =
                            Modifier.clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onToggle)
                                .padding(horizontal = Spacings.small, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

/** A channel's banner from TubeArchivist, telling [onColours] the colours it gives the card. */
@Composable
private fun BannerPicture(path: String, onColours: (ShowColours) -> Unit) {
    val app = LocalApp.current
    AsyncImage(
        model = pictureFrom(app.api.mediaUrl(path)),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            runCatching {
                    JrwiLook.coloursFrom(state.result.image.toBitmap().asComposeImageBitmap())
                }
                .getOrNull()
                ?.let(onColours)
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * Whether each download was watched and how far it got: TubeArchivist's video (with the marks made
 * since) or the archive's item, read once a run each while the page shows, four at a time, from the
 * copy kept with the download when the server can't be reached.
 */
private class TileMarks(private val app: AppGraph, private val scope: CoroutineScope) {
    val videos = mutableStateMapOf<String, TaVideo>()
    val items = mutableStateMapOf<String, JrwiItem>()
    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val asking = Semaphore(AT_ONCE)

    fun ask(kept: Kept) {
        if (!asked.add(kept.id)) return
        scope.launch {
            asking.withPermit {
                try {
                    if (kept.service == Kept.JRWI) {
                        val post = kept.episode?.post ?: return@withPermit
                        items[kept.id] = app.pages.item(post)
                    } else {
                        videos[kept.id] = app.pages.video(kept.id)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // No marks on it
                }
            }
        }
    }

    /** Whether it was watched, and how far through it is from 0 to 1 when it's started. */
    fun markOf(kept: Kept): Pair<Boolean, Float?> {
        videos[kept.id]?.let { read ->
            val player = app.changes.apply(read).player ?: return false to null
            return player.watched to player.progress?.let { (it / 100).toFloat() }
        }
        items[kept.id]?.let { item ->
            val progress = app.jrwi.progressOf(item) ?: return false to null
            val fraction =
                progress.duration?.takeIf { it > 0 }?.let { (progress.position / it).toFloat() }
            return progress.finished to fraction
        }
        return false to null
    }

    private companion object {
        const val AT_ONCE = 4
    }
}

/** How narrow a channel's or a show's card can be: the page fits as many as it can across. */
private val GROUP_MIN_WIDTH = 560.dp

/** How narrow a download's tile can be inside its card. */
private val TILE_MIN_WIDTH = 170.dp

/** How tall a card's banner is. */
private val BANNER_HEIGHT = 112.dp

/** How many rows of tiles a closed card shows. */
private const val CLOSED_ROWS = 2

/**
 * One download as a tile: its picture with its size and length in the corner and a watched tick or
 * how far it got, and its name under it.
 */
@Composable
private fun KeptCard(kept: Kept, archive: Boolean, marks: TileMarks) {
    LaunchedEffect(kept.id) { marks.ask(kept) }
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val folder = app.settings.downloadFolder
    MediaCard(
        title = kept.title,
        subtitle = numberOf(kept, archive),
        onClick = { navigator.open(kept.route) },
        onPlay = { play(kept, navigator) },
        actions =
            listOf(
                ItemAction("Show in folder") {
                    runCatching {
                        val file = File(folder, kept.file.replace('/', File.separatorChar))
                        java.awt.Desktop.getDesktop().open(file.parentFile)
                    }
                },
                ItemAction("Remove from this PC") {
                    app.downloads.remove(kept.id)
                    navigator.message("Took ${kept.title} off this PC")
                },
            ),
        imageShape = if (archive) JrwiShape else CardShape,
    ) {
        KeptPicture(kept, archive, marks.markOf(kept))
    }
}

@Composable
private fun BoxScope.KeptPicture(kept: Kept, archive: Boolean, mark: Pair<Boolean, Float?>) {
    // The picture comes from the server that holds the file
    if (kept.service == Kept.JRWI) {
        JrwiImage(path = kept.picture, modifier = Modifier.fillMaxSize())
    } else {
        TaImage(path = kept.picture, modifier = Modifier.fillMaxSize())
    }
    // Its size and length in the corner, as the phone's tiles have them
    val length =
        listOfNotNull(
                kept.size?.takeIf { it > 0 }?.let { formatSize(it, true) },
                kept.seconds?.takeIf { it > 0 }?.let { formatDuration(it) },
            )
            .joinToString(" · ")
            .ifEmpty { null }
    if (archive) {
        // The archive's own label: what kind of version it is, in the mark for "on this PC"
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier.align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .clip(JrwiShape)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            AppIcon(
                name = if (kept.audio) "ic_headphones" else "ic_film",
                contentDescription = if (kept.audio) "Audio" else "Video",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp),
            )
            length?.let {
                Text(text = it, style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
    } else if (length != null) {
        OverlayLabel(
            text = length,
            modifier = Modifier.align(Alignment.BottomEnd).padding(Spacings.small),
        )
    }
    val (watched, progress) = mark
    if (watched) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier.align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .background(MaterialTheme.colorScheme.primary),
        ) {
            AppIcon(
                name = "ic_check",
                contentDescription = "Watched",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(14.dp),
            )
        }
    } else if (progress != null && progress > 0f) {
        Box(
            modifier =
                Modifier.align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color.Black.copy(alpha = 0.4f))
        ) {
            Box(
                modifier =
                    Modifier.fillMaxWidth(progress.coerceIn(0f, 1f))
                        .height(4.dp)
                        .background(MaterialTheme.colorScheme.primary)
            )
        }
    }
}

private fun play(kept: Kept, navigator: Navigator) {
    val episode = kept.episode
    when {
        kept.service == Kept.TUBEARCHIVIST -> navigator.play(PlayerRequest.Ta(videoId = kept.id))
        episode == null -> navigator.open(kept.route)
        kept.audio -> navigator.listen(PlayerRequest.Jrwi(episode.item, audio = true))
        else -> navigator.play(PlayerRequest.Jrwi(episode.item, audio = false))
    }
}

// The episode's number under an archive tile; the size is on its picture
private fun numberOf(kept: Kept, archive: Boolean): String? {
    val episode = kept.episode
    val number =
        when {
            !archive || episode?.episode == null -> null
            episode.season != null -> "Season ${episode.season}, episode ${episode.episode}"
            else -> "Episode ${episode.episode}"
        }
    return number
}

private fun comingText(download: LocalDownload): String {
    val size = download.kept?.size?.takeIf { it > 0 }
    val got =
        when {
            size != null && download.have > 0 ->
                "${formatSize(download.have, true)} of ${formatSize(size, true)}"
            size != null -> formatSize(size, true)
            download.have > 0 -> formatSize(download.have, true)
            else -> null
        }
    val group = download.kept?.group?.takeIf { it.isNotBlank() }
    val state =
        when (download.state) {
            LocalDownload.State.RUNNING -> download.progress?.let { "${(it * 100).toInt()}%" }
            LocalDownload.State.QUEUED -> "In queue"
            LocalDownload.State.PAUSED -> "Paused"
            LocalDownload.State.FAILED -> "Failed: ${download.error.orEmpty()}"
            else -> null
        }
    return listOfNotNull(group, state, got).joinToString(" · ")
}

// The heading a download goes under by its name
private fun nameOf(kept: Kept, archive: Boolean): String {
    val name = if (archive) kept.episode?.show ?: kept.group else kept.group
    return name.ifBlank { if (archive) "Other posts" else "Other videos" }
}

private fun counted(count: Int, what: String): String =
    if (count == 1) "1 $what" else "$count ${what}s"

/**
 * The downloads under their headings. TubeArchivist's go by channel, newest first. The archive's go
 * by show: the numbered episodes in season and episode order, an episode's video before its audio,
 * then the rest by name.
 */
private fun grouped(whole: List<Kept>, archive: Boolean, shows: List<JrwiShow>): List<KeptGroup> {
    // Each of the archive's episodes under its own show and every other show it's listed in
    val placed: List<Pair<String, Kept>> =
        whole.flatMap { kept ->
            val own = (if (archive) kept.episode?.showId else null) ?: nameOf(kept, archive)
            val others = if (archive) kept.episode?.places.orEmpty() else emptyList()
            (listOf(own) + others).distinct().map { it to kept }
        }
    val order = shows.withIndex().associate { (i, show) -> show.id to i }
    return placed
        // The archive's by the show's ID, which stays as it is, where its name as kept with each
        // download can differ: such as the ID itself, for one kept while the shows couldn't be read
        .groupBy({ it.first }, { it.second })
        .map { (key, items) ->
            val ownShow = archive && items.any { it.episode?.showId == key }
            val showId = if (archive && (ownShow || key in order)) key else null
            val name =
                shows.firstOrNull { it.id == key }?.name
                    ?: items
                        .filter { it.episode?.showId == key }
                        .map { nameOf(it, archive) }
                        .firstOrNull { it != key }
                    ?: if (archive && !ownShow) key else nameOf(items.first(), archive)
            val first = items.first()
            val route =
                if (archive) showId?.let { Route.JrwiShowPage(it) }
                else first.groupId?.let { Route.Channel(it) }
            val sorted =
                if (archive) {
                    items.sortedWith(
                        compareBy<Kept>(
                            { it.episode?.episode == null },
                            { it.episode?.season ?: 0 },
                            { it.episode?.episode ?: 0 },
                            { it.title.lowercase() },
                            { it.audio },
                        )
                    )
                } else {
                    items.sortedWith(
                        compareByDescending<Kept> { it.date.orEmpty() }
                            .thenByDescending { it.added }
                    )
                }
            val id = if (archive) showId else first.groupId
            KeptGroup(name, route, sorted, id)
        }
        // The archive's shows in its own order, the rest by name
        .sortedWith(
            compareBy<KeptGroup>({ order[it.id] ?: Int.MAX_VALUE }, { it.name.lowercase() })
        )
}
