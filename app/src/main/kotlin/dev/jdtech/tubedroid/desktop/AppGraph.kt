package dev.jdtech.tubedroid.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import dev.jdtech.jellyfin.jrwi.JrwiApi
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.tubedroid.desktop.compute.ComputeBox
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.coordinator.CoordinatorExtras
import dev.jdtech.tubedroid.desktop.coordinator.Holdings
import dev.jdtech.tubedroid.desktop.coordinator.Links
import dev.jdtech.tubedroid.desktop.coordinator.LiveUpdates
import dev.jdtech.tubedroid.desktop.coordinator.ProgressSync
import dev.jdtech.tubedroid.desktop.coordinator.SeenVideos
import dev.jdtech.tubedroid.desktop.coordinator.SharedSettingsSync
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinClient
import dev.jdtech.tubedroid.desktop.jrwi.JrwiDownloader
import dev.jdtech.tubedroid.desktop.jrwi.JrwiLook
import dev.jdtech.tubedroid.desktop.jrwi.JrwiRepository
import dev.jdtech.tubedroid.desktop.player.AudioPlayer
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.screens.PlaylistPicker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What the pages share: the settings, TubeArchivist, Jellyfin, the JRWI archive, the downloads to
 * this computer and what's kept with them for when a server is away, the audio player, the compute
 * box and the check for a newer Winchivist.
 */
class AppGraph(val settings: AppSettings) {
    val api = TaApi(settings)
    /** The media coordinator, when one is set up in Settings. */
    val coordinator = Coordinator(settings.coordinator)
    /** The coordinator's newest parts, until the shared library reads them. */
    val coordinatorExtras = CoordinatorExtras(coordinator)
    /** The coordinator's link table, asked in place of Winchivist's own lookups where it can be. */
    val links = Links(coordinator)
    /** What the coordinator and the archiver tell by themselves, once started by the app. */
    val live = LiveUpdates(this)
    val changes = PageChanges()
    val deleteOffers = DeleteOffers(this)
    val playlists = Playlists(api, coordinator, changes, settings)
    val picker = PlaylistPicker(this)
    /** The coordinator's side of progress: saves, who writes them, and the comparison. */
    val progress = ProgressSync(coordinator, live, appDataFolder())
    val jellyfin = JellyfinClient(settings, links)
    val jrwi = JrwiRepository(JrwiApi(settings.jrwi), jellyfin, api, links, progress)
    val downloads =
        Downloads(settings, api) { address ->
            // The archiver's token goes with a file only when the address is the archiver's own
            jrwi.api.fileUrl(address)?.toHttpUrlOrNull()?.let { url ->
                val own = jrwi.api.isArchiverUrl(url)
                url.toString() to jrwi.api.authHeader.takeIf { own }
            }
        }
    val pages = KeptPages(settings, downloads, api, jrwi.api) { jrwi.takeHeld(it) }
    val updates = Updates()
    val history =
        WatchHistory(settings, store = { jellyfin.playlistSessionStore }, coordinator = coordinator)
    /** The settings shared with the phone through the coordinator. */
    val sharedSettings =
        SharedSettingsSync(settings, coordinator, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val jrwiDownloads = JrwiDownloader(this)
    /**
     * What this PC holds told to the coordinator, and hand-overs and changed transcripts taken in.
     */
    val holdings = Holdings(this)
    /** The JRWI site's pattern, and the shows' pictures and colours, kept on this PC. */
    val jrwiLook = JrwiLook(this)
    /** Videos seen across devices, and each channel's unseen ones, kept by the coordinator. */
    val seen by lazy { SeenVideos(coordinator, settings) }
    val audio = AudioPlayer(this)
    val compute = ComputeBox(this)

    init {
        jrwi.kept = pages
        // A download brings its page along, and takes it with it when it goes
        downloads.whenAsked = pages::keepLater
        downloads.whenGone = pages::sweepLater
        // The next JRWI episode in the version that's on this PC, else as Settings says
        jrwi.playsAsAudio = { item ->
            val audio = jrwiDownloads.isKept(item, audio = true)
            val video = jrwiDownloads.isKept(item, audio = false)
            if (audio != video) audio else settings.jrwiNextAs == AppSettings.NEXT_AS_AUDIO
        }
    }
}

val LocalApp = staticCompositionLocalOf<AppGraph> { error("No app") }

/** The ways pages move around the app, given to each page by the shell. */
interface Navigator {
    fun open(route: Route)

    fun back()

    fun play(request: PlayerRequest)

    /** Plays [request]'s sound in the audio player, which leaves the pages free to use. */
    fun listen(request: PlayerRequest)

    /** Goes to one of the sidebar's sections. */
    fun select(section: Section)

    /**
     * Makes what's asked for next, a page, a section or a video, open in a new tab beside this one.
     * A card says so before its own click when it's clicked with the middle mouse button or with
     * Ctrl held, and for "Open in new tab" in its menu.
     */
    fun inNewTab() {}

    /** Shows a short message at the bottom of the window. */
    fun message(text: String)

    /**
     * Shows [content] over the whole window, such as a post's pictures, until [closeOverlay] or
     * going back.
     */
    fun overlay(content: @Composable () -> Unit)

    fun closeOverlay()

    /** What was last asked for from the search box in the window's bar, or null. */
    val searchAsked: SearchAsk?
        get() = null

    /** Searches for [text], from the search box in the window's bar. */
    fun searchFor(text: String) {}
}

/** A search asked for from the window's bar: [id] tells one ask from the next of the same words. */
data class SearchAsk(val text: String, val id: Long)

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("No navigator") }
