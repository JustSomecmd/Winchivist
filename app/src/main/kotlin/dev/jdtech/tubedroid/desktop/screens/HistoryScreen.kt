package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorHistory
import dev.jdtech.jellyfin.coordinator.CoordinatorHistoryItem
import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.Area
import dev.jdtech.tubedroid.desktop.FollowChanges
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.ListScrollbar
import dev.jdtech.tubedroid.desktop.ui.PageBar
import dev.jdtech.tubedroid.desktop.ui.PagePadding
import dev.jdtech.tubedroid.desktop.ui.PageState
import dev.jdtech.tubedroid.desktop.ui.RoundIconButton
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.VideoRow
import dev.jdtech.tubedroid.desktop.ui.errorText
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What was played each day, on every device, as the coordinator keeps it (contract v0.11, kept 30
 * days), with TubeArchivist's videos on it (v0.14). A day at a time: the arrows, or the left and
 * right keys, go to the day before or after.
 */
internal class HistoryModel(private val app: AppGraph, private val scope: CoroutineScope) {
    var day by mutableStateOf<CoordinatorHistory?>(null)
        private set

    var loading by mutableStateOf(true)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** The coordinator keeps no history: it's older, or not set up. */
    var unavailable by mutableStateOf(false)
        private set

    /** Titles of the archive's and Jellyfin's entries, looked up once each. */
    val titles = mutableStateMapOf<String, EntryTitle>()

    private var job: Job? = null

    init {
        load(null)
    }

    /** The day before the one shown, among the days kept, or null on the oldest. */
    val earlier: String?
        get() = day?.let { shown -> shown.days.firstOrNull { it < shown.date } }

    /** The day after the one shown, or null on the newest. */
    val later: String?
        get() = day?.let { shown -> shown.days.lastOrNull { it > shown.date } }

    fun load(date: String?, quietly: Boolean = false) {
        job?.cancel()
        job = scope.launch {
            if (!quietly) loading = true
            try {
                if (!app.coordinator.has(CoordinatorFeature.HISTORY)) {
                    unavailable = true
                    return@launch
                }
                val withVideos = app.coordinator.has(CoordinatorFeature.VIDEO_OBJECTS)
                day = app.coordinator.api.getHistory(date, video = withVideos)
                error = null
                day?.items?.forEach { lookUp(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!quietly || day == null) error = errorText(e)
            } finally {
                loading = false
            }
        }
    }

    // A title for an archive item or a Jellyfin item, which the history gives by ID alone
    private fun lookUp(entry: CoordinatorHistoryItem) {
        val key = keyOf(entry)
        if (key in titles) return
        when {
            entry.jrwiItem != null -> {
                val item = entry.jrwiItem ?: return
                titles[key] = EntryTitle("JRWI episode", null, null)
                scope.launch {
                    try {
                        // The archive's item by its ID, taken only when it is that item
                        val read = app.jrwi.api.getItem(item)
                        if (read.itemId == item || (read.itemId == null && read.id == item)) {
                            titles[key] =
                                EntryTitle(
                                    read.title,
                                    app.jrwi.showName(read.show) ?: "JRWI",
                                    Route.JrwiPost(read.id),
                                )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Shown without its title
                    }
                }
            }
            entry.jellyfinId != null -> {
                val id = entry.jellyfinId ?: return
                titles[key] = EntryTitle("Jellyfin", null, null)
                if (!app.jellyfin.isSignedIn) return
                scope.launch {
                    try {
                        val uuid = UUID.fromString(withDashes(id))
                        val read = app.jellyfin.item(uuid)
                        val name = read.name ?: "Jellyfin"
                        val series = read.seriesName
                        titles[key] =
                            EntryTitle(
                                name,
                                listOfNotNull("Jellyfin", series).joinToString(" · "),
                                Route.JellyfinItem(uuid.toString()),
                            )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Shown without its title
                    }
                }
            }
        }
    }
}

/** What an entry from the archive or Jellyfin is called, where it's from, and its page. */
internal data class EntryTitle(val title: String, val from: String?, val route: Route?)

internal fun keyOf(entry: CoordinatorHistoryItem): String =
    entry.youtubeId ?: entry.jellyfinId ?: "jrwi:${entry.jrwiItem}"

// Jellyfin's API gives IDs without dashes; Java's UUID wants them
private fun withDashes(id: String): String =
    if (id.length == 32 && '-' !in id) {
        "${id.substring(0, 8)}-${id.substring(8, 12)}-${id.substring(12, 16)}-" +
            "${id.substring(16, 20)}-${id.substring(20)}"
    } else id

@Composable
fun HistoryScreen() {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val model = rememberPageModel("history") { scope -> HistoryModel(app, scope) }
    val list = rememberPageModel("history-list") { LazyListState() }
    val focus = remember { FocusRequester() }
    // A play anywhere adds to today
    FollowChanges("history", Area.CONTINUE, Area.JRWI) {
        model.day?.let { shown -> model.load(shown.date, quietly = true) }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        modifier =
            Modifier.fillMaxSize().focusRequester(focus).focusable().onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> model.earlier?.let { model.load(it) } != null
                    Key.DirectionRight -> model.later?.let { model.load(it) } != null
                    else -> false
                }
            }
    ) {
        PageBar(title = "Watch history", onBack = null) {
            RoundIconButton(
                icon = "ic_chevron_left",
                label = "The day before",
                onClick = { model.earlier?.let { model.load(it) } },
                enabled = model.earlier != null,
            )
            Text(
                text = model.day?.date?.let(::dayName) ?: "",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = Spacings.small),
            )
            RoundIconButton(
                icon = "ic_chevron_right",
                label = "The day after",
                onClick = { model.later?.let { model.load(it) } },
                enabled = model.later != null,
            )
        }
        val shown = model.day
        when {
            model.unavailable ->
                Message(
                    "The watch history is kept by the media coordinator. Set it up in Settings, " +
                        "or update it, to see what was played on every device."
                )
            shown == null -> PageState(model.loading, model.error) { model.load(null) }
            shown.items.isEmpty() -> Message("Nothing was played on ${dayName(shown.date)}.")
            else ->
                Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = list,
                        contentPadding = PaddingValues(PagePadding),
                        verticalArrangement = Arrangement.spacedBy(Spacings.small),
                    ) {
                        // Last played first, as the phone lists it
                        val entries =
                            shown.items.sortedByDescending { it.lastPlayed ?: it.firstPlayed }
                        items(entries, key = { keyOf(it) }) { entry ->
                            HistoryRow(
                                entry = entry,
                                title = model.titles[keyOf(entry)],
                                onOpen = { route -> navigator.open(route) },
                            )
                        }
                    }
                    ListScrollbar(list)
                }
        }
    }
}

@Composable
private fun HistoryRow(entry: CoordinatorHistoryItem, title: EntryTitle?, onOpen: (Route) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.width(96.dp)) {
            Text(
                text = timeOf(entry.lastPlayed ?: entry.firstPlayed),
                style = MaterialTheme.typography.titleSmall,
            )
            entry.device?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val video = entry.video
        val youtubeId = entry.youtubeId
        when {
            video != null ->
                VideoRow(
                    video = video,
                    onClick = { onOpen(Route.Video(video.youtubeId)) },
                    modifier = Modifier.weight(1f),
                )
            else -> {
                val route = title?.route ?: youtubeId?.let { Route.Video(it) }
                Column(
                    modifier =
                        Modifier.weight(1f)
                            .clickable(enabled = route != null) { route?.let(onOpen) }
                            .padding(vertical = Spacings.small)
                ) {
                    Text(
                        text = title?.title ?: "A TubeArchivist video",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    (title?.from ?: if (youtubeId != null) "TubeArchivist" else null)?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Box(
        modifier = Modifier.fillMaxSize().padding(PagePadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

/** "Today", "Yesterday", or the weekday and date. */
private fun dayName(date: String): String {
    val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
    val today = LocalDate.now()
    return when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> DAY.format(day)
    }
}

/** The time of day on this PC's clock. */
private fun timeOf(iso: String): String = runCatching {
    OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault()).format(TIME)
}
    .getOrDefault("")
