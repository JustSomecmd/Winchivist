package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorChannelSize
import dev.jdtech.jellyfin.coordinator.CoordinatorChannelSizes
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.jellyfin.tubearchivist.TaChannel
import dev.jdtech.tubedroid.desktop.AppSettings
import dev.jdtech.tubedroid.desktop.Area
import dev.jdtech.tubedroid.desktop.FollowChanges
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.PageChanges
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.coordinator.CoordinatorExtras
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.ChannelItem
import dev.jdtech.tubedroid.desktop.ui.GridScrollbar
import dev.jdtech.tubedroid.desktop.ui.ListFooter
import dev.jdtech.tubedroid.desktop.ui.LoadMoreEffect
import dev.jdtech.tubedroid.desktop.ui.OrderMenu
import dev.jdtech.tubedroid.desktop.ui.PageBar
import dev.jdtech.tubedroid.desktop.ui.PagePadding
import dev.jdtech.tubedroid.desktop.ui.PagedList
import dev.jdtech.tubedroid.desktop.ui.RoundIconButton
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.errorText
import dev.jdtech.tubedroid.desktop.ui.formatNumber
import dev.jdtech.tubedroid.desktop.ui.formatSize
import dev.jdtech.tubedroid.desktop.ui.relativeDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class ChannelsTab(val label: String) {
    SUBSCRIBED("Subscribed"),
    ALL("All channels"),
}

/**
 * How the channels are ordered: TubeArchivist's own order by name, or every channel at once by its
 * newest download, its size on the server (from the coordinator) or its subscribers.
 */
enum class ChannelOrder(val label: String, val key: String) {
    NAME("Name", "name"),
    NEWEST("Newest download", "newest"),
    SIZE("Size on the server", "size"),
    SUBSCRIBERS("Subscribers", "subscribers");

    companion object {
        fun of(key: String?): ChannelOrder = entries.firstOrNull { it.key == key } ?: NAME
    }
}

class ChannelsModel(
    private val api: TaApi,
    private val scope: CoroutineScope,
    private val extras: CoordinatorExtras? = null,
    private val settings: AppSettings? = null,
    /** Tells every page of a change made here. */
    private val changes: PageChanges? = null,
) {
    var tab by mutableStateOf(ChannelsTab.SUBSCRIBED)
    var order by mutableStateOf(ChannelOrder.of(settings?.channelOrder))
        private set

    val subscribed =
        PagedList(scope, key = TaChannel::id) { page ->
            api.getChannels(page = page, subscribedOnly = true)
        }
    val all = PagedList(scope, key = TaChannel::id) { page -> api.getChannels(page = page) }

    val grids = ChannelsTab.entries.associateWith { LazyGridState() }

    /** Every channel at once, for the orders other than TubeArchivist's own. Null until read. */
    var everyChannel by mutableStateOf<List<TaChannel>?>(null)
        private set

    var loadingEvery by mutableStateOf(false)
        private set

    var everyError by mutableStateOf<String?>(null)
        private set

    /** Each channel's size on the server and videos, from the coordinator, by channel ID. */
    var sizes by mutableStateOf<Map<String, CoordinatorChannelSize>>(emptyMap())
        private set

    /** Whether the coordinator can say the channels' sizes, so they can be ordered by size. */
    var hasSizes by mutableStateOf(false)
        private set

    /** When each channel's newest video was downloaded, in seconds, by channel ID. */
    var newest by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    /** Whether TubeArchivist counts sizes in powers of 1000. */
    var metric by mutableStateOf(true)
        private set

    private var job: Job? = null

    init {
        // One request to the coordinator either way: the whole list reads the sizes too
        if (order == ChannelOrder.NAME) readSizes() else readEvery()
    }

    fun orderBy(next: ChannelOrder) {
        if (next == order) return
        order = next
        settings?.channelOrder = next.key
        grids.values.forEach { scope.launch { it.scrollToItem(0) } }
        // The coordinator's list has every channel's newest download; TubeArchivist's doesn't
        val newestMissing = next == ChannelOrder.NEWEST && newest.isEmpty()
        if (next != ChannelOrder.NAME && (everyChannel == null || newestMissing)) readEvery()
    }

    /** What the tab shows in an order other than [ChannelOrder.NAME]: every channel, ordered. */
    fun ordered(tab: ChannelsTab): List<TaChannel> {
        val channels = everyChannel.orEmpty().filter { tab == ChannelsTab.ALL || it.subscribed }
        val byName = compareBy<TaChannel, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        return when (order) {
            ChannelOrder.NAME -> channels.sortedWith(byName)
            ChannelOrder.NEWEST ->
                channels.sortedWith(
                    compareByDescending<TaChannel> { newest[it.id] ?: 0L }.then(byName)
                )
            ChannelOrder.SIZE ->
                channels.sortedWith(
                    compareByDescending<TaChannel> { sizes[it.id]?.mediaSize ?: 0L }.then(byName)
                )
            ChannelOrder.SUBSCRIBERS ->
                channels.sortedWith(compareByDescending<TaChannel> { it.subs ?: -1L }.then(byName))
        }
    }

    /**
     * "3 days ago · 12.4 GB": its newest download's age, where known, and its size; with
     * "subscribers as of 3 Dec" when TubeArchivist lost the count and the coordinator kept it.
     */
    fun detailOf(channel: TaChannel): String? {
        val size = sizes[channel.id]
        return listOfNotNull(
                newest[channel.id]?.let {
                    relativeDate(java.time.Instant.ofEpochSecond(it).toString())
                },
                size?.takeIf { it.videos > 0 }?.let { formatSize(it.mediaSize, metric) },
                size
                    ?.takeIf { it.subscribersKept }
                    ?.subscribersAsOf
                    ?.let { "subscribers as of ${shortDate(it)}" },
            )
            .joinToString(" · ")
            .ifEmpty { null }
    }

    /**
     * [channel] with the subscribers the coordinator kept, where TubeArchivist lost them to a 0.
     */
    fun withKept(channel: TaChannel): TaChannel {
        val size = sizes[channel.id] ?: return channel
        val subs = size.subscribers ?: return channel
        return if (size.subscribersKept && (channel.subs ?: 0L) == 0L) channel.copy(subs = subs)
        else channel
    }

    fun refresh() {
        if (order == ChannelOrder.NAME) {
            readSizes()
            when (tab) {
                ChannelsTab.SUBSCRIBED -> subscribed.reload()
                ChannelsTab.ALL -> all.reload()
            }
        } else {
            readEvery()
        }
    }

    /**
     * Reads the channels again without showing that it does, after a change somewhere: a download
     * (sizes and newest downloads), a subscription, a reindex. One request to the coordinator, and
     * TubeArchivist's pages shown in its own order.
     */
    suspend fun refreshQuietly() {
        if (order == ChannelOrder.NAME) {
            readSizesNow()
            subscribed.refreshQuietly()
            all.refreshQuietly()
        } else if (!loadingEvery) {
            readEvery(quiet = true)
        }
    }

    private fun readSizes() {
        scope.launch {
            metric = quietly { api.usesMetricSizes() } ?: metric
            readSizesNow()
        }
    }

    /**
     * The coordinator's list of every channel (contract v0.10 and v0.14), kept as the sizes, the
     * newest downloads and the subscribers it knows. One request for every channel.
     */
    private suspend fun readSizesNow(): CoordinatorChannelSizes? {
        val read = extras?.let { quietly { it.channelSizes() } }
        hasSizes = read != null
        if (read != null) {
            sizes = read.channels.associateBy { it.channelId }
            val dates =
                read.channels.mapNotNull { c -> c.newestDownload?.let { c.channelId to it } }
            if (dates.isNotEmpty()) newest = dates.toMap()
        }
        return read
    }

    /** Every channel: from the coordinator in one request, else every page from TubeArchivist. */
    private fun readEvery(quiet: Boolean = false) {
        job?.cancel()
        job = scope.launch {
            loadingEvery = !quiet
            if (!quiet) everyError = null
            try {
                metric = quietly { api.usesMetricSizes() } ?: metric
                val fromCoordinator = readSizesNow()
                val channels =
                    fromCoordinator?.channels?.mapNotNull { size ->
                        size.channel?.let { channel ->
                            // The coordinator knows the subscribers where TubeArchivist's copy
                            // has none, or has lost them to a 0 (a kept count, contract v0.13)
                            val subs = size.subscribers
                            val lost =
                                channel.subs == null || (channel.subs == 0L && size.subscribersKept)
                            if (lost && subs != null) channel.copy(subs = subs) else channel
                        }
                    } ?: readAllChannels()
                everyChannel = channels
                // Only TubeArchivist's own list needs its videos read for the order
                if (order == ChannelOrder.NEWEST && newest.isEmpty()) newest = readNewest(channels)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A quiet read keeps what's shown
                if (!quiet || everyChannel == null) everyError = errorText(e)
            } finally {
                loadingEvery = false
            }
        }
    }

    private suspend fun readAllChannels(): List<TaChannel> {
        val channels = mutableListOf<TaChannel>()
        var page = 1
        while (page <= MAX_PAGES) {
            val read = api.getChannels(page = page)
            channels += read.data
            if (!read.hasMore) break
            page++
        }
        return channels.distinctBy { it.id }
    }

    /**
     * When each channel's newest video was downloaded: TubeArchivist's videos newest downloaded
     * first, read until every channel has been met, or after [NEWEST_PAGES] pages; channels not met
     * by then go after the rest, by name.
     */
    private suspend fun readNewest(channels: List<TaChannel>): Map<String, Long> {
        val wanted = channels.map { it.id }.toSet()
        val found = linkedMapOf<String, Long>()
        var page = 1
        while (page <= NEWEST_PAGES && !found.keys.containsAll(wanted)) {
            val read = api.getVideos(page = page, sort = "downloaded", order = "desc")
            read.data.forEach { video ->
                val channel = video.channel?.id ?: return@forEach
                val date = video.dateDownloaded ?: return@forEach
                if (channel !in found) found[channel] = date
            }
            if (read.data.isEmpty() || !read.hasMore) break
            page++
        }
        return found
    }

    private suspend fun <T> quietly(ask: suspend () -> T): T? =
        try {
            ask()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    /** Subscribes to channels by their links. */
    fun subscribe(links: List<String>, onDone: (String) -> Unit) {
        scope.launch {
            val message =
                try {
                    api.subscribeToChannels(links)
                    changes?.changed(Area.CHANNELS)
                    "TubeArchivist is subscribing to the channels"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errorText(e)
                }
            onDone(message)
        }
    }

    companion object {
        private const val MAX_PAGES = 200
        private const val NEWEST_PAGES = 40
    }
}

@Composable
fun ChannelsScreen() {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val model =
        rememberPageModel("channels") { scope ->
            ChannelsModel(app.api, scope, app.coordinatorExtras, app.settings, app.changes)
        }
    // Downloads, subscriptions and unseen counts, from here or any device, as they change
    FollowChanges("channels", Area.CHANNELS) {
        model.refreshQuietly()
        app.seen.refresh()
    }
    var subscribing by remember { mutableStateOf(false) }
    // Each channel's unseen videos, read as the page opens and followed while it's open
    LaunchedEffect(Unit) { app.seen.refresh() }
    val orders = ChannelOrder.entries.filter { it != ChannelOrder.SIZE || model.hasSizes }

    Column(modifier = Modifier.fillMaxSize()) {
        PageBar(
            title = "Channels",
            onBack = null,
            tabs = ChannelsTab.entries.map { it.label },
            selectedTab = model.tab.ordinal,
            onTabSelected = { model.tab = ChannelsTab.entries[it] },
        ) {
            val count =
                if (model.order == ChannelOrder.NAME) {
                    when (model.tab) {
                        ChannelsTab.SUBSCRIBED -> model.subscribed.total
                        ChannelsTab.ALL -> model.all.total
                    }
                } else model.everyChannel?.let { model.ordered(model.tab).size }
            OrderMenu(
                options = orders,
                selected = model.order,
                label = { it.label },
                onSelect = model::orderBy,
                count =
                    count?.let {
                        "${formatNumber(it.toLong())} ${if (it == 1) "channel" else "channels"}"
                    },
            )
            RoundIconButton(
                icon = "ic_plus",
                label = "Subscribe to channels",
                onClick = { subscribing = true },
            )
            RefreshButton(
                onClick = {
                    model.refresh()
                    app.seen.refresh()
                }
            )
        }
        val state = model.grids.getValue(model.tab)
        if (model.order == ChannelOrder.NAME) {
            ChannelGrid(
                list =
                    when (model.tab) {
                        ChannelsTab.SUBSCRIBED -> model.subscribed
                        ChannelsTab.ALL -> model.all
                    },
                state = state,
                emptyText =
                    if (model.tab == ChannelsTab.SUBSCRIBED) "No subscriptions yet"
                    else "No channels yet",
                detail = model::detailOf,
                onClick = { navigator.open(Route.Channel(it)) },
                unseen = app.seen.unseen,
                shown = model::withKept,
            )
        } else {
            OrderedChannelGrid(
                model = model,
                channels = model.ordered(model.tab),
                state = state,
                onClick = { navigator.open(Route.Channel(it)) },
            )
        }
    }

    if (subscribing) {
        TextInputDialog(
            title = "Subscribe to channels",
            label = "Links, one per line",
            confirmLabel = "Subscribe",
            multiLine = true,
            onConfirm = { text ->
                val links = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (links.isNotEmpty()) model.subscribe(links, navigator::message)
            },
            onDismiss = { subscribing = false },
        )
    }
}

@Composable
private fun ChannelGrid(
    list: PagedList<TaChannel>,
    state: LazyGridState,
    emptyText: String,
    detail: (TaChannel) -> String?,
    onClick: (String) -> Unit,
    unseen: Map<String, Int> = emptyMap(),
    shown: (TaChannel) -> TaChannel = { it },
) {
    LoadMoreEffect(state) { list.loadMore() }
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Adaptive(minSize = 170.dp),
            contentPadding =
                PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(Spacings.medium),
            verticalArrangement = Arrangement.spacedBy(Spacings.small),
        ) {
            items(list.items, key = { it.id }) { channel ->
                ChannelItem(
                    channel = shown(channel),
                    onClick = { onClick(channel.id) },
                    detail = detail(channel),
                    unseen = unseen[channel.id],
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) { ListFooter(list, emptyText = emptyText) }
        }
        GridScrollbar(state)
    }
}

// Every channel at once, in the order picked
@Composable
private fun OrderedChannelGrid(
    model: ChannelsModel,
    channels: List<TaChannel>,
    state: LazyGridState,
    onClick: (String) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = state,
            columns = GridCells.Adaptive(minSize = 170.dp),
            contentPadding =
                PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(Spacings.medium),
            verticalArrangement = Arrangement.spacedBy(Spacings.small),
        ) {
            items(channels, key = { it.id }) { channel ->
                ChannelItem(
                    channel = channel,
                    onClick = { onClick(channel.id) },
                    detail = model.detailOf(channel),
                    unseen = LocalApp.current.seen.unseen[channel.id],
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(Spacings.large), Alignment.Center) {
                    when {
                        model.loadingEvery -> CircularProgressIndicator()
                        model.everyError != null ->
                            Text(
                                model.everyError.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                            )
                        channels.isEmpty() ->
                            Text(
                                if (model.tab == ChannelsTab.SUBSCRIBED) "No subscriptions yet"
                                else "No channels yet",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                    }
                }
            }
        }
        GridScrollbar(state)
    }
}

/** Asks for some text, such as links to subscribe to or a playlist's name. */
@Composable
fun TextInputDialog(
    title: String,
    label: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    multiLine: Boolean = false,
    initial: String = "",
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(label) },
                    singleLine = !multiLine,
                    minLines = if (multiLine) 4 else 1,
                    modifier =
                        Modifier.fillMaxWidth().heightIn(min = if (multiLine) 120.dp else 0.dp),
                )
                Spacer(Modifier.height(Spacings.small))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(text)
                    onDismiss()
                }
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// "3 Dec", from an ISO time
private fun shortDate(iso: String): String = runCatching {
    java.time.OffsetDateTime.parse(iso)
        .format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH))
}
    .getOrDefault(iso.take(10))
