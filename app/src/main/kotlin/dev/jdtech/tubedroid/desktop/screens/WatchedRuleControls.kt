package dev.jdtech.tubedroid.desktop.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.KeyboardType
import dev.jdtech.jellyfin.coordinator.CoordinatorEventType
import dev.jdtech.jellyfin.coordinator.CoordinatorFeature
import dev.jdtech.jellyfin.coordinator.CoordinatorWatchedRule
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.relativeDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * When a TubeArchivist video counts as watched, as the coordinator decides it for every device
 * (contract v0.15), with Change to set it. Shown while the coordinator lists `watched_rule`, and
 * kept up to date by `watched_rule_changed` from any device.
 */
@Composable
internal fun WatchedRuleControls() {
    val app = LocalApp.current
    val coordinator = app.coordinator
    val scope = rememberCoroutineScope()
    var rule by remember { mutableStateOf<CoordinatorWatchedRule?>(null) }
    var changing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (!coordinator.has(CoordinatorFeature.WATCHED_RULE)) return@LaunchedEffect
        rule = quietRule { coordinator.api.getWatchedRule() }
        app.live.coordinatorEvents.collect { event ->
            if (event.type == CoordinatorEventType.WATCHED_RULE_CHANGED) {
                rule = event.watchedRuleChange ?: quietRule { coordinator.api.getWatchedRule() }
            }
        }
    }
    val shown = rule ?: return

    Spacer(Modifier.height(Spacings.small))
    Text(
        "When a TubeArchivist video counts as watched",
        style = MaterialTheme.typography.titleSmall,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacings.medium),
    ) {
        Column(Modifier.weight(1f)) {
            Text(describeRule(shown), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = ruleSource(shown),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            error?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        OutlinedButton(onClick = { changing = true }) { Text("Change") }
    }

    if (changing) {
        WatchedRuleDialog(
            rule = shown,
            onSave = { left, percent ->
                changing = false
                scope.launch {
                    try {
                        rule = coordinator.api.setWatchedRule(left, percent)
                        error = null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error =
                            "Couldn't change it: ${e.message ?: "the coordinator didn't answer"}"
                    }
                }
            },
            onDismiss = { changing = false },
        )
    }
}

@Composable
private fun WatchedRuleDialog(
    rule: CoordinatorWatchedRule,
    onSave: (Double, Double) -> Unit,
    onDismiss: () -> Unit,
) {
    var seconds by remember { mutableStateOf(whole(rule.leftSeconds)) }
    var percent by remember { mutableStateOf(whole(rule.shortPercent)) }
    val left = seconds.trim().toDoubleOrNull()?.takeIf { it in 0.0..MAX_LEFT_SECONDS }
    val share = percent.trim().toDoubleOrNull()?.takeIf { it in 0.0..MAX_SHORT_PERCENT }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("When a video counts as watched") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacings.small)) {
                Text(
                    "For TubeArchivist videos on every device. JRWI episodes keep the archive's rule.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = seconds,
                    onValueChange = { seconds = it },
                    label = { Text("Seconds left") },
                    supportingText = { Text("0 to 3600; 0 is the last second") },
                    isError = left == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    value = percent,
                    onValueChange = { percent = it },
                    label = { Text("Percent of a shorter video") },
                    supportingText = { Text("0 to 50, used where it's less than the seconds") },
                    isError = share == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = left != null && share != null,
                onClick = { if (left != null && share != null) onSave(left, share) },
            ) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** "With 2 min left, or in the last 5% of a video where that's less", in the phone's words. */
internal fun describeRule(rule: CoordinatorWatchedRule): String {
    val left =
        if (rule.leftSeconds <= 0.0) "In its last second"
        else "With ${duration(rule.leftSeconds)} left"
    return if (rule.shortPercent <= 0.0) left
    else "$left, or in the last ${whole(rule.shortPercent)}% of a video where that's less"
}

private fun ruleSource(rule: CoordinatorWatchedRule): String =
    if (rule.source == "default") "The coordinator's starting rule"
    else
        listOfNotNull(
                rule.device?.let { "Changed by $it" } ?: "Changed",
                relativeDate(rule.updated),
            )
            .joinToString(" · ")

private fun duration(seconds: Double): String {
    val whole = seconds.toLong()
    return when {
        whole >= 60 && whole % 60 == 0L -> "${whole / 60} min"
        whole >= 60 -> "${whole / 60} min ${whole % 60} s"
        else -> "$whole s"
    }
}

private fun whole(value: Double): String =
    if (value == Math.floor(value)) value.toLong().toString() else value.toString()

private suspend fun quietRule(read: suspend () -> CoordinatorWatchedRule): CoordinatorWatchedRule? =
    try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

private const val MAX_LEFT_SECONDS = 3600.0
private const val MAX_SHORT_PERCENT = 50.0
