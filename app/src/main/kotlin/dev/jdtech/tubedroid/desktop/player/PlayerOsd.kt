package dev.jdtech.tubedroid.desktop.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.jrwi.JrwiPurple
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.Tooltip
import dev.jdtech.tubedroid.desktop.ui.formatDuration
import dev.jdtech.tubedroid.desktop.ui.pictureFrom
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * The player's controls as Jellyfin's: over the video, with the title and channel at the top and
 * the seek bar and buttons at the bottom, on shadows that fade into the picture. They show when the
 * mouse moves or one of the player's keys is used, and fade a while after the last of either,
 * playing or paused, wherever the mouse lies. The mouse's pointer goes with them. Clicking the
 * picture pauses; double-clicking switches full screen. Skip and up next sit at the bottom right on
 * their own, and what a SponsorBlock segment has to say at the bottom left.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PlayerOsd(session: PlayerSession, actions: PlayerActions) {
    val mouse = remember { MouseMoves() }
    var mouseAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var held by remember { mutableStateOf(false) }
    var menus by remember { mutableIntStateOf(0) }
    var shown by remember { mutableStateOf(true) }
    var pointerShown by remember { mutableStateOf(true) }
    // What keeps them however still the mouse is: an open menu, a mouse button held down, as on
    // the seek bar, and an error, which has nothing playing behind it. The loop below reads this
    // as it is now, not as it was when the loop started
    val keep by rememberUpdatedState(menus > 0 || held || session.error != null)

    LaunchedEffect(session) {
        while (true) {
            val now = System.currentTimeMillis()
            // A key shows the controls and leaves the pointer hidden
            pointerShown = keep || now - mouseAt < OSD_HIDE_AFTER_MS
            shown = pointerShown || now - session.keyUsedAt < OSD_HIDE_AFTER_MS
            delay(200)
        }
    }
    // A key shows them at once, not at the loop's next turn
    val keyUsedAt = session.keyUsedAt
    LaunchedEffect(keyUsedAt) { if (keyUsedAt > 0L) shown = true }

    fun mouseUsed() {
        mouseAt = System.currentTimeMillis()
        shown = true
        pointerShown = true
    }

    Box(
        modifier =
            Modifier.fillMaxSize()
                // Barely there, so the clicks on the picture land here rather than on mpv
                .background(Color.Black.copy(alpha = CLICK_CATCHER_ALPHA))
                .onPointerEvent(PointerEventType.Move) { event ->
                    held = event.changes.any { it.pressed }
                    if (mouse.moved(event)) mouseUsed()
                }
                .onPointerEvent(PointerEventType.Press) {
                    held = true
                    mouseUsed()
                }
                .onPointerEvent(PointerEventType.Release) { event ->
                    held = event.changes.any { it.pressed }
                    mouseUsed()
                }
                .onPointerEvent(PointerEventType.Scroll) { event ->
                    mouseUsed()
                    // The wheel sets the volume, unless a list under the mouse scrolled with it
                    val change = event.changes.firstOrNull() ?: return@onPointerEvent
                    val turned = change.scrollDelta.y
                    if (change.isConsumed || turned == 0f) return@onPointerEvent
                    val step = if (turned < 0) WHEEL_VOLUME_STEP else -WHEEL_VOLUME_STEP
                    session.changeVolume((session.volume + step).coerceIn(0.0, 100.0))
                }
                .pointerInput(session) {
                    detectTapGestures(
                        onTap = { session.togglePause() },
                        onDoubleTap = { session.toggleFullscreen() },
                    )
                }
                // Gone over the buttons too, which would show it until they've faded
                .pointerHoverIcon(
                    icon = if (pointerShown) PointerIcon.Default else hiddenPointer,
                    overrideDescendants = !pointerShown,
                )
    ) {
        if (session.loading && session.error == null) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).size(48.dp),
            )
        }
        // Said whether or not the controls show
        OsdNotice(
            session.notice,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 76.dp),
        )
        session.error?.let { error ->
            Text(
                text = error,
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                modifier =
                    Modifier.align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                        .padding(Spacings.medium),
            )
        }

        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            OsdTop(
                session = session,
                actions = actions,
                modifier =
                    Modifier.background(
                            Brush.verticalGradient(
                                listOf(SHADE.copy(alpha = 0.75f), Color.Transparent)
                            )
                        )
                        .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 48.dp),
            )
        }

        Column(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            // Over the controls, and in the corners when those have faded
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier =
                    Modifier.fillMaxWidth()
                        .padding(
                            start = Spacings.default,
                            end = Spacings.default,
                            bottom = Spacings.medium,
                        ),
            ) {
                SegmentNotePill(session.segmentNote)
                Spacer(Modifier.weight(1f))
                OsdExtras(session = session)
            }
            AnimatedVisibility(visible = shown, enter = fadeIn(), exit = fadeOut()) {
                OsdBottom(
                    session = session,
                    onMenu = { open -> menus += if (open) 1 else -1 },
                    modifier =
                        Modifier.background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, SHADE.copy(alpha = 0.85f))
                                )
                            )
                            .padding(start = 20.dp, end = 20.dp, top = 40.dp, bottom = 8.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = session.playlistOpen,
            enter = slideInHorizontally { it },
            exit = slideOutHorizontally { it },
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            PlaylistPanel(
                name = session.playlistName,
                videos = session.playlistVideos,
                currentVideoId = session.item?.id,
                loop = session.loop,
                onPlay = session::playFromPlaylist,
                onLoopChange = session::changeLoop,
                onOpenPage = actions.onOpenPlaylistPage,
                onClose = session::togglePlaylist,
                modifier = Modifier.fillMaxHeight().width(PLAYLIST_PANEL_WIDTH),
            )
        }
    }
}

/**
 * Something the player has to say for a moment, such as that it went to where another device left
 * off: a line on a dark pill.
 */
@Composable
internal fun OsdNotice(text: String?, modifier: Modifier = Modifier) {
    if (text == null) return
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = Color.White,
        modifier =
            modifier
                .clip(RoundedCornerShape(50))
                .background(SHADE.copy(alpha = 0.8f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * What a SponsorBlock segment has to say, small, for the bottom left of the video: white on dark
 * with a thin white line around it, as the phone app's skip button, which is all the phone shows at
 * a segment. Before, mpv wrote it in large letters at the top left of the picture.
 */
@Composable
internal fun SegmentNotePill(note: SegmentNote?, modifier: Modifier = Modifier) {
    if (note == null) return
    val shape = RoundedCornerShape(50)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .clip(shape)
                .background(SHADE.copy(alpha = 0.8f))
                .border(1.dp, Color.White.copy(alpha = 0.55f), shape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        AppIcon(
            name = "ic_skip_forward",
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(text = note.text, style = MaterialTheme.typography.labelMedium, color = Color.White)
    }
}

/**
 * The mini player's controls, over its picture: they show while the mouse moves over it and while
 * it's paused, which is all that says so there. A mouse left lying on it while it plays loses them,
 * and its pointer, after as long as in the whole player. The whole player again at the top left,
 * close at the top right, play and seeking in the middle, and the title over a line for how far it
 * is at the bottom. Clicking the picture pauses; double-clicking opens the whole player.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MiniOsd(session: PlayerSession, actions: PlayerActions) {
    val settings = LocalApp.current.settings
    val mouse = remember { MouseMoves() }
    var inside by remember { mutableStateOf(false) }
    var mouseAt by remember { mutableLongStateOf(0L) }
    var still by remember { mutableStateOf(false) }
    // Only looked at while the mouse is over it
    LaunchedEffect(inside) {
        while (inside) {
            still = System.currentTimeMillis() - mouseAt >= OSD_HIDE_AFTER_MS
            delay(200)
        }
    }

    fun mouseUsed() {
        mouseAt = System.currentTimeMillis()
        still = false
    }
    val error = session.error
    val shown = (inside && !still) || session.paused || error != null
    Box(
        modifier =
            Modifier.fillMaxSize()
                // Barely there, so the clicks on the picture land here rather than on mpv
                .background(Color.Black.copy(alpha = CLICK_CATCHER_ALPHA))
                .onPointerEvent(PointerEventType.Enter) {
                    inside = true
                    mouseUsed()
                }
                .onPointerEvent(PointerEventType.Move) { event ->
                    inside = true
                    if (mouse.moved(event)) mouseUsed()
                }
                .onPointerEvent(PointerEventType.Press) { mouseUsed() }
                .onPointerEvent(PointerEventType.Exit) { inside = false }
                .pointerInput(session) {
                    detectTapGestures(
                        onTap = { session.togglePause() },
                        onDoubleTap = { actions.onFull() },
                    )
                }
                .pointerHoverIcon(
                    icon = if (shown) PointerIcon.Default else hiddenPointer,
                    overrideDescendants = !shown,
                )
    ) {
        if (session.loading && error == null) {
            CircularProgressIndicator(
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).size(32.dp),
            )
        }
        // A segment skipped by itself is said here too, where the title is while the controls
        // show. How to skip one isn't: the keys are the pages' around the mini player
        if (!shown) {
            SegmentNotePill(
                note = session.segmentNote?.takeIf { it.skipped },
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
            )
        }
        AnimatedVisibility(visible = shown, enter = fadeIn(), exit = fadeOut()) {
            Box(modifier = Modifier.fillMaxSize().background(SHADE.copy(alpha = 0.5f))) {
                Row(modifier = Modifier.align(Alignment.TopStart).padding(4.dp)) {
                    OsdButton(
                        icon = "ic_maximize",
                        label = "Open the whole player",
                        onClick = actions.onFull,
                        size = 36.dp,
                    )
                }
                Row(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    OsdButton(
                        icon = "ic_x",
                        label = "Stop and close",
                        onClick = actions.onClose,
                        size = 36.dp,
                    )
                }
                if (error != null) {
                    Text(
                        text = error,
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.Center).padding(Spacings.default),
                    )
                } else if (!session.loading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacings.small),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        OsdButton(
                            icon = "ic_rewind",
                            label = "${settings.seekBackSeconds} seconds back",
                            onClick = session::seekBack,
                            size = 40.dp,
                        )
                        PlayPauseButton(session, size = 46.dp)
                        OsdButton(
                            icon = "ic_fast_forward",
                            label = "${settings.seekForwardSeconds} seconds forward",
                            onClick = session::seekForward,
                            size = 40.dp,
                        )
                    }
                }
                Column(modifier = Modifier.align(Alignment.BottomStart)) {
                    Text(
                        text = session.item?.title.orEmpty(),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    MiniProgress(session)
                }
            }
        }
    }
}

/**
 * The mini player's controls in a row under its picture, for when nothing can go over the picture:
 * the whole player again, seeking and play, the title, and close.
 */
@Composable
internal fun MiniBar(session: PlayerSession, actions: PlayerActions) {
    val settings = LocalApp.current.settings
    Column {
        MiniProgress(session)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            OsdButton(
                icon = "ic_maximize",
                label = "Open the whole player",
                onClick = actions.onFull,
                size = 36.dp,
            )
            OsdButton(
                icon = "ic_rewind",
                label = "${settings.seekBackSeconds} seconds back",
                onClick = session::seekBack,
                size = 36.dp,
            )
            PlayPauseButton(session, size = 36.dp)
            OsdButton(
                icon = "ic_fast_forward",
                label = "${settings.seekForwardSeconds} seconds forward",
                onClick = session::seekForward,
                size = 36.dp,
            )
            Text(
                text = session.error ?: session.item?.title.orEmpty(),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = Spacings.small),
            )
            OsdButton(
                icon = "ic_x",
                label = "Stop and close",
                onClick = actions.onClose,
                size = 36.dp,
            )
        }
    }
}

/** How far the video is, as a thin line across the mini player. */
@Composable
private fun MiniProgress(session: PlayerSession) {
    val share =
        if (session.duration > 0) (session.position / session.duration).coerceIn(0.0, 1.0) else 0.0
    Box(
        modifier = Modifier.fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.25f))
    ) {
        Box(
            modifier =
                Modifier.fillMaxWidth(share.toFloat()).fillMaxHeight().background(barColor(session))
        )
    }
}

/**
 * The top of the controls: back, the title, which opens the page of what plays, and the channel or
 * show under it, smaller and in the accent of what plays. Then the buttons for a JRWI episode's
 * transcript, for going on with the sound alone, for the mini player, and for the playlist when one
 * plays.
 */
@Composable
internal fun OsdTop(session: PlayerSession, actions: PlayerActions, modifier: Modifier = Modifier) {
    CompositionLocalProvider(
        LocalOsdAccent provides osdAccent(session),
        LocalPlayerAccent provides barColor(session),
    ) {
        OsdTopRow(session, actions, modifier)
    }
}

@Composable
private fun OsdTopRow(
    session: PlayerSession,
    actions: PlayerActions,
    modifier: Modifier = Modifier,
) {
    val item = session.item
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth()) {
        OsdButton(icon = "ic_arrow_left", label = "Back", onClick = actions.onClose)
        Spacer(Modifier.width(Spacings.small))
        // The title takes the room the buttons leave, and is clicked on its own words only
        Box(modifier = Modifier.weight(1f)) {
            Column(
                modifier =
                    Modifier.clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = item?.route != null, onClick = actions.onOpenPage)
                        .padding(horizontal = 4.dp)
            ) {
                Text(
                    text = item?.title.orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                item?.subtitle?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = barColor(session),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (item?.transcriptPost != null) {
            OsdButton(
                icon = "ic_transcript",
                label = if (session.transcriptOpen) "Close the transcript" else "Transcript",
                onClick = session::toggleTranscript,
                lit = session.transcriptOpen,
            )
        }
        if (item != null) {
            OsdButton(icon = "ic_headphones", label = "Sound only", onClick = actions.onSoundOnly)
            OsdButton(
                icon = "ic_picture_in_picture",
                label = "Mini player",
                onClick = actions.onMini,
            )
        }
        if (session.hasPlaylist) {
            OsdButton(
                icon = "ic_list_video",
                label = if (session.playlistOpen) "Close the playlist" else "Show the playlist",
                onClick = session::togglePlaylist,
                lit = session.playlistOpen,
            )
        }
    }
}

/**
 * The bottom of the controls, as Jellyfin's: the time, the seek bar with the chapters and the
 * length, then play and seeking in the middle, and subtitles, sound, settings and full screen at
 * the right.
 */
@Composable
internal fun OsdBottom(
    session: PlayerSession,
    onMenu: (open: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    CompositionLocalProvider(
        LocalOsdAccent provides osdAccent(session),
        LocalPlayerAccent provides barColor(session),
    ) {
        OsdBottomRows(session, onMenu, modifier)
    }
}

@Composable
private fun OsdBottomRows(
    session: PlayerSession,
    onMenu: (open: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = LocalApp.current.settings
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TimeText(formatDuration(session.position))
            SeekBar(
                position = session.position,
                duration = session.duration,
                chapters = if (settings.chapterMarks) session.chapters else emptyList(),
                chapterName = session::chapterNameAt,
                onSeek = session::seekTo,
                trickplay = session.item?.trickplay?.takeIf { settings.trickplay },
                modifier = Modifier.weight(1f).padding(horizontal = Spacings.medium),
                accent = barColor(session),
            )
            TimeText(formatDuration(session.duration.coerceAtLeast(0.0)))
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                endsAt(session)?.let {
                    Text(
                        text = "Ends at $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.align(Alignment.Center),
            ) {
                OsdButton(
                    icon = "ic_rewind",
                    label = "${settings.seekBackSeconds} seconds back",
                    onClick = session::seekBack,
                )
                PlayPauseButton(session, size = 50.dp)
                OsdButton(
                    icon = "ic_fast_forward",
                    label = "${settings.seekForwardSeconds} seconds forward",
                    onClick = session::seekForward,
                )
                session.upNext?.let { next ->
                    OsdButton(
                        icon = "ic_skip_forward",
                        label = "Next: $next",
                        onClick = session::playNext,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                if (session.subtitleTracks.isNotEmpty()) {
                    TrackMenu(
                        icon = "ic_closed_caption",
                        label = "Subtitles",
                        options =
                            listOf(
                                MenuOption("Off", session.subtitleId == null) {
                                    session.selectSubtitle(null)
                                }
                            ) +
                                session.subtitleTracks.map { track ->
                                    MenuOption(track.label, track.id == session.subtitleId) {
                                        session.selectSubtitle(track.id)
                                    }
                                },
                        onMenu = onMenu,
                        lit = session.subtitleId != null,
                    )
                }
                if (session.audioTracks.size > 1) {
                    TrackMenu(
                        icon = "ic_headphones",
                        label = "Audio",
                        options =
                            session.audioTracks.map { track ->
                                MenuOption(track.label, track.id == session.audioId) {
                                    session.selectAudio(track.id)
                                }
                            },
                        onMenu = onMenu,
                    )
                }
                SettingsMenu(session = session, onMenu = onMenu)
                OsdButton(
                    icon =
                        when {
                            session.muted || session.volume <= 0 -> "ic_volume_0"
                            session.volume < 50 -> "ic_volume_50"
                            else -> "ic_volume"
                        },
                    label = if (session.muted) "Sound on" else "Mute",
                    onClick = session::toggleMute,
                )
                ThinSlider(
                    value = if (session.muted) 0f else (session.volume / 100).toFloat(),
                    onChange = { session.changeVolume(it * 100.0) },
                    modifier = Modifier.width(96.dp),
                    accent = barColor(session),
                )
                Spacer(Modifier.width(Spacings.small))
                OsdButton(
                    icon = if (session.fullscreen) "ic_minimize" else "ic_maximize",
                    label = if (session.fullscreen) "Leave full screen" else "Full screen",
                    onClick = session::toggleFullscreen,
                )
            }
        }
    }
}

/**
 * What shows at the bottom right whether or not the controls do: skipping a sponsor segment, and
 * the next video as the current one ends, as on Jellyfin.
 */
@Composable
internal fun OsdExtras(session: PlayerSession, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(Spacings.small),
        modifier = modifier,
    ) {
        session.segment?.let { segment ->
            FilledTonalButton(onClick = { session.skip(segment) }) {
                Text("Skip ${PlayerSession.categoryName(segment.category).lowercase()}")
                Spacer(Modifier.width(Spacings.small))
                AppIcon(
                    name = "ic_skip_forward",
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        UpNextCard(session = session, accent = barColor(session))
        WhereToNextCard(session = session, accent = barColor(session))
    }
}

/**
 * At the end of a JRWI episode that a Just Rolled With It is about: "Where to next?", with the
 * Rolled and the next episode, each played with a click, and Cancel. With autoplay on, the one that
 * plays when the time runs out is outlined in [accent] and counts down. Over a video, in the audio
 * player and over the pages above the audio player's bar alike.
 */
@Composable
internal fun WhereToNextCard(session: PlayerSession, accent: Color, modifier: Modifier = Modifier) {
    val choice = session.afterChoice?.takeIf { session.choosing } ?: return
    val seconds = session.choiceSeconds
    val rolledFirst = session.choiceDefaultRolled
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.width(WHERE_TO_NEXT_WIDTH),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Spacings.small),
            modifier = Modifier.padding(Spacings.medium),
        ) {
            Text(
                text = "Where to next?",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            choice.rolled?.let { rolled ->
                ChoiceOption(
                    label =
                        listOfNotNull(
                                if (choice.afterRolled) "Next Just Rolled With It"
                                else "Just Rolled With It",
                                // Its version, said when it plays in the other player
                                (if (session.audio) "Video" else "Audio").takeIf {
                                    rolled.elsewhere
                                },
                                "Watched".takeIf { choice.rolledWatched },
                                seconds?.let { "in $it" }?.takeIf { rolledFirst },
                            )
                            .joinToString(" · "),
                    next = rolled,
                    marked = seconds != null && rolledFirst,
                    accent = accent,
                    onClick = { session.choose(Pick.ROLLED) },
                )
            }
            // Which version the next episode plays in, said when it's the other player's
            val nextAsAudio = choice.next?.let { session.audio != it.elsewhere } == true
            choice.next?.let { next ->
                ChoiceOption(
                    label =
                        listOfNotNull(
                                "Next episode",
                                (if (nextAsAudio) "Audio" else "Video").takeIf { next.elsewhere },
                                seconds?.let { "in $it" }?.takeIf { !rolledFirst },
                            )
                            .joinToString(" · "),
                    next = next,
                    marked = seconds != null && !rolledFirst,
                    accent = accent,
                    onClick = { session.choose(Pick.NEXT) },
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (choice.next != null && choice.otherVersion) {
                    TextButton(onClick = { session.choose(Pick.NEXT_OTHER) }) {
                        Text(
                            if (nextAsAudio) "As video instead" else "As audio instead",
                            color = accent,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = session::cancelChoice) { Text("Cancel", color = accent) }
            }
        }
    }
}

// One of "Where to next?"'s two: its picture, what it is and its title, clicked as a whole
@Composable
private fun ChoiceOption(
    label: String,
    next: UpNext,
    marked: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier.fillMaxWidth()
                .clip(shape)
                .border(
                    if (marked) 2.dp else 1.dp,
                    if (marked) accent
                    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    shape,
                )
                .clickable(onClick = onClick)
                .padding(8.dp),
    ) {
        AsyncImage(
            model = next.picture?.let { pictureFrom(it) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier =
                Modifier.width(96.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(SHADE),
        )
        Column(modifier = Modifier.padding(start = 12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (marked) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = next.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val WHERE_TO_NEXT_WIDTH = 380.dp

/**
 * In something's last seconds, what plays next by itself: its picture, how long until then, Play
 * now and Cancel. Nothing while nothing is about to. Over a video and in the audio player alike.
 */
@Composable
internal fun UpNextCard(session: PlayerSession, accent: Color, modifier: Modifier = Modifier) {
    if (!session.showUpNext) return
    val next = session.upNext.orEmpty()
    val seconds = (session.duration - session.position).toInt().coerceAtLeast(0)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f),
        // Said outright: a colour that's partly see-through has no text colour of its own
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.widthIn(max = 460.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacings.medium),
            modifier = Modifier.padding(Spacings.medium),
        ) {
            session.upNextPicture?.let { picture ->
                AsyncImage(
                    model = pictureFrom(picture),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier.width(144.dp)
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(6.dp))
                            .background(SHADE),
                )
            }
            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = upNextWhen(session, seconds),
                    style = MaterialTheme.typography.labelLarge,
                    color = accent,
                )
                Text(
                    text = next,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp, bottom = Spacings.small),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Spacings.small)) {
                    Button(onClick = session::playNext) { Text("Play now") }
                    TextButton(onClick = session::cancelUpNext) { Text("Cancel") }
                }
            }
        }
    }
}

/**
 * "Up next in 5 s", with ", in the audio player" or ", in the video player" when what's next plays
 * in the other player.
 */
internal fun upNextWhen(session: PlayerSession, seconds: Int): String {
    val where =
        if (!session.upNextElsewhere) ""
        else if (session.audio) ", in the video player" else ", in the audio player"
    return "Up next in $seconds s$where"
}

/**
 * What the bars are drawn in: the archiver's purple for a JRWI episode, as in the phone app, and
 * the app's accent for anything else.
 */
@Composable
private fun barColor(session: PlayerSession): Color =
    if (session.item?.jrwi != null) JrwiPurple.Accent else MaterialTheme.colorScheme.primary

/**
 * The colour of the controls' buttons when Settings asks for the accent: the app's, or the
 * archive's purple for a JRWI episode. Null leaves them white.
 */
internal val LocalOsdAccent = compositionLocalOf<Color?> { null }

@Composable
private fun osdAccent(session: PlayerSession): Color? =
    if (LocalApp.current.settings.accentControls) barColor(session) else null

/**
 * The accent of what plays, for what the controls draw in an accent whatever Settings asks of the
 * buttons: a button that's on, and the tick at a menu's choice. Null outside the controls.
 */
private val LocalPlayerAccent = compositionLocalOf<Color?> { null }

@Composable
private fun playerAccent(): Color = LocalPlayerAccent.current ?: MaterialTheme.colorScheme.primary

/** The settings menu's pages: the list of settings, or the choices of one of them. */
internal enum class SettingsPage {
    MAIN,
    SPEED,
    QUALITY,
    SLEEP,
    CHAPTERS,
}

/**
 * The player's settings, behind the cogwheel: the speed, the streaming quality for Jellyfin, a
 * sleep timer and the chapters, each opening its choices in the menu's place, then autoplay,
 * looping the video, zooming the picture to fill the window, and mpv's playback info.
 */
@Composable
private fun SettingsMenu(session: PlayerSession, onMenu: (open: Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(SettingsPage.MAIN) }
    fun setOpen(value: Boolean) {
        if (value != open) onMenu(value)
        if (value) page = SettingsPage.MAIN
        open = value
    }
    Box {
        OsdButton(icon = "ic_settings", label = "Settings", onClick = { setOpen(true) })
        DropdownMenu(expanded = open, onDismissRequest = { setOpen(false) }) {
            PlayerSettings(
                session = session,
                page = page,
                onPage = { page = it },
                onClose = { setOpen(false) },
            )
        }
    }
}

/** What the settings menu holds, on its [page]. */
@Composable
internal fun PlayerSettings(
    session: PlayerSession,
    page: SettingsPage,
    onPage: (SettingsPage) -> Unit,
    onClose: () -> Unit,
) {
    val settings = LocalApp.current.settings
    when (page) {
        SettingsPage.MAIN -> {
            SettingRow("Speed", speedLabel(session.speed)) { onPage(SettingsPage.SPEED) }
            if (session.canChooseQuality) {
                SettingRow("Quality", StreamQuality.fromKey(settings.streamQuality).label) {
                    onPage(SettingsPage.QUALITY)
                }
            }
            SettingRow("Sleep timer", sleepLabel(session.sleep)) { onPage(SettingsPage.SLEEP) }
            if (session.chapters.size > 1) {
                SettingRow("Chapters", "${session.chapters.size}") { onPage(SettingsPage.CHAPTERS) }
            }
            HorizontalDivider()
            ChoiceRow("Autoplay", settings.autoplay) { settings.autoplay = !settings.autoplay }
            ChoiceRow("Loop this video", session.loopVideo) {
                session.changeLoopVideo(!session.loopVideo)
            }
            ChoiceRow("Zoom to fill", session.fills) { session.toggleFill() }
            ChoiceRow("Playback info", session.statsShown) {
                session.toggleStats()
                onClose()
            }
        }
        SettingsPage.SPEED -> {
            BackRow("Speed") { onPage(SettingsPage.MAIN) }
            PlayerSession.SPEEDS.forEach { speed ->
                ChoiceRow(speedLabel(speed), abs(speed - session.speed) < 0.01) {
                    session.changeSpeed(speed)
                    onClose()
                }
            }
        }
        SettingsPage.QUALITY -> {
            BackRow("Quality") { onPage(SettingsPage.MAIN) }
            StreamQuality.entries.forEach { quality ->
                ChoiceRow(quality.label, settings.streamQuality == quality.key) {
                    session.changeQuality(quality)
                    onClose()
                }
            }
        }
        SettingsPage.SLEEP -> {
            BackRow("Sleep timer") { onPage(SettingsPage.MAIN) }
            ChoiceRow("Off", session.sleep == null) {
                session.cancelSleep()
                onClose()
            }
            SLEEP_MINUTES.forEach { minutes ->
                ChoiceRow("$minutes minutes", false) {
                    session.sleepIn(minutes)
                    onClose()
                }
            }
            ChoiceRow("The end of the video", session.sleep?.atEnd == true) {
                session.sleepAtEnd()
                onClose()
            }
        }
        SettingsPage.CHAPTERS -> {
            BackRow("Chapters") { onPage(SettingsPage.MAIN) }
            session.chapters.forEachIndexed { index, start ->
                val title = session.chapterTitles.getOrNull(index).orEmpty()
                val next = session.chapters.getOrNull(index + 1) ?: Double.MAX_VALUE
                ChoiceRow(
                    text = "${formatDuration(start)}  $title",
                    selected = session.position >= start && session.position < next,
                ) {
                    session.seekTo(start)
                    onClose()
                }
            }
        }
    }
}

/** How a sleep timer stands, for the menu: off, the minutes left, or the end of the video. */
private fun sleepLabel(sleep: PlayerSession.Sleep?): String {
    val endsAt = sleep?.endsAt
    return when {
        sleep == null -> "Off"
        endsAt == null -> "The end"
        else -> {
            val minutes = ceil((endsAt - System.currentTimeMillis()) / 60_000.0).toInt()
            "${minutes.coerceAtLeast(1)} min"
        }
    }
}

/** A setting in the menu, with what it's set to, which opens its choices. */
@Composable
private fun SettingRow(title: String, value: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = title, modifier = Modifier.widthIn(min = 104.dp))
                Spacer(Modifier.width(Spacings.medium))
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        // Kept free, so the names line up with the ticked rows under them
        leadingIcon = { Box(Modifier.size(18.dp)) },
        trailingIcon = {
            AppIcon(
                name = "ic_chevron_right",
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
        onClick = onClick,
    )
}

/** The top of a setting's choices: its name, which goes back to the list of settings. */
@Composable
private fun BackRow(title: String, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text = title, fontWeight = FontWeight.SemiBold) },
        leadingIcon = {
            AppIcon(
                name = "ic_chevron_left",
                contentDescription = "Back",
                modifier = Modifier.size(18.dp),
            )
        },
        onClick = onClick,
    )
    HorizontalDivider()
}

/** One choice, or a setting that's on or off, ticked when it's the one in use. */
@Composable
private fun ChoiceRow(text: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text = text, fontWeight = if (selected) FontWeight.SemiBold else null) },
        leadingIcon = {
            Box(Modifier.size(18.dp)) {
                if (selected) {
                    AppIcon(
                        name = "ic_check",
                        contentDescription = null,
                        tint = playerAccent(),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        },
        onClick = onClick,
    )
}

// As the phone app's video player offers
private val SLEEP_MINUTES = listOf(10, 15, 30, 45, 60, 90)

/** How much of the volume one notch of the mouse wheel is. */
private const val WHEEL_VOLUME_STEP = 5.0

/** A button of the controls: a white icon on the dark, which names itself on hover. */
@Composable
internal fun OsdButton(
    icon: String,
    label: String,
    onClick: () -> Unit,
    size: Dp = 44.dp,
    lit: Boolean = false,
) {
    Tooltip(label) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(size).clip(CircleShape).clickable(onClick = onClick),
        ) {
            // White with the one that's on in the accent, or the other way round
            val accent = LocalOsdAccent.current
            AppIcon(
                name = icon,
                contentDescription = label,
                tint =
                    when {
                        accent == null -> if (lit) playerAccent() else Color.White
                        lit -> Color.White
                        else -> accent
                    },
                modifier = Modifier.size(size * 0.5f),
            )
        }
    }
}

/**
 * Play and pause as a see-through circle that pops on each change: it shrinks to 82% and springs
 * back over 260 ms, as on the phone.
 */
@Composable
internal fun PlayPauseButton(session: PlayerSession, size: Dp) {
    val scale = remember { Animatable(1f) }
    var seen by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(session.paused) {
        if (seen != null && seen != session.paused) {
            scale.animateTo(
                1f,
                keyframes {
                    durationMillis = 260
                    0.82f at 80 using FastOutSlowInEasing
                    1.04f at 190 using FastOutSlowInEasing
                },
            )
        }
        seen = session.paused
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier.graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                }
                .size(size)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.16f))
                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape),
    ) {
        OsdButton(
            icon = if (session.paused) "ic_play" else "ic_pause",
            label = if (session.paused) "Play" else "Pause",
            onClick = session::togglePause,
            size = size,
        )
    }
}

/** One choice of a menu of the controls, ticked when it's the current one. */
internal data class MenuOption(
    val label: String,
    val selected: Boolean,
    val divided: Boolean = false,
    val onClick: () -> Unit,
)

/** A button of the controls that opens a menu, such as the subtitles to choose from. */
@Composable
private fun TrackMenu(
    icon: String,
    label: String,
    options: List<MenuOption>,
    onMenu: (open: Boolean) -> Unit,
    lit: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    fun setOpen(value: Boolean) {
        if (value != open) onMenu(value)
        open = value
    }
    Box {
        OsdButton(icon = icon, label = label, onClick = { setOpen(true) }, lit = lit)
        DropdownMenu(expanded = open, onDismissRequest = { setOpen(false) }) {
            options.forEach { option ->
                if (option.divided) HorizontalDivider()
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option.label,
                            fontWeight = if (option.selected) FontWeight.SemiBold else null,
                        )
                    },
                    leadingIcon = {
                        Box(Modifier.size(18.dp)) {
                            if (option.selected) {
                                AppIcon(
                                    name = "ic_check",
                                    contentDescription = null,
                                    tint = playerAccent(),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                    onClick = {
                        setOpen(false)
                        option.onClick()
                    },
                )
            }
        }
    }
}

/**
 * The seek bar, thin as Jellyfin's: what's been played in the accent, a tick at each chapter, and
 * above it the time under the mouse, with the name of the chapter that moment is in and Jellyfin's
 * preview picture of it when there are any. They show while the mouse is over the bar and while
 * it's dragged. Clicking or dragging seeks.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SeekBar(
    position: Double,
    duration: Double,
    chapters: List<Double>,
    onSeek: (Double) -> Unit,
    modifier: Modifier = Modifier,
    trickplay: Trickplay? = null,
    /** The name of the chapter a moment is in, or null when it's in none with a name. */
    chapterName: (seconds: Double) -> String? = { null },
    /** What's been played is drawn in this, or in the theme's accent when it isn't given. */
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    var hoverX by remember { mutableStateOf<Float?>(null) }
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val length = duration.coerceAtLeast(0.0)
    BoxWithConstraints(
        modifier =
            modifier
                .height(28.dp)
                .hoverable(hover)
                .pointerHoverIcon(PointerIcon.Hand)
                // Coming onto the bar counts too, as a mouse can stop right there
                .onPointerEvent(PointerEventType.Enter) { event ->
                    hoverX = event.changes.firstOrNull()?.position?.x
                }
                .onPointerEvent(PointerEventType.Move) { event ->
                    hoverX = event.changes.firstOrNull()?.position?.x
                }
                .onPointerEvent(PointerEventType.Exit) { hoverX = null }
                .pointerInput(length) {
                    detectTapGestures { offset ->
                        if (length > 0) onSeek(length * (offset.x / size.width).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(length) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragging = (offset.x / size.width).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            dragging?.let { if (length > 0) onSeek(length * it) }
                            dragging = null
                        },
                        onDragCancel = { dragging = null },
                    ) { change, _ ->
                        dragging = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                }
    ) {
        val fraction =
            dragging ?: if (length > 0) (position / length).toFloat().coerceIn(0f, 1f) else 0f
        val thick = hovered || dragging != null
        Canvas(modifier = Modifier.fillMaxSize()) {
            val barHeight = if (thick) 6.dp.toPx() else 4.dp.toPx()
            val top = (size.height - barHeight) / 2
            val radius = CornerRadius(barHeight / 2)
            drawRoundRect(
                color = Color.White.copy(alpha = 0.3f),
                topLeft = Offset(0f, top),
                size = Size(size.width, barHeight),
                cornerRadius = radius,
            )
            drawRoundRect(
                color = accent,
                topLeft = Offset(0f, top),
                size = Size(size.width * fraction, barHeight),
                cornerRadius = radius,
            )
            if (length > 0) {
                chapters
                    .filter { it > 0 && it < length }
                    .forEach { start ->
                        val x = size.width * (start / length).toFloat()
                        drawRect(
                            color = Color.Black.copy(alpha = 0.7f),
                            topLeft = Offset(x - 1.dp.toPx(), top),
                            size = Size(2.dp.toPx(), barHeight),
                        )
                    }
            }
            if (thick) {
                drawCircle(
                    color = accent,
                    radius = 8.dp.toPx(),
                    center = Offset(size.width * fraction, size.height / 2),
                )
            }
        }
        val pointed = dragging?.let { it * constraints.maxWidth } ?: hoverX
        if (pointed != null && length > 0) {
            val seconds = length * (pointed / constraints.maxWidth).coerceIn(0f, 1f)
            val chapter = chapterName(seconds)
            val barWidth = constraints.maxWidth
            val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
            // Stacked up from the bar: the time, the chapter's name, the picture. Each is centred
            // over the mouse and kept within the bar's ends
            Layout(
                content = {
                    SeekNote(formatDuration(seconds), MaterialTheme.typography.labelMedium)
                    if (chapter != null) SeekNote(chapter, MaterialTheme.typography.labelLarge)
                    if (trickplay != null) TrickplayPicture(trickplay, seconds)
                }
            ) { measurables, _ ->
                val notes = measurables.map { it.measure(Constraints()) }
                layout(0, 0) {
                    var bottom = -gap
                    notes.forEach { note ->
                        val left =
                            (pointed - note.width / 2f)
                                .roundToInt()
                                .coerceIn(0, (barWidth - note.width).coerceAtLeast(0))
                        note.place(left, bottom - note.height)
                        bottom -= note.height + gap
                    }
                }
            }
        }
    }
}

/** A line over the seek bar about the moment pointed at: its time, or its chapter's name. */
@Composable
private fun SeekNote(text: String, style: TextStyle) {
    Text(
        text = text,
        style = style,
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            Modifier.widthIn(max = 280.dp)
                .background(SHADE.copy(alpha = 0.9f), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * Jellyfin's preview picture of the moment [seconds] in. Each tile holds a grid of pictures, so the
 * tile is drawn at the size that puts the right one in view and cut down to it.
 */
@Composable
private fun TrickplayPicture(trickplay: Trickplay, seconds: Double) {
    val number = ((seconds * 1000) / trickplay.intervalMs).toInt().coerceIn(0, trickplay.count - 1)
    val perTile = (trickplay.columns * trickplay.rows).coerceAtLeast(1)
    val cell = number % perTile
    val column = cell % trickplay.columns.coerceAtLeast(1)
    val row = cell / trickplay.columns.coerceAtLeast(1)
    val width = TRICKPLAY_WIDTH
    val height = width * trickplay.height / trickplay.width.coerceAtLeast(1)
    Box(modifier = Modifier.size(width, height).clip(RoundedCornerShape(6.dp)).background(SHADE)) {
        AsyncImage(
            model = trickplay.tileUrl(number / perTile),
            contentDescription = null,
            // The last tile can have fewer rows, so it's sized by its width alone
            contentScale = ContentScale.FillWidth,
            alignment = Alignment.TopStart,
            modifier =
                Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                    .offset(x = -width * column, y = -height * row)
                    .requiredSize(width * trickplay.columns, height * trickplay.rows),
        )
    }
}

/** How wide the seek bar's preview pictures are shown. */
private val TRICKPLAY_WIDTH = 200.dp

/** A thin bar to set a level with, such as the volume. */
@Composable
internal fun ThinSlider(
    value: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
) {
    Box(
        modifier =
            modifier
                .height(28.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        onChange((offset.x / size.width).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        onChange((change.position.x / size.width).coerceIn(0f, 1f))
                    }
                }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val barHeight = 4.dp.toPx()
            val top = (size.height - barHeight) / 2
            val radius = CornerRadius(barHeight / 2)
            drawRoundRect(
                color = Color.White.copy(alpha = 0.3f),
                topLeft = Offset(0f, top),
                size = Size(size.width, barHeight),
                cornerRadius = radius,
            )
            drawRoundRect(
                color = accent,
                topLeft = Offset(0f, top),
                size = Size(size.width * value.coerceIn(0f, 1f), barHeight),
                cornerRadius = radius,
            )
            drawCircle(
                color = Color.White,
                radius = 6.dp.toPx(),
                center = Offset(size.width * value.coerceIn(0f, 1f), size.height / 2),
            )
        }
    }
}

@Composable
private fun TimeText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = Color.White,
        modifier = Modifier.widthIn(min = 44.dp),
    )
}

/** When the video ends if it plays on from here at its speed, such as 22:45, as Jellyfin shows. */
private fun endsAt(session: PlayerSession): String? {
    val left = session.duration - session.position
    if (session.duration <= 0 || left <= 0) return null
    val seconds = (left / session.speed.coerceAtLeast(0.1)).toLong()
    return LocalTime.now().plusSeconds(seconds).format(DateTimeFormatter.ofPattern("HH:mm"))
}

internal fun speedLabel(speed: Double): String = "${speed.toString().removeSuffix(".0")}x"

/** The shade under the controls. */
private val SHADE = Color(0xFF000000)

/** Clicks on a see-through window go through it, so the picture is covered this little. */
private const val CLICK_CATCHER_ALPHA = 0.012f

private const val OSD_HIDE_AFTER_MS = 3_000L

/**
 * Tells a move of the mouse from what only looks like one. Compose can say "moved" again when what
 * lies under a still mouse is laid out anew, which the time beside the seek bar is every second,
 * and a mouse on a desk trembles. A move counts from [MOUSE_MOVED_PX] on.
 */
private class MouseMoves {
    private var from = Offset.Unspecified

    fun moved(event: PointerEvent): Boolean {
        val at = event.changes.firstOrNull()?.position ?: return false
        if (from.isSpecified && (at - from).getDistance() < MOUSE_MOVED_PX) return false
        from = at
        return true
    }
}

private const val MOUSE_MOVED_PX = 4f

/** No pointer, for while the controls are hidden over a playing video. */
private val hiddenPointer: PointerIcon by lazy {
    try {
        PointerIcon(
            Toolkit.getDefaultToolkit()
                .createCustomCursor(
                    BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB),
                    Point(0, 0),
                    "none",
                )
        )
    } catch (e: Exception) {
        PointerIcon.Default
    }
}
