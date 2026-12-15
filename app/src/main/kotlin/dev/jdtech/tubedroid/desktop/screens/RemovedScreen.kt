package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.tubearchivist.TaApi
import dev.jdtech.jellyfin.tubearchivist.TaPage
import dev.jdtech.jellyfin.tubearchivist.TaPaginate
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalCanGoBack
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.PageBar
import dev.jdtech.tubedroid.desktop.ui.PagePadding
import dev.jdtech.tubedroid.desktop.ui.PagedList
import dev.jdtech.tubedroid.desktop.ui.formatNumber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

/**
 * Every video TubeArchivist marks as removed from YouTube (`active` false), newest published first.
 *
 * With the media coordinator listing `removed_list` and having read the list whole (contract v0.7),
 * it comes from there, 100 a page. Otherwise TubeArchivist is asked itself: its video list has no
 * filter for `active`, and its search (`video: active:no`) gives 30 at most in no set order, so the
 * search comes first, and when the video stats count more, the whole list is gone through page by
 * page, newest published first, for the rest.
 */
class RemovedModel(
    private val api: TaApi,
    private val coordinator: Coordinator,
    scope: CoroutineScope,
) {
    /** How many there are, from the coordinator or TubeArchivist's stats, once known. */
    var count by mutableStateOf<Int?>(null)
        private set

    /** While TubeArchivist's list is gone through: how many videos are looked at, of how many. */
    var looking by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    // Whether the coordinator's list is being read, settled with the first page
    private var fromCoordinator = false
    private var listPage = 0
    private var listDone = false
    private val found = LinkedHashSet<String>()

    val videos = PagedList(scope, key = TaVideo::youtubeId) { page -> page(page) }

    val gridState = LazyGridState()

    init {
        videos.loadMore()
    }

    fun refresh() = videos.reload()

    private suspend fun page(page: Int): TaPage<TaVideo> {
        if (page == 1) {
            fromCoordinator = false
            listPage = 0
            listDone = false
            found.clear()
            looking = null
            fromCoordinator()?.let {
                fromCoordinator = true
                return it
            }
            return searched()
        }
        return if (fromCoordinator) fromCoordinator(page) ?: done(page) else walked(page)
    }

    // The coordinator's list, while it has read it whole; null when it can't give it
    private suspend fun fromCoordinator(page: Int = 1): TaPage<TaVideo>? {
        if (!coordinator.has(CoordinatorFeature.REMOVED_LIST)) return null
        val answer =
            try {
                coordinator.api.getRemoved(page = page, size = PAGE_SIZE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (page == 1) return null else throw e
            }
        // Not read whole yet: TubeArchivist is asked itself
        if (page == 1 && answer.indexed == null) return null
        count = answer.total
        return TaPage(
            answer.videos,
            TaPaginate(
                currentPage = page,
                lastPage = if (answer.more) page + 1 else page,
                totalHits = answer.total,
            ),
        )
    }

    // TubeArchivist's search, and whether the list has to be gone through for more
    private suspend fun searched(): TaPage<TaVideo> {
        val stats =
            try {
                api.getVideoStats().inactive?.count?.toInt()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        val results =
            api.search(SEARCH)
                .videos
                .filter { it.active == false }
                .sortedByDescending { it.published.orEmpty() }
        found += results.map { it.youtubeId }
        count = stats ?: results.size
        val more = if (stats != null) stats > found.size else results.size >= SEARCH_MOST
        if (!more) listDone = true
        return TaPage(results, TaPaginate(1, if (more) 2 else 1, count ?: results.size))
    }

    // The next few pages of the whole list, newest published first, keeping the removed ones
    private suspend fun walked(page: Int): TaPage<TaVideo> {
        val more = mutableListOf<TaVideo>()
        var read = 0
        // A few pages at a time, and on until one is found, so each load shows something new
        while (!listDone && (read < PAGES_AT_ONCE || more.isEmpty())) {
            val next = api.getVideos(page = listPage + 1, sort = "published", order = "desc")
            listPage += 1
            read += 1
            more += next.data.filter { it.active == false && found.add(it.youtubeId) }
            val paginate = next.paginate
            val total = paginate?.totalHits ?: 0
            looking = (listPage * next.data.size.coerceAtLeast(1)).coerceAtMost(total) to total
            if (!next.hasMore || count?.let { found.size >= it } == true) listDone = true
        }
        if (listDone) looking = null
        return TaPage(more, TaPaginate(page, if (listDone) page else page + 1, count ?: 0))
    }

    private fun done(page: Int) = TaPage<TaVideo>(emptyList(), TaPaginate(page, page, count ?: 0))

    companion object {
        private const val PAGE_SIZE = 100
        private const val SEARCH = "video: active:no"
        // TubeArchivist's search gives no more than this
        private const val SEARCH_MOST = 30
        private const val PAGES_AT_ONCE = 4
    }
}

@Composable
fun RemovedScreen() {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val canGoBack = LocalCanGoBack.current
    val model =
        rememberPageModel("removed") { scope -> RemovedModel(app.api, app.coordinator, scope) }
    // Going through the whole list goes on by itself until it has them all, as a page that adds
    // a few may not be scrolled to its end again
    LaunchedEffect(model.videos.loading, model.videos.endReached, model.looking) {
        val list = model.videos
        if (!list.loading && !list.endReached && list.error == null && model.looking != null) {
            list.loadMore()
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        PageBar(title = "Removed from YouTube", onBack = if (canGoBack) navigator::back else null) {
            RefreshButton(onClick = model::refresh)
        }
        Column(modifier = Modifier.padding(horizontal = PagePadding).padding(bottom = 8.dp)) {
            model.count?.let {
                Text(
                    text =
                        if (it == 1) "1 video TubeArchivist has that YouTube no longer does"
                        else
                            "${formatNumber(it.toLong())} videos TubeArchivist has that YouTube no longer does",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            model.looking?.let { (looked, of) ->
                Text(
                    text =
                        "Looking through every video for the rest: ${formatNumber(looked.toLong())} of " +
                            formatNumber(of.toLong()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                LinearProgressIndicator(
                    progress = { if (of > 0) looked.toFloat() / of else 0f },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
        VideoGrid(
            videos = model.videos,
            state = model.gridState,
            emptyText = "Nothing in TubeArchivist is marked as removed from YouTube",
            onClick = { navigator.open(Route.Video(it)) },
        )
    }
}
