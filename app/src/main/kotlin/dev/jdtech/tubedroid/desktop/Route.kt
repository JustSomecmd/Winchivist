package dev.jdtech.tubedroid.desktop

/** The pages of the app. Those without anything to show first are the sections in the sidebar. */
sealed interface Route {
    data object Home : Route

    /** All of TubeArchivist's videos, as a library. */
    data object Videos : Route

    data object Channels : Route

    data object Playlists : Route

    /** The files that were only saved to this computer in this session, with no track kept. */
    data object Downloads : Route

    /** TubeArchivist's videos that Winchivist downloaded to this computer. */
    data object OnThisPc : Route

    /** The JRWI archive's episodes that Winchivist downloaded to this computer. */
    data object JrwiOnThisPc : Route

    /** Search across the servers that are set up, starting with TubeArchivist. */
    data object Search : Route

    data object Stats : Route

    /** What was played each day on every device, from the media coordinator. */
    data object History : Route

    data object Queue : Route

    /** Every video TubeArchivist marks as removed from YouTube. */
    data object Removed : Route

    data object JellyfinHome : Route

    data object JellyfinMovies : Route

    data object JellyfinShows : Route

    data object Settings : Route

    /** TubeArchivist's own settings and schedules, which are kept on its server. */
    data object TaSettings : Route

    data class Channel(val channelId: String) : Route

    data class Video(val videoId: String, val playlistId: String? = null) : Route

    data class Playlist(val playlistId: String) : Route

    /** A movie or an episode on Jellyfin. */
    data class JellyfinItem(val itemId: String) : Route

    /** A show on Jellyfin, with its seasons. */
    data class JellyfinShow(val seriesId: String) : Route

    /** Jellyfin's libraries, each opening what it holds. */
    data object JellyfinLibraries : Route

    data object JellyfinFavorites : Route

    data object JellyfinPlaylists : Route

    /**
     * What a library, a collection, a playlist or a folder on Jellyfin holds. [collection] is the
     * kind of a library, as Jellyfin names it, such as movies; [ordered] keeps a playlist's order.
     */
    data class JellyfinFolder(
        val id: String,
        val title: String,
        val collection: String? = null,
        val ordered: Boolean = false,
    ) : Route

    /** What someone is in, on Jellyfin. */
    data class JellyfinPerson(val id: String, val name: String) : Route

    /** The JRWI archive's feed, with what was started and not finished. */
    data object JrwiHome : Route

    data object JrwiShows : Route

    /** What the JRWI archiver is doing, and its controls. */
    data object JrwiArchiver : Route

    /** The JRWI archive's numbers. */
    data object JrwiStats : Route

    /** This PC hearing episodes for the archiver's timed transcripts. */
    data object JrwiCompute : Route

    /** One of the JRWI archive's shows, with its tabs and seasons. */
    data class JrwiShowPage(val showId: String) : Route

    /** A post in the JRWI archive, by the ID of any of its versions' posts. */
    data class JrwiPost(val postId: Long) : Route

    /** Search of the JRWI archive's posts, kept to a show or a tag when given. */
    data class JrwiSearch(val show: String? = null, val tag: String? = null) : Route
}

/** Where a section sits in the sidebar: under the server it belongs to, or at the bottom. */
enum class RailGroup {
    TUBEARCHIVIST,
    JRWI,
    JELLYFIN,
    END,
}

/**
 * What a tab on this section's first page is called: the section's name, with its server's after it
 * where another server has a section of the same name, as each has a Home.
 */
val Section.tabLabel: String
    get() {
        val server =
            when (group) {
                RailGroup.TUBEARCHIVIST -> "TubeArchivist"
                RailGroup.JRWI -> "JRWI"
                RailGroup.JELLYFIN -> "Jellyfin"
                RailGroup.END -> return label
            }
        return if (Section.entries.count { it.label == label } > 1) "$label · $server" else label
    }

/**
 * The sections in the sidebar, each with its own pages to go back through, grouped by the server
 * they show: where the phone app has two modes and pages with a server side, each of those is its
 * own entry here.
 */
enum class Section(val root: Route, val label: String, val icon: String, val group: RailGroup) {
    HOME(Route.Home, "Home", "ic_home", RailGroup.TUBEARCHIVIST),
    VIDEOS(Route.Videos, "Videos", "ic_film", RailGroup.TUBEARCHIVIST),
    CHANNELS(Route.Channels, "Channels", "ic_users", RailGroup.TUBEARCHIVIST),
    PLAYLISTS(Route.Playlists, "Playlists", "ic_list_video", RailGroup.TUBEARCHIVIST),
    QUEUE(Route.Queue, "Downloads", "ic_list_plus", RailGroup.TUBEARCHIVIST),
    ON_THIS_PC(Route.OnThisPc, "On this PC", "ic_download", RailGroup.TUBEARCHIVIST),
    STATS(Route.Stats, "Server stats", "ic_gauge", RailGroup.TUBEARCHIVIST),
    JRWI_HOME(Route.JrwiHome, "Home", "ic_home", RailGroup.JRWI),
    JRWI_SHOWS(Route.JrwiShows, "Shows", "ic_library", RailGroup.JRWI),
    JRWI_ON_THIS_PC(Route.JrwiOnThisPc, "On this PC", "ic_download", RailGroup.JRWI),
    JRWI_ARCHIVER(Route.JrwiArchiver, "Archiver", "ic_server", RailGroup.JRWI),
    JRWI_STATS(Route.JrwiStats, "Archive stats", "ic_gauge", RailGroup.JRWI),
    JRWI_COMPUTE(Route.JrwiCompute, "Compute box", "ic_monitor", RailGroup.JRWI),
    JELLYFIN(Route.JellyfinHome, "Home", "ic_home", RailGroup.JELLYFIN),
    MOVIES(Route.JellyfinMovies, "Movies", "ic_film", RailGroup.JELLYFIN),
    SHOWS(Route.JellyfinShows, "Shows", "ic_tv", RailGroup.JELLYFIN),
    LIBRARIES(Route.JellyfinLibraries, "Libraries", "ic_library", RailGroup.JELLYFIN),
    FAVORITES(Route.JellyfinFavorites, "Favourites", "ic_heart", RailGroup.JELLYFIN),
    JELLYFIN_PLAYLISTS(Route.JellyfinPlaylists, "Playlists", "ic_list_video", RailGroup.JELLYFIN),
    DOWNLOADS(Route.Downloads, "Saved to this PC", "ic_download", RailGroup.END),
    HISTORY(Route.History, "Watch history", "ic_clock", RailGroup.END),
    SEARCH(Route.Search, "Search", "ic_search", RailGroup.END),
    SETTINGS(Route.Settings, "Settings", "ic_settings", RailGroup.END),
}
