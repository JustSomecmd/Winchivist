package dev.jdtech.tubedroid.desktop

import androidx.compose.runtime.mutableStateMapOf
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorPlaylistChanged
import dev.jdtech.jellyfin.coordinator.CoordinatorPlaylistEvent
import dev.jdtech.jellyfin.coordinator.CoordinatorPlaylistPlace
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.jellyfin.tubearchivist.TaPlaylist
import dev.jdtech.jellyfin.tubearchivist.TaPlaylistOrder
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.jellyfin.tubearchivist.createCustomPlaylistWith
import dev.jdtech.jellyfin.tubearchivist.loadPlaylist
import dev.jdtech.jellyfin.tubearchivist.moveInCustomPlaylist
import dev.jdtech.jellyfin.tubearchivist.renameCustomPlaylist
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.coordinator.LiveUpdates
import dev.jdtech.tubedroid.desktop.coordinator.isYoutubeId
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * Every reading and change of TubeArchivist's playlists, for every page and both players, in one
 * place (contract v0.19). Reading asks the coordinator first, which gives a playlist and all its
 * videos in one request, and TubeArchivist when it can't. A change goes to the coordinator when a
 * fresh ping lists `playlist_edits`, else to TubeArchivist, with the coordinator told; once sent, a
 * failure is said and the playlist read again, but not tried a second way, as part of it may have
 * gone through.
 *
 * Each playlist's sort order is kept on this PC, by its ID, and moves with a rename made anywhere.
 */
class Playlists(
    private val api: TaApi,
    private val coordinator: Coordinator,
    private val changes: PageChanges,
    private val settings: AppSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** A rename or delete made on any device, so an open page follows or closes. */
    private val moved = MutableSharedFlow<CoordinatorPlaylistEvent>(extraBufferCapacity = 16)
    val renamedOrDeleted: SharedFlow<CoordinatorPlaylistEvent> = moved

    /** Each playlist's order on this PC, by its ID; absent is the playlist's own order. */
    private val orders = mutableStateMapOf<String, TaPlaylistOrder>()

    init {
        settings.playlistOrders
            .split(';')
            .mapNotNull { part ->
                val id = part.substringBefore('=', "")
                val order =
                    part.substringAfter('=', "").let { name ->
                        TaPlaylistOrder.entries.firstOrNull { it.name == name }
                    }
                if (id.isEmpty() || order == null) null else id to order
            }
            .forEach { (id, order) -> orders[id] = order }
    }

    // Reading

    /** The playlist and its downloaded videos in its own order. */
    suspend fun load(playlistId: String): Pair<TaPlaylist, List<TaVideo>> {
        if (coordinator.has(CoordinatorFeature.PLAYLISTS)) {
            try {
                val read = coordinator.api.getPlaylist(playlistId)
                return read.playlist to read.videos
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // TubeArchivist itself, below
            }
        }
        return api.loadPlaylist(playlistId)
    }

    // Changing

    /** What a change came to: the playlist afterwards when known, and what to say about it. */
    data class Changed(val playlist: TaPlaylist?, val message: String?)

    /** Adds [videoIds] at the end, or after [after] (the top for null) when [atTop] or given. */
    suspend fun add(
        playlistId: String,
        videoIds: List<String>,
        after: String? = null,
        atTop: Boolean = false,
    ): Changed {
        val ids = videoIds.filter { isYoutubeId(it) }.distinct()
        val place =
            if (atTop || after != null) CoordinatorPlaylistPlace.After(after)
            else CoordinatorPlaylistPlace.End
        return change(
            playlistId,
            viaCoordinator = { coordinator.api.addToPlaylist(playlistId, ids, place) },
            viaTubeArchivist = {
                var playlist: TaPlaylist? = null
                ids.forEach { playlist = api.addToCustomPlaylist(playlistId, it) }
                if (place is CoordinatorPlaylistPlace.After) {
                    // Each in turn after the one before it, so they keep their order
                    var behind = after
                    ids.forEach { id ->
                        playlist = api.moveInCustomPlaylist(playlistId, id, behind)
                        behind = id
                    }
                }
                playlist
            },
        )
    }

    suspend fun remove(playlistId: String, videoIds: List<String>): Changed {
        val ids = videoIds.filter { isYoutubeId(it) }.distinct()
        return change(
            playlistId,
            viaCoordinator = { coordinator.api.removeFromPlaylist(playlistId, ids) },
            viaTubeArchivist = {
                var playlist: TaPlaylist? = null
                ids.forEach { playlist = api.removeFromCustomPlaylist(playlistId, it) }
                playlist
            },
        )
    }

    /** Moves [videoId] to right after [after], or to the top for null. */
    suspend fun move(playlistId: String, videoId: String, after: String?): Changed =
        change(
            playlistId,
            viaCoordinator = { coordinator.api.moveInPlaylist(playlistId, videoId, after) },
            viaTubeArchivist = { api.moveInCustomPlaylist(playlistId, videoId, after) },
        )

    /** Makes a playlist of TubeArchivist's own with [videoIds] in it, in that order. */
    suspend fun make(name: String, videoIds: List<String>): Changed {
        val ids = videoIds.filter { isYoutubeId(it) }.distinct()
        return change(
            null,
            viaCoordinator = { coordinator.api.makePlaylist(name, ids) },
            viaTubeArchivist = { api.createCustomPlaylistWith(name, ids) },
        )
    }

    /** Renames one of TubeArchivist's own playlists: it has a new ID afterwards. */
    suspend fun rename(playlistId: String, name: String): Changed {
        val done =
            change(
                playlistId,
                viaCoordinator = { coordinator.api.renamePlaylist(playlistId, name) },
                viaTubeArchivist = { api.renameCustomPlaylist(playlistId, name) },
                tellCoordinator = false,
            )
        done.playlist?.let { renamed ->
            movedTo(playlistId, renamed.id)
            if (!sentToCoordinator) quietly { coordinator.api.playlistChanged(renamed.id) }
        }
        return done
    }

    /** Deletes the playlist; its videos stay. */
    suspend fun delete(playlistId: String): Changed {
        val done =
            change(
                playlistId,
                viaCoordinator = { coordinator.api.deletePlaylist(playlistId) },
                viaTubeArchivist = {
                    api.deletePlaylist(playlistId, deleteVideos = false)
                    null
                },
            )
        forget(playlistId)
        return done
    }

    @Volatile private var sentToCoordinator = false

    private suspend fun change(
        playlistId: String?,
        viaCoordinator: suspend () -> CoordinatorPlaylistChanged,
        viaTubeArchivist: suspend () -> TaPlaylist?,
        tellCoordinator: Boolean = true,
    ): Changed {
        // The ping asked fresh, so a coordinator that's gone or changed isn't sent it
        sentToCoordinator = coordinator.has(CoordinatorFeature.PLAYLIST_EDITS, fresh = true)
        val done =
            if (sentToCoordinator) {
                val answer = viaCoordinator()
                when {
                    !answer.complete ->
                        Changed(
                            answer.playlist,
                            "Only part of it went through: ${answer.error ?: "TubeArchivist refused"}",
                        )
                    answer.pending ->
                        Changed(
                            null,
                            "TubeArchivist is still at it; the playlist follows when done",
                        )
                    answer.notAdded.isNotEmpty() ->
                        Changed(
                            answer.playlist,
                            "${answer.notAdded.size} TubeArchivist doesn't have weren't added",
                        )
                    else -> Changed(answer.playlist, null)
                }
            } else {
                val playlist = viaTubeArchivist()
                if (tellCoordinator) {
                    (playlist?.id ?: playlistId)?.let { id ->
                        quietly { coordinator.api.playlistChanged(id) }
                    }
                }
                Changed(playlist, null)
            }
        changes.changed(Area.PLAYLISTS)
        return done
    }

    // Sort orders on this PC

    fun orderOf(playlistId: String): TaPlaylistOrder =
        orders[playlistId] ?: TaPlaylistOrder.PLAYLIST

    fun setOrder(playlistId: String, order: TaPlaylistOrder) {
        if (order == TaPlaylistOrder.PLAYLIST) orders.remove(playlistId)
        else orders[playlistId] = order
        save()
    }

    private fun movedTo(oldId: String, newId: String) {
        if (oldId == newId) return
        orders.remove(oldId)?.let { orders[newId] = it }
        save()
    }

    private fun forget(playlistId: String) {
        if (orders.remove(playlistId) != null) save()
    }

    private fun save() {
        settings.playlistOrders = orders.entries.joinToString(";") { "${it.key}=${it.value.name}" }
    }

    // Changes made on other devices

    /**
     * Follows `playlist_changed`: what's kept by a renamed playlist's ID moves, a deleted one's
     * goes.
     */
    fun start(live: LiveUpdates) {
        scope.launch {
            live.coordinatorEvents.collect { event ->
                if (event.type != CoordinatorEventType.PLAYLIST_CHANGED) return@collect
                val change = event.playlistChange ?: return@collect
                val id = change.playlistId ?: return@collect
                when (change.what) {
                    CoordinatorPlaylistEvent.RENAMED -> change.newId?.let { movedTo(id, it) }
                    CoordinatorPlaylistEvent.DELETED -> forget(id)
                }
                if (
                    change.what == CoordinatorPlaylistEvent.RENAMED ||
                        change.what == CoordinatorPlaylistEvent.DELETED
                ) {
                    moved.emit(change)
                }
                changes.changed(Area.PLAYLISTS)
            }
        }
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {} catch (_: Exception) {}
    }
}
