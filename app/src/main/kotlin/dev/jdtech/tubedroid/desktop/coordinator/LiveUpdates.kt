package dev.jdtech.tubedroid.desktop.coordinator

import dev.jdtech.jellyfin.coordinator.CoordinatorApiException
import dev.jdtech.jellyfin.coordinator.CoordinatorEvent
import dev.jdtech.jellyfin.coordinator.CoordinatorProgress
import dev.jdtech.jellyfin.coordinator.CoordinatorUpdate
import dev.jdtech.jellyfin.jrwi.JrwiApiException
import dev.jdtech.jellyfin.jrwi.JrwiStatus
import dev.jdtech.jellyfin.jrwi.JrwiUpdate
import dev.jdtech.tubedroid.desktop.AppGraph
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * What the servers tell by themselves while Winchivist runs, window or tray: the media
 * coordinator's events and the JRWI archiver's events and status, each over one stream for the
 * whole app, however many tabs and pages want them (contract v0.2 and the archiver's v0.34). The
 * pages and the background checks listen here instead of asking the servers on a timer.
 *
 * Each stream is held while its server is set up, picked up where it left off when it drops, and
 * started again with the new address or token when Settings changes them. Without a stream, such as
 * with an older server, nothing comes, the `live` flags stay false, and whoever listens goes on
 * asking as it did before.
 */
class LiveUpdates(private val app: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    private val coordinator =
        MutableSharedFlow<CoordinatorEvent>(
            extraBufferCapacity = BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    private val archiver =
        MutableSharedFlow<JrwiUpdate>(
            extraBufferCapacity = BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    private val progress =
        MutableSharedFlow<CoordinatorProgress>(
            extraBufferCapacity = BUFFER,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    private val coordinatorHeld = MutableStateFlow(false)
    private val archiverHeld = MutableStateFlow(false)
    private val status = MutableStateFlow<JrwiStatus?>(null)

    /** The coordinator's events, in order, each once, as they come. */
    val coordinatorEvents: SharedFlow<CoordinatorEvent> = coordinator.asSharedFlow()

    /**
     * Each save of a place the coordinator keeps, from any device or player, as its stream tells
     * them. Not sent again after a reconnection.
     */
    val coordinatorProgress: SharedFlow<CoordinatorProgress> = progress.asSharedFlow()

    /** Whether the coordinator's stream is held, so its events come as they happen. */
    val coordinatorLive: StateFlow<Boolean> = coordinatorHeld.asStateFlow()

    /** What the archiver's stream brings: its events, its status, and progress saves. */
    val archiverUpdates: SharedFlow<JrwiUpdate> = archiver.asSharedFlow()

    /** Whether the archiver's stream is held, so its status comes without asking. */
    val archiverLive: StateFlow<Boolean> = archiverHeld.asStateFlow()

    /** The archiver's status as its stream last told it, while the stream is held. */
    val archiverStatus: StateFlow<JrwiStatus?> = status.asStateFlow()

    /** Starts following both servers, once. Not for the page renders, which have no servers. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            follow(
                key = {
                    val settings = app.settings
                    if (settings.isCoordinatorConfigured) {
                        "${settings.coordinatorUrl}\n${settings.coordinatorToken}"
                    } else null
                },
                held = coordinatorHeld,
            ) {
                followCoordinator()
            }
        }
        scope.launch {
            follow(
                key = {
                    val settings = app.settings
                    if (settings.isJrwiConfigured) "${settings.jrwiUrl}\n${settings.jrwiToken}"
                    else null
                },
                held = archiverHeld,
                onStop = { status.value = null },
            ) {
                followArchiver()
            }
        }
    }

    /**
     * Holds one server's stream with [run] while [key] (its address and token) stays the same, and
     * starts it again when they change. A refused token waits for Settings to change it.
     */
    private suspend fun follow(
        key: () -> String?,
        held: MutableStateFlow<Boolean>,
        onStop: () -> Unit = {},
        run: suspend () -> Unit,
    ) {
        while (true) {
            val now = key()
            if (now == null) {
                delay(SETTINGS_EVERY_MS)
                continue
            }
            var refused = false
            val job: Job = scope.launch {
                try {
                    run()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: CoordinatorApiException) {
                    refused = e.code == 401 || e.code == 403
                } catch (e: JrwiApiException) {
                    refused = e.code == 401 || e.code == 403
                } catch (e: Exception) {
                    System.err.println("Live updates: $e")
                }
            }
            while (job.isActive && key() == now) delay(SETTINGS_EVERY_MS)
            job.cancelAndJoin()
            held.value = false
            onStop()
            if (key() == now) {
                // The stream gave up: a refused token waits for Settings, anything else a while
                while (refused && key() == now) delay(SETTINGS_EVERY_MS)
                if (!refused) delay(AGAIN_MS)
            }
        }
    }

    private suspend fun followCoordinator() {
        val settings = app.settings
        // Picked up after the last event this coordinator told, also across restarts
        val place = settings.coordinatorUrl.orEmpty()
        val after =
            settings.coordinatorLastEvent
                ?.takeIf { it.substringBefore('\n') == place }
                ?.substringAfter('\n')
                ?.toLongOrNull()
        var placed = false
        app.coordinator.api.follow(after).collect { update ->
            when (update) {
                is CoordinatorUpdate.Ready -> {
                    coordinatorHeld.value = true
                    // Nothing kept for this coordinator yet: from now on, once
                    if (after == null && !placed) {
                        placed = true
                        update.lastId?.let { settings.coordinatorLastEvent = "$place\n$it" }
                    }
                }
                is CoordinatorUpdate.Event -> {
                    coordinatorHeld.value = true
                    coordinator.emit(update.event)
                    settings.coordinatorLastEvent = "$place\n${update.event.id}"
                }
                // Another save of a place, from any device or player (v0.4)
                is CoordinatorUpdate.Progress -> progress.emit(update.progress)
                CoordinatorUpdate.Polling -> coordinatorHeld.value = false
            }
        }
    }

    private suspend fun followArchiver() {
        app.jrwi.api.follow().collect { update ->
            when (update) {
                is JrwiUpdate.Ready -> {
                    // The archive's back: what was played meanwhile goes before anything's read
                    app.jrwi.sendHeldFirst()
                    archiverHeld.value = true
                }
                is JrwiUpdate.Status -> {
                    archiverHeld.value = true
                    status.value = update.status
                }
                JrwiUpdate.Polling -> {
                    archiverHeld.value = false
                    status.value = null
                }
                else -> Unit
            }
            archiver.emit(update)
        }
    }

    private companion object {
        const val BUFFER = 256
        // How often a change of address or token in Settings is looked for
        const val SETTINGS_EVERY_MS = 3_000L
        // After a stream gave up for another reason than its token
        const val AGAIN_MS = 30_000L
    }
}
