package dev.jdtech.tubedroid.desktop.coordinator

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jdtech.jellyfin.coordinator.CoordinatorEvent
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.tubedroid.desktop.AppSettings
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Videos seen across devices, kept by the coordinator (contract v0.12 and v0.13, `seen_videos` and
 * `seen_unmark`): a video counts as seen once its page has been opened in an app, on any device,
 * and the Channels page shows each channel's unseen videos.
 *
 * Marks go through a queue kept in the settings, so one that can't be sent (the coordinator down or
 * not set up) goes the next time; for a video marked both ways, the last mark is what's sent.
 * Without the coordinator there are no counts: the user asked for the coordinator's version.
 */
class SeenVideos(private val coordinator: Coordinator, private val settings: AppSettings) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sending = Mutex()
    private var started = false

    /** Each channel's unseen videos, by channel ID; empty without the coordinator's counts. */
    var unseen by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    /** Whether the coordinator keeps seen videos, so Channels shows the counts. */
    var counted by mutableStateOf(false)
        private set

    /** Whether a video can be marked unseen again. */
    var canUnmark by mutableStateOf(false)
        private set

    fun start(events: Flow<CoordinatorEvent>) {
        if (started) return
        started = true
        scope.launch { events.collect { take(it) } }
        scope.launch {
            delay(START_AFTER_MS)
            // Only what's queued goes; the counts are read when Channels opens
            while (true) {
                if (queued().isNotEmpty()) send()
                delay(AGAIN_MS)
            }
        }
    }

    /** The video's page opened: it's seen, on every device. */
    fun markSeen(youtubeId: String) = mark(youtubeId, seen = true)

    /** Marked unseen on its page: it counts as unseen until its page is opened anew. */
    fun markUnseen(youtubeId: String) = mark(youtubeId, seen = false)

    private fun mark(youtubeId: String, seen: Boolean) {
        if (!isYoutubeId(youtubeId)) return
        val queue = queued().toMutableMap()
        queue[youtubeId] = seen
        keep(queue)
        scope.launch {
            // The counts are read again only when a mark changed one: opening a video that was
            // seen already changes nothing, and other devices' marks come as events
            if (send()) refresh()
        }
    }

    /** Reads every channel's unseen videos from the coordinator, in one request. */
    fun refresh() {
        scope.launch {
            try {
                if (!coordinator.isConfigured || !coordinator.has(CoordinatorFeature.SEEN_VIDEOS)) {
                    counted = false
                    canUnmark = false
                    return@launch
                }
                canUnmark = coordinator.has(CoordinatorFeature.SEEN_UNMARK)
                val read = withContext(Dispatchers.IO) { coordinator.api.getSeenChannels() }
                unseen = read.channels.associate { it.channelId to it.unseen }
                counted = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The last counts stay until the coordinator answers again
            }
        }
    }

    /**
     * Sends what's queued, each way at once; what doesn't go stays for the next time. Returns
     * whether any count changed.
     */
    private suspend fun send(): Boolean {
        sending.withLock {
            val queue = queued().filterKeys(::isYoutubeId)
            if (queue.isEmpty() || !coordinator.isConfigured) return false
            try {
                if (!coordinator.has(CoordinatorFeature.SEEN_VIDEOS)) return false
                val seen = queue.filterValues { it }.keys
                val unseen = queue.filterValues { !it }.keys
                var changed = 0
                if (seen.isNotEmpty()) {
                    changed += withContext(Dispatchers.IO) { coordinator.api.markSeen(seen) }
                }
                if (unseen.isNotEmpty() && coordinator.has(CoordinatorFeature.SEEN_UNMARK)) {
                    changed += withContext(Dispatchers.IO) { coordinator.api.markUnseen(unseen) }
                }
                // Marks made while these were on their way stay queued
                val now = queued().toMutableMap()
                queue.forEach { (id, mark) -> if (now[id] == mark) now.remove(id) }
                if (!coordinator.has(CoordinatorFeature.SEEN_UNMARK)) {
                    // A coordinator without unmarking can't take them; they'd wait for ever
                    unseen.forEach { now.remove(it) }
                }
                keep(now.filterKeys(::isYoutubeId))
                return changed > 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                System.err.println("Couldn't tell the coordinator which videos were seen: $e")
                return false
            }
        }
    }

    /** Another device opened videos, or the coordinator counted again: the channels' new counts. */
    private fun take(event: CoordinatorEvent) {
        val change = event.seenChange ?: return
        if (change.channels.isEmpty()) return
        val counts = unseen.toMutableMap()
        change.channels.forEach { channel ->
            if (channel.unseen > 0) counts[channel.channelId] = channel.unseen
            else counts.remove(channel.channelId)
        }
        unseen = counts
    }

    private fun queued(): Map<String, Boolean> =
        runCatching {
            settings.seenQueue
                ?.let { Json.parseToJsonElement(it).jsonObject }
                ?.mapValues { it.value.jsonPrimitive.boolean }
        }
            .getOrNull() ?: emptyMap()

    private fun keep(queue: Map<String, Boolean>) {
        settings.seenQueue =
            if (queue.isEmpty()) null
            else JsonObject(queue.mapValues { JsonPrimitive(it.value) }).toString()
    }

    companion object {
        private const val START_AFTER_MS = 8_000L
        private const val AGAIN_MS = 5 * 60_000L

        /** "12", or "99+" above 99. */
        fun badge(count: Int): String = if (count > 99) "99+" else count.toString()
    }
}

private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")

/**
 * Whether [id] is a YouTube video ID as TubeArchivist keeps them: 11 letters, digits, `-` and `_`.
 * An ID that comes from another server is checked before it goes into a request's address or a
 * file's name.
 */
fun isYoutubeId(id: String?): Boolean = id != null && YOUTUBE_ID.matches(id)
