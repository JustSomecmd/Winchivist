package dev.jdtech.tubedroid.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.jellyfin.jrwi.JrwiEventType
import dev.jdtech.jellyfin.jrwi.JrwiUpdate
import dev.jdtech.jellyfin.tubearchivist.TaPlayer
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.coordinator.LiveUpdates
import dev.jdtech.tubedroid.desktop.coordinator.isYoutubeId
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What a change touches, so the pages that show it read it again. */
enum class Area {
    /** A video's watched mark or place, or videos added or deleted */
    VIDEOS,
    /** What was played last, on any device */
    CONTINUE,
    /** Channels subscribed or not, their sizes, newest downloads and unseen counts */
    CHANNELS,
    /** Playlists, and the videos in them */
    PLAYLISTS,
    /** The archive's places and marks, and its new items */
    JRWI,
}

/**
 * Every change made here or told by the coordinator and the archiver, for the pages: each page
 * reads again what it shows when an area it shows changes, while it shows, or as soon as it shows
 * again ([FollowChanges]). A mark made here, or saved on another device, shows on every card and
 * page at once ([apply]), before TubeArchivist has it, which with the coordinator writing places is
 * a moment later.
 */
class PageChanges {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val counts = Area.entries.associateWith { MutableStateFlow(0L) }
    private val marks = mutableStateMapOf<String, Mark>()
    // Whether each archive item was last told finished, so only a change of it reads pages again
    private val jrwiFinished = ConcurrentHashMap<Long, Boolean>()
    private var started = false

    /**
     * A video's mark and place as last made here or told, newer than TubeArchivist's for a while.
     */
    data class Mark(val watched: Boolean, val position: Double?, val at: Long)

    fun changed(vararg areas: Area) {
        for (area in areas) counts.getValue(area).update { it + 1 }
    }

    /** How many changes the areas have had, which only goes up. */
    fun count(areas: List<Area>): Long = areas.sumOf { counts.getValue(it).value }

    fun counted(areas: List<Area>): Flow<Long> =
        combine(areas.map { counts.getValue(it) }) { it.sum() }

    /** [id] was marked watched or not here: every page shows it at once. */
    fun marked(id: String, watched: Boolean) {
        if (!isYoutubeId(id)) return
        marks[id] = Mark(watched, position = if (watched) null else 0.0, at = now())
        changed(Area.VIDEOS, Area.CONTINUE, Area.PLAYLISTS)
    }

    /** A mark made here didn't go through, so TubeArchivist's own shows again. */
    fun unmarked(id: String) {
        marks.remove(id)
        changed(Area.VIDEOS, Area.CONTINUE, Area.PLAYLISTS)
    }

    /**
     * [id] was played to [seconds], or to its end, here or on another device. Lists are read again
     * only when its mark changes, or the first time it's played, not every few seconds of play.
     */
    fun placed(id: String?, seconds: Double?, finished: Boolean) {
        if (!isYoutubeId(id)) return
        val before = marks[id!!]
        marks[id] = Mark(finished, seconds.takeIf { !finished }, now())
        if (before == null || before.watched != finished) {
            changed(Area.VIDEOS, Area.CONTINUE, Area.PLAYLISTS)
        }
    }

    /** [video] with the mark and place made since TubeArchivist's copy was read, if any. */
    fun apply(video: TaVideo): TaVideo {
        val mark = marks[video.youtubeId] ?: return video
        if (now() - mark.at > KEEP_MS) return video
        val player = video.player ?: TaPlayer()
        val position = if (mark.watched) player.position else mark.position
        val progress =
            if (mark.watched) player.progress
            else
                position?.let { seconds ->
                    if (player.duration > 0) seconds / player.duration * 100 else player.progress
                }
        return video.copy(
            player = player.copy(watched = mark.watched, position = position, progress = progress)
        )
    }

    /** Follows the coordinator's and the archiver's streams. Once, as the app starts. */
    fun start(live: LiveUpdates) {
        if (started) return
        started = true
        scope.launch {
            live.coordinatorEvents.collect { event ->
                when (event.type) {
                    CoordinatorEventType.VIDEO_DOWNLOADED,
                    CoordinatorEventType.VIDEO_REMOVED,
                    CoordinatorEventType.HELD_VIDEO_HANDED_OVER ->
                        changed(Area.VIDEOS, Area.CHANNELS, Area.PLAYLISTS)
                    CoordinatorEventType.CHANNEL_SUBSCRIBED,
                    CoordinatorEventType.CHANNEL_UNSUBSCRIBED,
                    CoordinatorEventType.SEEN_CHANGED -> changed(Area.CHANNELS)
                    CoordinatorEventType.WATCH_LATER_CHANGED -> changed(Area.PLAYLISTS)
                    CoordinatorEventType.PLAYLIST_SESSION_CHANGED -> changed(Area.CONTINUE)
                    else -> Unit
                }
            }
        }
        scope.launch {
            live.coordinatorProgress.collect { saved ->
                placed(saved.youtubeId, saved.position, saved.finished)
            }
        }
        scope.launch {
            live.archiverUpdates.collect { update ->
                when (update) {
                    is JrwiUpdate.Progress -> {
                        val saved = update.saved
                        val before = jrwiFinished.put(saved.itemId, saved.finished)
                        if (before != saved.finished) changed(Area.JRWI)
                    }
                    is JrwiUpdate.Event ->
                        when (update.event.type) {
                            JrwiEventType.NEW_ITEM,
                            JrwiEventType.VIDEO_HANDED_OVER,
                            JrwiEventType.ROLLED_CHANGED -> changed(Area.JRWI)
                            else -> Unit
                        }
                    else -> Unit
                }
            }
        }
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        // After this, TubeArchivist's own copy has long caught up
        const val KEEP_MS = 15 * 60_000L
    }
}

/** What a page last read again for, kept with the page. */
class ChangesSeen(var count: Long)

/**
 * Reads the page's content again with [refresh] whenever one of [areas] changes while it shows, and
 * as it shows again after a change while it was away. Changes close together are taken as one, and
 * a page reads again at most every few seconds.
 */
@Composable
fun FollowChanges(key: String, vararg areas: Area, refresh: suspend () -> Unit) {
    val changes = LocalApp.current.changes
    val list = areas.toList()
    val seen = rememberPageModel("changes-$key") { ChangesSeen(changes.count(list)) }
    LaunchedEffect(Unit) {
        changes.counted(list).conflate().collect { count ->
            if (count == seen.count) return@collect
            delay(SETTLE_MS)
            seen.count = changes.count(list)
            try {
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Shown as it was; the next change reads it again
            }
            delay(GAP_MS)
        }
    }
}

private const val SETTLE_MS = 600L
private const val GAP_MS = 3_000L
