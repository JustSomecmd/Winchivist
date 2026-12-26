package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.tubearchivist.TaPlaylist
import dev.jdtech.jellyfin.tubearchivist.TaVideo
import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.ui.ItemAction
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.errorText
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The name both apps and the coordinator find Watch Later by. */
const val WATCH_LATER = "Watch Later"

/**
 * Saving videos to a playlist from anywhere: the menu of every video card and row asks, and one
 * dialog over the window answers ([PlaylistPickerDialog]).
 */
class PlaylistPicker(private val app: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The videos being saved, while the dialog shows. */
    var videoIds by mutableStateOf<List<String>?>(null)
        private set

    /** What the dialog says it's saving: a video's title, or "12 videos". */
    var what by mutableStateOf("")
        private set

    fun pick(videoIds: List<String>, what: String) {
        if (videoIds.isEmpty()) return
        this.videoIds = videoIds
        this.what = what
    }

    fun close() {
        videoIds = null
    }

    /** TubeArchivist's own playlists, Watch Later first, to save to. */
    suspend fun ownPlaylists(): List<TaPlaylist> {
        val read =
            if (app.coordinator.has(CoordinatorFeature.PLAYLISTS)) {
                try {
                    app.coordinator.api.getPlaylists(type = "custom")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } else null
        return (read ?: app.api.getPlaylists(type = "custom").data).sortedWith(
            compareBy({ it.name != WATCH_LATER }, { it.name.lowercase() })
        )
    }

    /** Saves [videoIds] to Watch Later, made with them when there's none yet. */
    fun saveToWatchLater(videoIds: List<String>, onMessage: (String) -> Unit) {
        scope.launch {
            try {
                val watchLater = ownPlaylists().firstOrNull { it.name == WATCH_LATER }
                val done =
                    if (watchLater != null) app.playlists.add(watchLater.id, videoIds)
                    else app.playlists.make(WATCH_LATER, videoIds)
                if (watchLater == null) app.coordinator.watchLaterChanged(WATCH_LATER)
                onMessage(done.message ?: "Saved to $WATCH_LATER")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("Couldn't save it: ${errorText(e)}")
            }
        }
    }
}

/** The menu every video has: saving it to Watch Later or a playlist. */
@Composable
fun videoActions(video: TaVideo): List<ItemAction> {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    if (!app.api.isConfigured) return emptyList()
    return listOf(
        ItemAction("Save to $WATCH_LATER") {
            app.picker.saveToWatchLater(listOf(video.youtubeId), navigator::message)
        },
        ItemAction("Save to playlist…") { app.picker.pick(listOf(video.youtubeId), video.title) },
    )
}

/** The dialog that saves the picked videos to one of TubeArchivist's own playlists, or a new one. */
@Composable
fun PlaylistPickerDialog() {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val picker = app.picker
    val ids = picker.videoIds ?: return
    val scope = rememberCoroutineScope()
    var playlists by remember(ids) { mutableStateOf<List<TaPlaylist>?>(null) }
    var error by remember(ids) { mutableStateOf<String?>(null) }
    var name by remember(ids) { mutableStateOf("") }
    var saving by remember(ids) { mutableStateOf(false) }
    LaunchedEffect(ids) {
        try {
            playlists = picker.ownPlaylists()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = errorText(e)
        }
    }

    fun save(into: TaPlaylist?) {
        saving = true
        scope.launch {
            try {
                val done =
                    if (into != null) app.playlists.add(into.id, ids)
                    else app.playlists.make(name.trim(), ids)
                navigator.message(
                    done.message ?: "Saved to ${into?.name ?: done.playlist?.name ?: name.trim()}"
                )
                picker.close()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = picker::close,
        title = { Text("Save to a playlist") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacings.small)) {
                Text(
                    text = picker.what,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val shown = playlists
                when {
                    error != null ->
                        Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    shown == null ->
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                    else ->
                        LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                            items(shown, key = { it.id }) { playlist ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .clickable(enabled = !saving) { save(playlist) }
                                            .padding(vertical = Spacings.small),
                                ) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${playlist.videoCount}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Or a new playlist") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { save(null) }, enabled = !saving && name.isNotBlank()) {
                Text("Make it")
            }
        },
        dismissButton = { TextButton(onClick = picker::close) { Text("Cancel") } },
    )
}
