package dev.jdtech.tubedroid.desktop.preview

import dev.jdtech.tubedroid.desktop.Route
import dev.jdtech.tubedroid.desktop.Section
import dev.jdtech.tubedroid.desktop.Tabs
import dev.jdtech.tubedroid.desktop.player.OneAtATime
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.tabLabel
import java.awt.event.KeyEvent

/**
 * Tries the tabs for real, without a window: opening them, going through them and closing them,
 * what's asked for "in a new tab" landing in one, what they're called, their keys, and one thing
 * playing at a time. The build on GitHub runs it with the page renders. It throws at the first
 * thing that isn't so.
 */
internal fun checkTabs() {
    val tabs = Tabs()
    // As a plain list: the tabs' own list is only equal to itself
    fun order() = tabs.all.toList()
    val first = tabs.current
    expect(tabs.all.size == 1 && first.section == Section.HOME) { "it starts with one tab on Home" }
    expect(first.title == "Home · TubeArchivist") {
        "a tab on Home says whose Home, and it says \"${first.title}\""
    }
    tabs.close()
    expect(order() == listOf(first)) { "the only tab stays when it's closed" }

    // A new tab stands beside the one that shows, on the same section, and shows
    first.select(Section.CHANNELS)
    val second = tabs.add()
    expect(order() == listOf(first, second) && tabs.current === second) {
        "a new tab comes beside the one that shows, and shows"
    }
    expect(second.section == Section.CHANNELS && second.title == Section.CHANNELS.tabLabel) {
        "a new tab is on the section that showed, and it's on ${second.section}"
    }

    // A page asked for in a new tab opens in one beside the asking tab, which stays as it was
    tabs.select(first)
    first.inNewTab()
    first.open(Route.Video("abc"))
    val third = tabs.current
    expect(order() == listOf(first, third, second)) {
        "a page for a new tab opens beside the tab that asked"
    }
    expect(third.canGoBack && !first.canGoBack && third.section == Section.CHANNELS) {
        "the page is in the new tab alone, over the section it was asked from"
    }
    third.open(Route.Channel("def"))
    expect(tabs.all.size == 3 && tabs.current === third) {
        "only what's asked for next goes to a new tab, and the page after it made another"
    }
    expect(third.title == Section.CHANNELS.label) { "a page without a name goes by its section" }
    third.current.title = "A channel"
    expect(third.title == "A channel") { "a tab is called what its page says it is" }

    // A video asked for in a new tab plays there
    tabs.select(first)
    first.inNewTab()
    first.play(PlayerRequest.Ta(videoId = "abc"))
    val fourth = tabs.current
    expect(order() == listOf(first, fourth, third, second)) {
        "a video for a new tab opens beside the tab that asked"
    }
    expect(fourth.player != null && first.player == null) { "the video is in the new tab alone" }
    // Going back, or something over the window, takes the asking back
    first.inNewTab()
    first.back()
    first.open(Route.Video("abc"))
    expect(tabs.all.size == 4 && first.canGoBack) { "going back drops a new tab that was asked" }
    first.back()

    // The keys, as a browser's
    tabs.select(fourth)
    expect(tabs.onCtrlKey(KeyEvent.VK_TAB, shift = false) && tabs.current === third) {
        "Ctrl+Tab goes to the next tab"
    }
    tabs.onCtrlKey(KeyEvent.VK_TAB, shift = true)
    expect(tabs.current === fourth) { "Ctrl+Shift+Tab goes to the one before" }
    tabs.onCtrlKey(KeyEvent.VK_9, shift = false)
    expect(tabs.current === second) { "Ctrl+9 goes to the last tab" }
    tabs.onCtrlKey(KeyEvent.VK_TAB, shift = false)
    expect(tabs.current === first) { "Ctrl+Tab goes around from the last tab to the first" }
    tabs.onCtrlKey(KeyEvent.VK_3, shift = false)
    expect(tabs.current === third) { "Ctrl+3 goes to the third tab" }
    tabs.onCtrlKey(KeyEvent.VK_8, shift = false)
    expect(tabs.current === third) { "Ctrl+8 stays where it is without an eighth tab" }
    expect(!tabs.onCtrlKey(KeyEvent.VK_A, shift = false)) { "Ctrl+A isn't the tabs' key" }
    tabs.onCtrlKey(KeyEvent.VK_T, shift = false)
    val fifth = tabs.current
    expect(order() == listOf(first, fourth, third, fifth, second)) { "Ctrl+T opens a tab" }
    tabs.onCtrlKey(KeyEvent.VK_W, shift = false)
    expect(order() == listOf(first, fourth, third, second) && tabs.current === second) {
        "Ctrl+W closes the tab that shows, and the one at its right shows"
    }
    tabs.close()
    expect(tabs.current === third) { "closing the last tab shows the one at its left" }
    // Closed from the bar while another shows: its video goes with it, and what shows stays
    tabs.close(fourth)
    expect(order() == listOf(first, third) && tabs.current === third && fourth.player == null) {
        "a tab closed from the bar takes its video along and leaves the tab that shows"
    }

    checkOneAtATime()
    println(
        "Tabs check passed: new tabs, pages and videos asked for in a new tab, names, keys and " +
            "closing, and one thing playing at a time"
    )
}

/** Something that plays, for the rule that one thing does at a time. */
private class Played(var paused: Boolean = true)

private fun checkOneAtATime() {
    val alone = OneAtATime<Played> { it.paused = true }
    val a = Played()
    val b = Played()
    val c = Played()
    fun start(one: Played) {
        one.paused = false
        alone.plays(one)
    }
    start(a)
    expect(!a.paused) { "what starts alone plays" }
    start(b)
    expect(a.paused && !b.paused) { "starting a second video pauses the first" }
    // It says that it plays a few times a second
    alone.plays(b)
    expect(a.paused && !b.paused) { "a video that goes on playing changes nothing" }
    start(a)
    expect(!a.paused && b.paused) { "playing the first again pauses the second" }
    alone.gone(a)
    a.paused = false
    start(c)
    expect(b.paused && !c.paused && !a.paused) { "a closed video is left alone" }
    start(b)
    expect(!b.paused && c.paused) { "after one is closed the others still take turns" }
}

private inline fun expect(holds: Boolean, what: () -> String) {
    check(holds) { "Tabs check: expected that ${what()}" }
}
