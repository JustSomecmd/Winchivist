package dev.jdtech.tubedroid.desktop.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.jdtech.tubedroid.desktop.AppGraph
import dev.jdtech.tubedroid.desktop.LocalApp
import dev.jdtech.tubedroid.desktop.ui.SectionRow
import dev.jdtech.tubedroid.desktop.ui.TubedroidTheme
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.delay

/**
 * Tries a row's return to its start for real: a row of cards gets a new card in front, as a
 * refreshed Continue watching does. A row that's told what's first has to show the new card at its
 * start. One that isn't told has to keep to the card it showed, which is why the rows are told. The
 * build on GitHub runs it with the page renders. It throws when either isn't so.
 */
internal suspend fun checkRowsGoToTheirStart(graph: AppGraph) {
    val told = startOfRowAfterANewCard(graph, told = true)
    val untold = startOfRowAfterANewCard(graph, told = false)
    val start = told.first
    check(told.second["a"]?.let { abs(it - start) < 1f } == true) {
        "Row check: a row told what's first has its new card at ${told.second["a"]}, and its " +
            "start is at $start. Cards: ${told.second}"
    }
    check(untold.second["a"].let { it == null || it < 0f }) {
        "Row check: a row that isn't told what's first shows its new card at " +
            "${untold.second["a"]} all the same, so being told isn't what brings it there"
    }
    println(
        "Row check passed: with a new card in front, a row told what's first has it at its " +
            "start ($start), and one that isn't told has it at ${untold.second["a"]}"
    )
}

/**
 * Draws a row of eight cards, puts a ninth in front, and returns where the row's start is and where
 * each card that's laid out is after that, by its name.
 */
private suspend fun startOfRowAfterANewCard(
    graph: AppGraph,
    told: Boolean,
): Pair<Float, Map<String, Float>> {
    var cards by mutableStateOf(listOf("b", "c", "d", "e", "f", "g", "h", "i"))
    val places = ConcurrentHashMap<String, Float>()
    val scene =
        ImageComposeScene(width = 900, height = 320, density = Density(1f)) {
            CompositionLocalProvider(LocalApp provides graph) {
                TubedroidTheme(accent = graph.settings.accent) {
                    SectionRow("Continue watching", first = cards.first().takeIf { told }) {
                        items(cards, key = { it }) { name ->
                            Box(
                                modifier =
                                    Modifier.size(260.dp, 120.dp)
                                        .background(Color.DarkGray)
                                        .onGloballyPositioned {
                                            places[name] = it.positionInRoot().x
                                        }
                            )
                        }
                    }
                }
            }
        }
    try {
        var time = 0L
        suspend fun draw() {
            repeat(4) {
                scene.render(time)
                time += 100_000_000L
                delay(20)
            }
        }
        draw()
        val start = places["b"] ?: error("Row check: the row's first card wasn't laid out")
        places.clear()
        cards = listOf("a") + cards
        Snapshot.sendApplyNotifications()
        draw()
        return start to places.toMap()
    } finally {
        scene.close()
    }
}
