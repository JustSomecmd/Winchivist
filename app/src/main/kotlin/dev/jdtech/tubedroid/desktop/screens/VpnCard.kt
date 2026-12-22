package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorVpn
import dev.jdtech.jellyfin.coordinator.CoordinatorVpnAddress
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.LocalNavigator
import dev.jdtech.tubedroid.desktop.coordinator.Coordinator
import dev.jdtech.tubedroid.desktop.coordinator.LiveUpdates
import dev.jdtech.tubedroid.desktop.rememberPageModel
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.relativeDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * TubeArchivist's VPN as the coordinator tells it (contract v0.16, feature `vpn_switch`): where it
 * leaves to the internet from, its last new server, and a way to pick a new one.
 */
internal class VpnModel(private val coordinator: Coordinator, private val scope: CoroutineScope) {
    var offered by mutableStateOf(false)
        private set

    var vpn by mutableStateOf<CoordinatorVpn?>(null)
        private set

    var switching by mutableStateOf(false)
        private set

    private var watch: Job? = null

    /** Whether the coordinator can do it, then the VPN as it is now. */
    suspend fun read() {
        offered = coordinator.has(CoordinatorFeature.VPN_SWITCH)
        if (!offered) return
        quietly { coordinator.api.getVpn() }?.let { vpn = it }
    }

    /**
     * Follows `vpn_server_changed` from the coordinator's stream, and reads the VPN again once a
     * minute while the page shows.
     */
    suspend fun follow(live: LiveUpdates): Unit = coroutineScope {
        read()
        launch {
            while (true) {
                delay(MINUTE_MS)
                if (!switching) read()
            }
        }
        live.coordinatorEvents.collect { event ->
            if (event.type == CoordinatorEventType.VPN_SERVER_CHANGED && !switching) read()
        }
    }

    /**
     * Asks for a new server, then the VPN every 3 seconds until it's done (2 minutes at most), and
     * says where it landed.
     */
    fun switch(onMessage: (String) -> Unit) {
        if (switching) return
        watch?.cancel()
        watch = scope.launch {
            switching = true
            try {
                val before = vpn?.address?.publicIp
                val started = coordinator.api.switchVpn()
                if (!started) onMessage("A new VPN server is already being picked")
                else onMessage("Picking a new VPN server…")
                var done: CoordinatorVpn? = null
                for (step in 0 until WATCH_STEPS) {
                    delay(WATCH_MS)
                    val now = quietly { coordinator.api.getVpn() } ?: continue
                    vpn = now
                    if (!now.switching && now.address != null) {
                        done = now
                        break
                    }
                }
                when {
                    done == null -> onMessage("The VPN is still picking a server")
                    done.error != null -> onMessage("The VPN couldn't switch: ${done.error}")
                    done.address?.publicIp == before || done.last?.sameAddress == true ->
                        onMessage("The VPN came back on the same address")
                    else -> onMessage("The VPN is now in ${placeOf(done.address)}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage("Couldn't ask for a new VPN server: ${e.message ?: "no answer"}")
            } finally {
                switching = false
            }
        }
    }

    private suspend fun <T> quietly(read: suspend () -> T): T? =
        try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val WATCH_MS = 3_000L
        const val WATCH_STEPS = 40
    }
}

/** "City, Country (address)", or what of it is known. */
internal fun placeOf(address: CoordinatorVpnAddress?): String {
    if (address == null) return "an unknown place"
    val place = listOfNotNull(address.city, address.country).joinToString(", ")
    return when {
        place.isEmpty() -> address.publicIp ?: "an unknown place"
        address.publicIp != null -> "$place (${address.publicIp})"
        else -> place
    }
}

/** The VPN's line and New VPN server, over TubeArchivist's download queue. */
@Composable
internal fun VpnCard() {
    val app = LocalApp.current
    val navigator = LocalNavigator.current
    val model = rememberPageModel("vpn") { scope -> VpnModel(app.coordinator, scope) }
    LaunchedEffect(Unit) { model.follow(app.live) }
    if (!model.offered) return
    val vpn = model.vpn
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(Spacings.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacings.medium),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text =
                        when {
                            model.switching || vpn?.switching == true -> "Picking a new VPN server…"
                            vpn?.address != null -> "VPN in ${placeOf(vpn.address)}"
                            vpn?.error != null -> "VPN: ${vpn.error}"
                            else -> "VPN"
                        },
                    style = MaterialTheme.typography.titleSmall,
                )
                vpn?.last?.let { last ->
                    Text(
                        text =
                            listOfNotNull(
                                    relativeDate(last.at)?.let { "New server $it" }
                                        ?: "Last new server",
                                    last.why?.let { "($it)" },
                                    last.by?.let { "by $it" },
                                )
                                .joinToString(" "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FilledTonalButton(
                onClick = { model.switch(navigator::message) },
                enabled = !model.switching && vpn?.switching != true,
            ) {
                if (model.switching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text("New VPN server")
                }
            }
        }
    }
}
