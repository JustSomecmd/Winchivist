package dev.jdtech.tubedroid.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.coordinator.Holdings

/**
 * "Also downloaded on Pixel (video)": the other devices that have this downloaded, as the
 * coordinator says (contract v0.9). Asked once as the page opens; nothing shows without the
 * coordinator, or with no other device.
 */
@Composable
fun AlsoDownloadedOn(
    youtubeId: String? = null,
    jellyfinId: String? = null,
    jrwiItem: Long? = null,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
) {
    val app = LocalApp.current
    var text by remember(youtubeId, jellyfinId, jrwiItem) { mutableStateOf<String?>(null) }
    LaunchedEffect(youtubeId, jellyfinId, jrwiItem) {
        if (youtubeId == null && jellyfinId == null && jrwiItem == null) return@LaunchedEffect
        val holders =
            app.holdings.elsewhere(youtubeId, jellyfinId, jrwiItem) ?: return@LaunchedEffect
        text = Holdings.alsoOn(holders, episode = jrwiItem != null)
    }
    val shown = text ?: return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AppIcon(
            "ic_download",
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(16.dp),
        )
        Text(text = shown, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}
