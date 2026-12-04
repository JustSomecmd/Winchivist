package dev.jdtech.tubedroid.desktop.coordinator

import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorProgress
import dev.jdtech.jellyfin.coordinator.CoordinatorProgressWrite
import java.io.File
import java.io.IOException
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The coordinator's side of progress (contract v0.4 to v0.6), for TubeArchivist's videos and
 * Jellyfin's items. JRWI episodes keep saving to the archive, as before.
 * - **Saves:** each place the players save goes to the coordinator too while its ping lists
 *   `progress`, with the player's own ID, so it knows which device and which tab saved what. One
 *   that can't be sent waits on this PC with the time it was made, and goes when the coordinator
 *   can be reached.
 * - **Who writes:** until the coordinator's `progress_writes` is `on`, Winchivist goes on writing
 *   places and watched marks to TubeArchivist and Jellyfin itself, and copying JRWI places to them,
 *   and reports each of those writes for the coordinator's comparison while it lists
 *   `progress_compare`. At `on`, it leaves them to the coordinator.
 * - **Another device's place:** the stream's saves are kept, so a player coming back can tell that
 *   another device or tab saved a newer place.
 */
class ProgressSync(
    private val coordinator: Coordinator,
    private val live: LiveUpdates?,
    private val folder: File,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    // The newest save the stream told of for each video or item, from any player
    private val seen = ConcurrentHashMap<String, CoordinatorProgress>()

    // Writes made to TubeArchivist and Jellyfin, waiting to be reported
    private val writes = mutableListOf<CoordinatorProgressWrite>()

    // Saves that couldn't be sent, the newest for each video or item, kept in held-progress.json
    private val heldLock = Mutex()
    private var held: MutableMap<String, HeldSave>? = null
    private var started = false

    /** A new player's ID, made each time a player opens, as the coordinator's saves name them. */
    fun newPlayer(): String = UUID.randomUUID().toString()

    /** Keeps the stream's saves and sends what waits now and then. Once, as the app starts. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            live?.coordinatorProgress?.collect { progress ->
                key(progress.youtubeId, progress.jellyfinId)?.let { seen[it] = progress }
            }
        }
        scope.launch {
            while (true) {
                delay(SEND_EVERY_MS)
                runCatching { sendWaiting() }
            }
        }
    }

    /** Whether the coordinator keeps places, so the players send theirs. */
    suspend fun keeps(): Boolean = ask { coordinator.has(CoordinatorFeature.PROGRESS) } == true

    /**
     * Whether the coordinator writes places to TubeArchivist and Jellyfin itself (`on`), so
     * Winchivist doesn't. [fresh] asks its ping again, as each player does when it opens; the
     * stream changes the answer by itself when the setting changes.
     */
    suspend fun coordinatorWrites(fresh: Boolean = false): Boolean =
        ask { coordinator.api.writesProgress(fresh) } == true

    /**
     * Sends a place in a TubeArchivist video ([youtubeId]) or a Jellyfin item ([jellyfinId]), and
     * gives back what the coordinator keeps after it, or null when it doesn't keep places or can't
     * be reached. [finished] true or false sets the watched mark; null leaves it to the
     * coordinator's rule.
     */
    suspend fun save(
        youtubeId: String? = null,
        jellyfinId: UUID? = null,
        position: Double,
        duration: Double? = null,
        player: String? = null,
        finished: Boolean? = null,
    ): CoordinatorProgress? {
        if (!keeps()) return null
        val jellyfin = jellyfinId?.let { Links.jellyfinId(it) }
        val save =
            HeldSave(
                youtubeId = youtubeId,
                jellyfinId = jellyfin.takeIf { youtubeId == null },
                position = position,
                duration = duration,
                player = player,
                finished = finished,
                updatedAt = OffsetDateTime.now().toString(),
            )
        return try {
            send(save, now = true).also { scope.launch { runCatching { sendHeld() } } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // Waits on this PC, with the time it was made, so an older save changes nothing
            hold(save)
            null
        } catch (e: Exception) {
            System.err.println("The coordinator didn't take a place: $e")
            null
        }
    }

    /**
     * Notes a write Winchivist made itself to [target] (a `CoordinatorWriteTarget`), for the
     * coordinator's comparison. [played] is what was playing when it isn't [id].
     */
    fun wrote(
        target: String,
        id: String,
        position: Double?,
        watched: Boolean?,
        player: String?,
        played: String? = null,
        error: Throwable? = null,
    ) {
        if (!coordinator.isConfigured) return
        val write =
            CoordinatorProgressWrite(
                target = target,
                id = id,
                at = OffsetDateTime.now().toString(),
                position = position,
                watched = watched,
                player = player,
                played = played,
                ok = error == null,
                error = error?.let { it.message ?: it.javaClass.simpleName },
            )
        val full =
            synchronized(writes) {
                writes += write
                // A coordinator out of reach for long keeps the newest
                if (writes.size > MAX_WRITES) writes.subList(0, writes.size - MAX_WRITES).clear()
                writes.size >= SEND_AT
            }
        if (full) scope.launch { runCatching { sendWrites() } }
    }

    /** Sends what waits: places saved while the coordinator was away, and the writes to report. */
    suspend fun sendWaiting() {
        sendHeld()
        sendWrites()
    }

    /**
     * A place another device or tab saved since this player's own save, for [youtubeId] or
     * [jellyfinId], or null. [mine] is when this player's last save was kept, as the coordinator
     * gave it; nothing's newer before this player saved. From the stream while it's held, else
     * asked.
     */
    suspend fun newer(
        youtubeId: String?,
        jellyfinId: UUID?,
        player: String,
        mine: String?,
    ): CoordinatorProgress? {
        if (mine == null || !keeps()) return null
        val key = key(youtubeId, jellyfinId?.let { Links.jellyfinId(it) }) ?: return null
        val known =
            if (live?.coordinatorLive?.value == true) {
                seen[key]
            } else {
                ask {
                    coordinator.api
                        .getProgress(
                            youtubeIds = listOfNotNull(youtubeId),
                            jellyfinIds =
                                listOfNotNull(
                                    jellyfinId
                                        ?.takeIf { youtubeId == null }
                                        ?.let { Links.jellyfinId(it) }
                                ),
                        )
                        .firstOrNull()
                }
            } ?: return null
        if (known.player == player || known.position == null) return null
        val at = known.updatedAt ?: return null
        return known.takeIf { later(at, mine) }
    }

    /** TubeArchivist's videos started and not finished, by when they were played last. */
    suspend fun lastPlayed(): Map<String, Long>? {
        if (!keeps()) return null
        val items = ask { coordinator.api.getContinue(CONTINUE_LIMIT) } ?: return null
        return items
            .mapNotNull { item ->
                val id = item.youtubeId ?: return@mapNotNull null
                val at = item.updatedAt?.let { parse(it) } ?: return@mapNotNull null
                id to at.toInstant().toEpochMilli()
            }
            .toMap()
    }

    private suspend fun send(save: HeldSave, now: Boolean): CoordinatorProgress =
        coordinator.api.saveProgress(
            youtubeId = save.youtubeId,
            jellyfinId = save.jellyfinId,
            position = save.position,
            duration = save.duration,
            player = save.player,
            // A save sent as it's made goes by the coordinator's clock
            updatedAt = save.updatedAt.takeUnless { now },
            finished = save.finished,
        )

    private suspend fun hold(save: HeldSave) {
        val key = key(save.youtubeId, save.jellyfinId) ?: return
        heldLock.withLock {
            val all = loadHeld()
            all[key] = save
            writeHeld(all)
        }
    }

    private suspend fun sendHeld() {
        heldLock.withLock {
            val all = loadHeld()
            if (all.isEmpty() || !keeps()) return
            for ((key, save) in all.toMap()) {
                try {
                    send(save, now = false)
                    all.remove(key)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    break
                } catch (e: Exception) {
                    // It won't be taken however often it's sent
                    all.remove(key)
                }
            }
            writeHeld(all)
        }
    }

    private suspend fun sendWrites() {
        val batch = synchronized(writes) { writes.toList() }
        if (batch.isEmpty()) return
        // Reported only while the coordinator compares, and not once it writes itself
        val compares =
            ask { coordinator.has(CoordinatorFeature.PROGRESS_COMPARE) } == true &&
                !coordinatorWrites()
        if (compares) {
            try {
                coordinator.api.reportWrites(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                return
            } catch (e: Exception) {
                System.err.println("The coordinator didn't take the writes: $e")
            }
        }
        synchronized(writes) { writes.removeAll(batch.toSet()) }
    }

    private fun loadHeld(): MutableMap<String, HeldSave> =
        held
            ?: runCatching {
                json.decodeFromString(HELD, file().readText()).toMutableMap()
            }
                .getOrElse { mutableMapOf() }
                .also { held = it }

    private fun writeHeld(all: Map<String, HeldSave>) {
        val file = file()
        runCatching {
            if (all.isEmpty()) {
                file.delete()
            } else {
                file.parentFile?.mkdirs()
                val fresh = File(file.parentFile, file.name + ".new")
                fresh.writeText(json.encodeToString(HELD, all))
                if (!fresh.renameTo(file)) {
                    file.delete()
                    fresh.renameTo(file)
                }
            }
        }
    }

    private fun file() = File(folder, HELD_FILE)

    private suspend fun <T> ask(block: suspend () -> T): T? {
        if (!coordinator.isConfigured) return null
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    @Serializable
    internal data class HeldSave(
        val youtubeId: String? = null,
        val jellyfinId: String? = null,
        val position: Double,
        val duration: Double? = null,
        val player: String? = null,
        val finished: Boolean? = null,
        val updatedAt: String,
    )

    companion object {
        private const val HELD_FILE = "coordinator-held.json"
        private val HELD = MapSerializer(String.serializer(), HeldSave.serializer())
        private const val SEND_EVERY_MS = 60_000L
        private const val SEND_AT = 50
        private const val MAX_WRITES = 5_000
        private const val CONTINUE_LIMIT = 50

        // A Jellyfin item that's TubeArchivist's copy counts as its video, by its YouTube ID
        internal fun key(youtubeId: String?, jellyfinId: String?): String? =
            youtubeId?.let { "yt:$it" } ?: jellyfinId?.let { "jf:${it.replace("-", "")}" }

        private fun parse(time: String): OffsetDateTime? = runCatching {
            OffsetDateTime.parse(time)
        }
            .getOrNull()

        /** Whether [time] is after [than], both as the coordinator gives them. */
        internal fun later(time: String, than: String): Boolean {
            val a = parse(time) ?: return time > than
            val b = parse(than) ?: return time > than
            return a.isAfter(b)
        }
    }
}
