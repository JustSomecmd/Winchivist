package dev.jdtech.tubedroid.desktop.preview

import dev.jdtech.jellyfin.coordinator.CoordinatorEvent
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.tubedroid.desktop.AppSettings
import dev.jdtech.tubedroid.desktop.CoordinatorNotices
import java.util.prefs.Preferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Tries the notifications made from the coordinator's events (contract v0.2): they read as the own
 * checks' do, each Settings switch holds them back, and a task stopped by bot detection is told
 * once, also when the own check told it first. The build on GitHub runs it with the page renders.
 */
internal fun checkCoordinatorNotices() {
    val node = Preferences.userRoot().node("tubedroid-notices-check")
    node.clear()
    val settings = AppSettings(node)
    val told = mutableListOf<Pair<String, String>>()
    val notices = CoordinatorNotices(settings) { title, text -> told += title to text }

    fun blocked(id: Long, task: String, extra: String = "") =
        event(
            id,
            CoordinatorEventType.TA_BLOCKED,
            """{"task_id": "$task", "name": "download_pending"$extra}""",
        )

    // Bot detection
    notices.blocked(blocked(1, "t1"))
    expect(told.singleOrNull()?.first == CoordinatorNotices.BOTS_TITLE) { "a stopped task is told" }
    expect(told.single().second.startsWith("The download queue was stopped")) {
        "the task is named in words, and it was \"${told.single().second}\""
    }
    notices.blocked(blocked(2, "t1"))
    expect(told.size == 1) { "the same task isn't told twice" }
    settings.botSeen = "t3," + settings.botSeen
    notices.blocked(blocked(3, "t3"))
    expect(told.size == 1) { "a task the own check told about isn't told again" }
    notices.blocked(blocked(4, "t4", """, "label": "The channel rescan""""))
    expect(told.last().second.startsWith("The channel rescan was stopped")) {
        "the coordinator's label is used when it sends one"
    }
    settings.notifyBots = false
    notices.blocked(blocked(5, "t5"))
    expect(told.size == 2) { "nothing is told with its switch off" }

    // New on Jellyfin
    told.clear()
    fun item(id: String, type: String, name: String, series: String? = null) =
        event(
                10,
                CoordinatorEventType.JELLYFIN_ITEM_ADDED,
                """{"jellyfin_id": "$id", "type": "$type", "name": "$name"""" +
                    (series?.let { """, "series": "$it", "season": 2, "episode": 5""" } ?: "") +
                    "}",
            )
            .jellyfinItem!!
    notices.items(listOf(item("a", "Episode", "The pilot", series = "A show")))
    expect(told.last() == ("New video from A show" to "S2:E5 · The pilot")) {
        "an episode is told with its show and number, and it was ${told.last()}"
    }
    settings.hideEpisodeNumbers = true
    notices.items(listOf(item("a", "Episode", "The pilot", series = "A show")))
    expect(told.last().second == "The pilot") { "the number is left out when Settings says so" }
    notices.items(listOf(item("b", "Movie", "A film")))
    expect(told.last() == ("New movie" to "A film")) { "a movie is told as one" }
    notices.items(
        listOf(
            item("c", "Episode", "One", series = "A show"),
            item("d", "Episode", "Two", series = "A show"),
            item("e", "Movie", "A film"),
        )
    )
    expect(told.last() == ("3 new videos" to "A film, A show")) {
        "several are told together, each show once and newest first, and it was ${told.last()}"
    }
    settings.notifyNewItems = false
    notices.items(listOf(item("f", "Movie", "Another film")))
    expect(told.size == 4) { "nothing new is told with its switch off" }

    // Removed from YouTube (v0.7)
    told.clear()
    fun removed(id: String, title: String) =
        event(
                20,
                CoordinatorEventType.VIDEO_REMOVED,
                """{"youtube_id": "$id", "title": "$title", "channel": "A channel"}""",
            )
            .removed!!
    notices.removed(listOf(removed("y1", "Gone")))
    expect(told.last() == (CoordinatorNotices.REMOVED_TITLE to "Gone · A channel")) {
        "a removed video is told with its title and channel, and it was ${told.last()}"
    }
    notices.removed(listOf(removed("y2", "One"), removed("y3", "Two")))
    expect(told.last() == ("2 videos removed from YouTube" to "One, Two")) {
        "several are told together, and it was ${told.last()}"
    }
    settings.notifyRemoved = false
    notices.removed(listOf(removed("y4", "Three")))
    expect(told.size == 2) { "nothing removed is told with its switch off" }

    node.removeNode()
    println(
        "Coordinator notices check passed: bot detection told once, new items as Jellyfin's, " +
            "removed videos told"
    )
}

private fun event(id: Long, type: String, data: String) =
    CoordinatorEvent(
        id,
        type,
        "2026-12-02T12:00:00+00:00",
        Json.parseToJsonElement(data) as JsonObject,
    )

private inline fun expect(holds: Boolean, what: () -> String) {
    check(holds) { "Coordinator notices check: expected that ${what()}" }
}
