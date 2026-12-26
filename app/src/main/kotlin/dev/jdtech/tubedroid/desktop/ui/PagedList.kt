package dev.jdtech.tubedroid.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.jdtech.jellyfin.tubearchivist.TaPage
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A list TubeArchivist sends a page at a time, loading the next page when asked. */
class PagedList<T>(
    private val scope: CoroutineScope,
    private val key: (T) -> String,
    private val load: suspend (page: Int) -> TaPage<T>,
) {
    var items by mutableStateOf<List<T>>(emptyList())
        private set

    var loading by mutableStateOf(false)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var endReached by mutableStateOf(false)
        private set

    /** How many there are in all, as TubeArchivist counts them, once the first page is in. */
    var total by mutableStateOf<Int?>(null)
        private set

    private var page = 0
    private var job: Job? = null

    /** How many pages are shown, which a quiet refresh reads again. */
    val pagesShown: Int
        get() = page

    fun loadMore() {
        if (loading || endReached) return
        loading = true
        error = null
        job = scope.launch {
            try {
                val next = load(page + 1)
                page += 1
                items = (items + next.data).distinctBy(key)
                endReached = !next.hasMore
                next.paginate?.let { total = it.totalHits }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
            } finally {
                loading = false
            }
        }
    }

    /**
     * Asks again for the pages shown, without showing that it does, and puts them in place only
     * when something in them changed (an item added, taken out, or marked): for a list that changes
     * on the server by other hands, such as TubeArchivist's download queue. Nothing happens while a
     * page is loading.
     */
    suspend fun refreshQuietly() {
        if (loading) return
        // A first page that failed is asked for again, so a page come back to doesn't stay empty
        if (page == 0) {
            if (error != null) loadMore()
            return
        }
        val fresh = mutableListOf<T>()
        var read = 0
        var more = false
        var count: Int? = null
        for (number in 1..page) {
            val next = load(number)
            if (number == 1) count = next.paginate?.totalHits
            fresh += next.data
            read = number
            more = next.hasMore
            if (!more) break
        }
        // A page was asked for meanwhile: what it brings is newer
        if (loading) return
        val shown = fresh.distinctBy(key)
        if (shown == items && count == total) return
        items = shown
        page = read
        endReached = !more
        total = count
    }

    /** Starts again from the first page, keeping what's shown until it arrives. */
    fun reload() {
        job?.cancel()
        loading = false
        page = 0
        endReached = false
        val previous = items
        loading = true
        error = null
        job = scope.launch {
            try {
                val first = load(1)
                page = 1
                items = first.data.distinctBy(key)
                endReached = !first.hasMore
                total = first.paginate?.totalHits
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                items = previous
                error = errorText(e)
            } finally {
                loading = false
            }
        }
    }
}
