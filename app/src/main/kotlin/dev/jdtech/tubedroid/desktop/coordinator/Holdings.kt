package dev.jdtech.tubedroid.desktop.coordinator

import androidx.compose.runtime.snapshotFlow
import dev.jdtech.jellyfin.coordinator.CoordinatorEvent
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorHeldHandOver
import dev.jdtech.jellyfin.coordinator.CoordinatorHolder
import dev.jdtech.jellyfin.coordinator.CoordinatorHoldings
import dev.jdtech.jellyfin.coordinator.CoordinatorJrwiHolding
import dev.jdtech.jellyfin.jrwi.JrwiItem
import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.Downloads
import dev.jdtech.tubedroid.desktop.Kept
import dev.jdtech.tubedroid.desktop.jrwi.saveJrwiFile
import java.io.File
import java.net.URLDecoder
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Downloads across devices, the coordinator's phase 6 (contract v0.9):
 * - tells the coordinator what this PC holds, at the start and a few seconds after a download is
 *   finished or taken off;
 * - swaps an archived video for TubeArchivist's copy once the archiver hands it over, when the
 *   coordinator says so, and by looking every archived download up now and then;
 * - fetches a changed transcript again for the downloads that keep it, when the coordinator says;
 * - says which other devices have something downloaded, for its page.
 *
 * Without a coordinator, or one that doesn't list `holdings`, only the look-ups run, once a day.
 */
class Holdings(private val app: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    /** What the page renders show as held on other devices, with no coordinator to ask. */
    @Volatile var shownForPreview: List<CoordinatorHolder>? = null

    /** The list last sent, with the coordinator it went to. */
    private var sent: Pair<String, CoordinatorHoldings>? = null

    /** Starts it all, once. Not for the page renders, which have no servers. */
    fun start(events: Flow<CoordinatorEvent>) {
        if (started) return
        started = true
        scope.launch { events.collect { event -> take(event) } }
        scope.launch {
            delay(START_AFTER_MS)
            // A new list waits a few seconds, so a season's downloads finishing go as one
            var first = true
            snapshotFlow { whatsHeld() }
                .distinctUntilChanged()
                .collectLatest { held ->
                    if (!first) delay(SETTLE_MS)
                    first = false
                    while (!send(held)) delay(TRY_AGAIN_MS)
                }
        }
        scope.launch {
            delay(LOOK_AFTER_MS)
            while (true) {
                lookUpHandOvers()
                delay(LOOK_AGAIN_MS)
            }
        }
    }

    /** What's whole on this PC, as the coordinator takes it. */
    private fun whatsHeld(): CoordinatorHoldings {
        val whole = app.downloads.all().filter { it.whole }
        val jrwi =
            whole
                .filter { it.service == Kept.JRWI }
                .mapNotNull { kept ->
                    val episode = kept.episode ?: return@mapNotNull null
                    val post = episode.post ?: return@mapNotNull null
                    CoordinatorJrwiHolding(
                        itemId = episode.item,
                        postId = post,
                        kind =
                            if (kept.audio) CoordinatorJrwiHolding.AUDIO
                            else CoordinatorJrwiHolding.VIDEO,
                    )
                }
                .distinct()
                .sortedWith(compareBy({ it.itemId }, { it.kind }))
        val youtube = whole.filter { it.service == Kept.TUBEARCHIVIST }.map { it.id }.sorted()
        // Jellyfin's own movies and episodes are only saved, not kept track of
        return CoordinatorHoldings(jrwi = jrwi, youtubeIds = youtube)
    }

    /**
     * Sends [held] when the coordinator hasn't had it from this session. Returns false when it
     * should be tried again: no answer, or the archive's posts still to be looked up.
     */
    private suspend fun send(held: CoordinatorHoldings): Boolean {
        val coordinator = app.coordinator
        if (!coordinator.isConfigured) return true
        val address = app.settings.coordinatorUrl.orEmpty()
        if (sent == address to held) return true
        // Downloads from before posts were kept are looked up first, and the list goes again then
        val missing = app.downloads.all().count { it.whole && missingPost(it) }
        if (missing > 0) fillInPosts()
        return try {
            if (!coordinator.has(CoordinatorFeature.HOLDINGS)) return true
            coordinator.api.putHoldings(held)
            sent = address to held
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            System.err.println("Couldn't tell the coordinator what's downloaded: $e")
            false
        }
    }

    private fun missingPost(kept: Kept): Boolean =
        kept.service == Kept.JRWI && kept.episode != null && kept.episode?.post == null

    /** Looks up the archive's post of downloads from before it was kept with them. */
    private suspend fun fillInPosts() {
        val jrwi = app.jrwi.api
        if (!jrwi.isConfigured) return
        app.downloads.all().filter(::missingPost).forEach { kept ->
            val item = quietly { jrwi.getItem(kept.episode!!.item) } ?: return
            val post = if (kept.audio) item.audio?.postId else archivedPost(item)
            post?.let { app.downloads.notePost(kept.id, it) }
        }
    }

    /** The archived video's post, which the item names as deleted once it's handed over. */
    private fun archivedPost(item: JrwiItem): Long? {
        val video = item.video ?: return null
        return if (video.isYoutube) video.handedOver?.postId else video.postId
    }

    private suspend fun take(event: CoordinatorEvent) {
        event.heldHandOver?.let { handOver(it) }
        event.heldTranscripts?.let { changed ->
            refreshTranscripts(changed.itemIds.ifEmpty { changed.items.map { it.itemId } })
        }
    }

    /** The coordinator says an archived video this PC holds was handed over. */
    private suspend fun handOver(told: CoordinatorHeldHandOver) {
        val held =
            app.downloads.all().filter {
                it.service == Kept.JRWI &&
                    !it.audio &&
                    it.episode?.item == told.itemId &&
                    (told.postId == null ||
                        it.episode?.post == null ||
                        it.episode?.post == told.postId)
            }
        if (held.isEmpty()) return
        val youtubeId =
            told.youtubeId
                ?: quietly { app.jrwi.api.getItem(told.itemId) }
                    ?.video
                    ?.takeIf { it.isYoutube }
                    ?.youtubeId
                ?: return
        // It names a file and a TubeArchivist address, so it has to be a video ID
        if (!isYoutubeId(youtubeId)) return
        held.forEach { app.downloads.handOver(it.id, youtubeId) }
    }

    /**
     * Looks up every archived video on this PC, for hand-overs the coordinator didn't tell of: once
     * a day, or once a week while the coordinator tells of them.
     */
    private suspend fun lookUpHandOvers() {
        val jrwi = app.jrwi.api
        if (!jrwi.isConfigured || !app.api.isConfigured) return
        val every = if (app.coordinator.has(CoordinatorFeature.HOLDINGS)) WEEK_MS else DAY_MS
        val last = app.settings.handOversChecked?.toLongOrNull() ?: 0L
        if (System.currentTimeMillis() - last < every) return
        val archived =
            app.downloads.all().filter {
                it.service == Kept.JRWI && !it.audio && it.episode != null && it.replacedBy == null
            }
        for (kept in archived) {
            val item = quietly { jrwi.getItem(kept.episode!!.item) } ?: return
            val video = item.video ?: continue
            val youtubeId = video.youtubeId
            if (video.isYoutube && isYoutubeId(youtubeId)) {
                app.downloads.handOver(kept.id, youtubeId!!)
            }
        }
        app.settings.handOversChecked = System.currentTimeMillis().toString()
    }

    /** Fetches again the transcripts kept with the downloads of [items]. */
    private suspend fun refreshTranscripts(items: List<Long>) {
        val wanted = items.toSet()
        app.downloads
            .all()
            .filter { it.whole && it.episode?.item in wanted }
            .forEach { kept ->
                val transcript = app.pages.refreshTranscript(kept) ?: return@forEach
                transcript.document?.let { document -> refreshDocument(kept, document) }
            }
    }

    /**
     * The transcript's PDF again, where the download kept the post's files and it's among them, in
     * the same place.
     */
    private suspend fun refreshDocument(kept: Kept, document: String) {
        if (kept.files.isEmpty()) return
        val episode = kept.episode ?: return
        val root = File(app.settings.downloadFolder)
        val folder = Downloads.fileIn(root, kept.files.first())?.parentFile ?: return
        val file =
            quietly { app.jrwi.api.getItemFiles(episode.item) }
                ?.firstOrNull { it.url != null && samePath(it.url!!, document) } ?: return
        val name = Downloads.safeName(file.name)
        val path = Downloads.pathIn(root, File(folder, name)) ?: return
        if (path !in kept.files) return
        saveJrwiFile(
            app = app,
            name = file.name,
            address = file.url!!,
            folder = folder,
            title = "${file.name} · ${kept.title}",
            route = kept.route,
        )
    }

    private fun samePath(a: String, b: String): Boolean = plainPath(a) == plainPath(b)

    private fun plainPath(address: String): String {
        val path = address.substringBefore('?').substringBefore('#')
        val local =
            if ("://" in path) "/" + path.substringAfter("://").substringAfter('/') else path
        return runCatching { URLDecoder.decode(local.replace("+", "%2B"), "UTF-8") }
            .getOrDefault(local)
    }

    /**
     * The other devices that have downloaded a thing, for its page: a TubeArchivist video by
     * [youtubeId], a Jellyfin item by [jellyfinId], or an archive's episode by [jrwiItem] (with its
     * YouTube upload as [youtubeId] too, held as its video). Null when the coordinator can't say.
     */
    suspend fun elsewhere(
        youtubeId: String? = null,
        jellyfinId: String? = null,
        jrwiItem: Long? = null,
    ): List<CoordinatorHolder>? = quietly {
        shownForPreview?.let {
            return@quietly it
        }
        val coordinator = app.coordinator
        if (!coordinator.has(CoordinatorFeature.HOLDINGS)) return@quietly null
        val answers =
            coordinator.api.getHeldElsewhere(
                youtubeIds = listOfNotNull(youtubeId),
                jellyfinIds = listOfNotNull(jellyfinId),
                jrwiItems = listOfNotNull(jrwiItem),
            )
        val byDevice = linkedMapOf<String, CoordinatorHolder>()
        answers.forEach { answer ->
            // On an episode's page, its YouTube upload held elsewhere is its video
            val asVideo = jrwiItem != null && answer.target.youtubeId != null
            answer.devices.forEach { holder ->
                val kinds = if (asVideo) listOf(CoordinatorJrwiHolding.VIDEO) else holder.kinds
                val before = byDevice[holder.device]
                byDevice[holder.device] =
                    before?.copy(kinds = (before.kinds + kinds).distinct())
                        ?: holder.copy(kinds = kinds)
            }
        }
        byDevice.values.toList()
    }

    private suspend fun <T> quietly(ask: suspend () -> T?): T? =
        try {
            withContext(Dispatchers.IO) { ask() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    companion object {
        private const val START_AFTER_MS = 6_000L
        private const val SETTLE_MS = 5_000L
        private const val TRY_AGAIN_MS = 60_000L
        private const val LOOK_AFTER_MS = 30_000L
        private const val LOOK_AGAIN_MS = 60 * 60_000L
        private const val DAY_MS = 24 * 60 * 60_000L
        private const val WEEK_MS = 7 * DAY_MS

        /**
         * "Also downloaded on Pixel (video), Desktop": [holders] by name, with the version where a
         * device has one of an episode's two. Null for none.
         */
        fun alsoOn(holders: List<CoordinatorHolder>, episode: Boolean): String? {
            if (holders.isEmpty()) return null
            val names =
                holders.joinToString(", ") { holder ->
                    val kind = holder.kinds.singleOrNull()?.takeIf { episode }
                    if (kind != null) "${holder.device} ($kind)" else holder.device
                }
            return "Also downloaded on $names"
        }
    }
}
