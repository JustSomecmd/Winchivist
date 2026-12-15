package dev.jdtech.tubedroid.desktop

import dev.jdtech.jellyfin.coordinator.CoordinatorEvent
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.jellyfin.coordinator.CoordinatorJellyfinItem
import dev.jdtech.jellyfin.coordinator.CoordinatorRemovedVideo
import dev.jdtech.jellyfin.coordinator.CoordinatorTaBlocked

/**
 * What the media coordinator's events become as Windows notifications (contract v0.2): YouTube's
 * bot detection stopping one of TubeArchivist's tasks, movies and episodes new on Jellyfin, and
 * (v0.7) videos found removed from YouTube. They read as the ones Winchivist's own checks make,
 * which the coordinator stands in for while it lists `ta_blocked` and `jellyfin_events`, and each
 * has the same switch in Settings.
 *
 * [items] are batched by whoever calls it, so a library scan that adds a season is told once.
 */
internal class CoordinatorNotices(
    private val settings: AppSettings,
    private val notify: (title: String, text: String) -> Unit,
) {
    /** Tells a `ta_blocked` event, once for each of TubeArchivist's tasks. */
    fun blocked(event: CoordinatorEvent) {
        val blocked = event.taBlocked ?: return
        if (!settings.notifyBots || blocked.taskId.isBlank()) return
        val seen = settings.botSeen.orEmpty().split(',').filter { it.isNotBlank() }
        // The same list as the own check's, so a task either one told about isn't told again
        if (blocked.taskId in seen) return
        settings.botSeen = (listOf(blocked.taskId) + seen).take(MAX_SEEN).joinToString(",")
        notify(BOTS_TITLE, botsText(blocked))
    }

    /** Tells the Jellyfin items [added], newest last as the events came, as one notification. */
    fun items(added: List<CoordinatorJellyfinItem>) {
        if (!settings.notifyNewItems || added.isEmpty()) return
        val single = added.singleOrNull()
        when {
            single != null && single.type == EPISODE ->
                notify("New video from ${single.series.orEmpty()}", episodeTitle(single))
            single != null -> notify("New movie", single.name.orEmpty())
            else ->
                notify(
                    "${added.size} new videos",
                    // Each show and movie once, newest first, as the own check lists them
                    added
                        .asReversed()
                        .map { if (it.type == EPISODE) it.series.orEmpty() else it.name.orEmpty() }
                        .distinct()
                        .take(MAX_NAMES)
                        .joinToString(", "),
                )
        }
    }

    /**
     * Tells the videos the coordinator found [removed] from YouTube (contract v0.7), one by one or,
     * when several come together, as one notification.
     */
    fun removed(removed: List<CoordinatorRemovedVideo>) {
        if (!settings.notifyRemoved || removed.isEmpty()) return
        val single = removed.singleOrNull()
        if (single != null) {
            notify(
                REMOVED_TITLE,
                listOfNotNull(single.title?.ifBlank { null } ?: single.youtubeId, single.channel)
                    .joinToString(" · "),
            )
        } else {
            notify(
                "${removed.size} videos removed from YouTube",
                removed
                    .map { it.title?.ifBlank { null } ?: it.youtubeId }
                    .take(MAX_NAMES)
                    .joinToString(", "),
            )
        }
    }

    private fun episodeTitle(item: CoordinatorJellyfinItem): String {
        if (settings.hideEpisodeNumbers) return item.name.orEmpty()
        val number =
            listOfNotNull(item.season?.let { "S$it" }, item.episode?.let { "E$it" })
                .joinToString(":")
        return listOf(number, item.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
    }

    companion object {
        const val BOTS_TITLE = "YouTube bot detection stopped TubeArchivist"
        const val REMOVED_TITLE = "Removed from YouTube"
        const val MAX_NAMES = 6
        const val MAX_SEEN = 200
        private const val EPISODE = "Episode"

        fun botsText(task: String): String =
            "$task was stopped because YouTube asked to confirm it's not a bot. Importing your " +
                "YouTube cookies in TubeArchivist's settings often helps."

        private fun botsText(blocked: CoordinatorTaBlocked): String =
            botsText(blocked.label ?: taskName(blocked.name.orEmpty()))

        /** TubeArchivist's task in words, as the coordinator's `label` has it when it's sent. */
        fun taskName(name: String): String =
            when (name) {
                "download_pending" -> "The download queue"
                "update_subscribed" -> "The subscription rescan"
                "extract_download" -> "Adding to the download queue"
                "check_reindex" -> "The reindex"
                "subscribe_to" -> "Adding a subscription"
                else -> "A background task"
            }

        /** Whether [event] is one these notices are made from. */
        fun tells(event: CoordinatorEvent): Boolean =
            event.type == CoordinatorEventType.TA_BLOCKED ||
                event.type == CoordinatorEventType.JELLYFIN_ITEM_ADDED ||
                event.type == CoordinatorEventType.VIDEO_REMOVED
    }
}
