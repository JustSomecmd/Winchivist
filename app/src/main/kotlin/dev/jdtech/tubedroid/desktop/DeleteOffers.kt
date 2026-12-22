package dev.jdtech.tubedroid.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorWatchedRule
import dev.jdtech.tubedroid.desktop.player.PlayItem
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.Spacings
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The question, once something downloaded on this PC has been watched, of whether to delete its
 * download (the shared setting `offer_delete_downloads`). Asked when it ends, or when it's left
 * once it counts as watched: by the coordinator's rule for TubeArchivist's videos, by the archive's
 * for JRWI episodes. Once a run for each download; the questions wait in turn until answered.
 */
class DeleteOffers(private val app: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val asked = mutableSetOf<String>()

    /**
     * A download to ask about: its title, and the page of what it is, worked out while the download
     * is still there so a click opens it after a delete too. [deleted] once it's gone.
     */
    data class Offer(
        val keptId: String,
        val title: String,
        val route: Route?,
        val deleted: Boolean = false,
    )

    /** The questions waiting, the first one showing. */
    var offers by mutableStateOf<List<Offer>>(emptyList())
        private set

    internal fun ended(item: PlayItem) {
        scope.launch { offerFor(item) }
    }

    /** [item] is left at [seconds] of [duration]: asked about when that counts as watched. */
    internal fun left(item: PlayItem?, seconds: Double, duration: Double) {
        if (item == null || duration <= 0 || seconds <= 0) return
        scope.launch { if (watched(item, seconds, duration)) offerFor(item) }
    }

    fun delete(offer: Offer) {
        app.downloads.remove(offer.keptId)
        val gone = offer.copy(deleted = true)
        offers = offers.map { if (it.keptId == offer.keptId) gone else it }
        scope.launch {
            delay(DELETED_SHOWN_MS)
            offers = offers.filter { it.keptId != offer.keptId }
        }
    }

    fun keep(offer: Offer) {
        offers = offers.filter { it.keptId != offer.keptId }
    }

    private suspend fun watched(item: PlayItem, seconds: Double, duration: Double): Boolean {
        val rule =
            try {
                if (item.jrwi != null) {
                    CoordinatorWatchedRule(
                        leftSeconds = app.jrwi.watchedLeft() ?: DEFAULT_LEFT_SECONDS,
                        shortPercent = JRWI_SHORT_PERCENT,
                    )
                } else {
                    app.coordinator.api.watchedRule() ?: CoordinatorWatchedRule()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CoordinatorWatchedRule()
            }
        return rule.isWatched((seconds * 1000).toLong(), (duration * 1000).toLong())
    }

    private fun offerFor(item: PlayItem) {
        if (!app.settings.offerDeleteDownloads) return
        val kept = keptFor(item) ?: return
        if (!asked.add(kept.id)) return
        offers = offers + Offer(kept.id, kept.title, item.route ?: kept.route)
    }

    // The download on this PC of what played: TubeArchivist's video, or the archive's episode in
    // the version that played
    private fun keptFor(item: PlayItem): Kept? {
        val episode = item.jrwi
        return if (episode == null) {
            app.downloads.onThisPc(Kept.TUBEARCHIVIST).firstOrNull { it.id == item.id }
        } else {
            val ids = setOfNotNull(episode.itemId, episode.id)
            app.downloads.onThisPc(Kept.JRWI).firstOrNull {
                it.episode?.item in ids && it.audio == item.jrwiAudio
            }
                // A JRWI episode played through its TubeArchivist copy
                ?: app.downloads.onThisPc(Kept.TUBEARCHIVIST).firstOrNull { it.id == item.id }
        }
    }

    private companion object {
        const val DELETED_SHOWN_MS = 1_600L
        const val DEFAULT_LEFT_SECONDS = 120.0
        const val JRWI_SHORT_PERCENT = 5.0
    }
}

/**
 * The first waiting question: "Delete the download?" with Delete and Keep. A click away from the
 * buttons opens the page of what it's about. Once deleted, it narrows to "Download deleted" with a
 * tick for a moment.
 */
@Composable
fun DeleteOfferCard(modifier: Modifier = Modifier) {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val offers = app.deleteOffers
    val offer = offers.offers.firstOrNull()
    AnimatedVisibility(
        visible = offer != null,
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        val shown = offer ?: return@AnimatedVisibility
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
            modifier =
                Modifier.widthIn(max = 420.dp).clickable(enabled = shown.route != null) {
                    shown.route?.let(navigator::open)
                },
        ) {
            if (shown.deleted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacings.small),
                    modifier = Modifier.padding(Spacings.medium),
                ) {
                    AppIcon(
                        name = "ic_check",
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text("Download deleted", style = MaterialTheme.typography.titleSmall)
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(Spacings.small),
                    modifier = Modifier.padding(Spacings.medium),
                ) {
                    Text("Delete the download?", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "You've watched ${shown.title}. It's still on this PC.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Spacings.small),
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        TextButton(onClick = { offers.keep(shown) }) { Text("Keep") }
                        FilledTonalButton(onClick = { offers.delete(shown) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}
