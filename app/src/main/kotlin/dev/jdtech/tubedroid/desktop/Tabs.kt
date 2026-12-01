package dev.jdtech.tubedroid.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.jdtech.tubedroid.desktop.jrwi.JrwiPurple
import dev.jdtech.tubedroid.desktop.player.AudioPlayer
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.Tooltip
import dev.jdtech.tubedroid.desktop.ui.WINDOW_BAR_HEIGHT
import dev.jdtech.tubedroid.desktop.ui.onMiddleClick
import java.awt.GraphicsEnvironment
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.KeyEvent

/**
 * The window's tabs, as a browser's. Each is a place of its own in the program, with its own pages
 * and its own video, and they're gone through from the window's bar. There's always one.
 */
class Tabs(private val audio: AudioPlayer? = null, first: Shell? = null) {
    /** Where every tab's messages show: the bottom of the window. */
    val snackbar: SnackbarHostState = first?.snackbar ?: SnackbarHostState()

    private val tabs = mutableStateListOf<Shell>()

    /** The tabs, in the order they stand in the bar. */
    val all: List<Shell>
        get() = tabs

    /** The tab that shows. */
    var current: Shell by mutableStateOf(first ?: Shell(audio, snackbar))
        private set

    init {
        adopt(current)
        tabs.add(current)
    }

    // What a tab opens "in a new tab" comes to stand beside it
    private fun adopt(tab: Shell) {
        tab.newTab = { add(section = tab.section, after = tab) }
    }

    /**
     * Opens a tab on [section], beside [after], and shows it. Without either, that's the section
     * that shows now, beside the tab that shows now.
     */
    fun add(section: Section = current.section, after: Shell = current): Shell {
        val tab = Shell(audio, snackbar, start = section)
        adopt(tab)
        val at = tabs.indexOf(after)
        tabs.add(if (at < 0) tabs.size else at + 1, tab)
        current = tab
        return tab
    }

    fun select(tab: Shell) {
        if (tab in tabs) current = tab
    }

    /** Shows the tab [by] places on from the one that shows, around the ends. */
    fun step(by: Int) {
        val count = tabs.size
        current = tabs[((tabs.indexOf(current) + by) % count + count) % count]
    }

    /** Shows the tab at [index], counted from 0, if there's one there. */
    fun selectAt(index: Int) {
        tabs.getOrNull(index)?.let { current = it }
    }

    fun selectLast() {
        current = tabs.last()
    }

    /**
     * Closes [tab], and what plays in it. The tab at its right shows in its place, or the one at
     * its left when it was the last. The only tab there is stays.
     */
    fun close(tab: Shell = current) {
        val at = tabs.indexOf(tab)
        if (at < 0 || tabs.size == 1) return
        tabs.removeAt(at)
        if (current === tab) current = tabs[minOf(at, tabs.lastIndex)]
        tab.dispose()
    }

    /** Closes the video of every tab, for a window that's put away. */
    fun closePlayers() {
        tabs.forEach { it.closePlayer() }
    }

    /**
     * What a key with Ctrl does to the tabs, as in a browser: T opens one and W closes the one that
     * shows, Tab and Shift+Tab go to the next and the one before, 1 to 8 go to the tab in that
     * place and 9 goes to the last. False for a key that isn't one of these.
     */
    fun onCtrlKey(keyCode: Int, shift: Boolean): Boolean {
        when (keyCode) {
            KeyEvent.VK_T -> add()
            KeyEvent.VK_W -> close()
            KeyEvent.VK_TAB -> step(if (shift) -1 else 1)
            KeyEvent.VK_9,
            KeyEvent.VK_NUMPAD9 -> selectLast()
            in KeyEvent.VK_1..KeyEvent.VK_8 -> selectAt(keyCode - KeyEvent.VK_1)
            in KeyEvent.VK_NUMPAD1..KeyEvent.VK_NUMPAD8 -> selectAt(keyCode - KeyEvent.VK_NUMPAD1)
            else -> return false
        }
        return true
    }
}

/**
 * The tabs' keys, wherever the focus is in [window]: a video's picture has it while one plays, and
 * no key gets from there to the pages. Not with Alt, which with Ctrl is how some keyboards type
 * letters.
 */
@Composable
fun TabKeys(tabs: Tabs, window: Window?) {
    DisposableEffect(tabs, window) {
        // Without a screen, such as for the page renders, there are no keys
        if (window == null || GraphicsEnvironment.isHeadless()) {
            return@DisposableEffect onDispose {}
        }
        val keys =
            object : KeyEventDispatcher {
                // The letter a taken key would type isn't typed either
                private var took = false

                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (!event.isControlDown || event.isAltDown || event.isAltGraphDown) {
                        return false
                    }
                    val focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                    if (focusManager.focusedWindow !== window) return false
                    return when (event.id) {
                        KeyEvent.KEY_PRESSED -> {
                            took = tabs.onCtrlKey(event.keyCode, shift = event.isShiftDown)
                            took
                        }
                        KeyEvent.KEY_TYPED -> took
                        else -> false
                    }
                }
            }
        val focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        focusManager.addKeyEventDispatcher(keys)
        onDispose { focusManager.removeKeyEventDispatcher(keys) }
    }
}

/**
 * The tabs in the window's bar. A click shows a tab, its x or the middle mouse button closes it,
 * and + opens another on the section that shows. As they get more they get narrower, as a browser's
 * do.
 */
@Composable
fun RowScope.TabStrip(tabs: Tabs) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.weight(1f, fill = false).fillMaxHeight().padding(vertical = 3.dp),
    ) {
        val several = tabs.all.size > 1
        tabs.all.forEach { tab ->
            key(tab.id) {
                TabPill(
                    tab = tab,
                    selected = tab === tabs.current,
                    onSelect = { tabs.select(tab) },
                    onClose = if (several) ({ tabs.close(tab) }) else null,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
    Spacer(Modifier.width(4.dp))
    NewTabButton(onClick = { tabs.add() })
}

/** The tabs as a row of their own, for a window that has Windows' bar and not Winchivist's. */
@Composable
fun TabBar(tabs: Tabs, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .height(WINDOW_BAR_HEIGHT)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 8.dp),
    ) {
        TabStrip(tabs)
    }
}

/**
 * One tab: an icon, what it's called and its x. The icon is its section's, or while it has a video
 * open whether that plays or is paused. It's in its server's colour, lightly, and more so while it
 * shows: the archive's purple for a JRWI tab, and the app's accent for the others.
 */
@Composable
private fun TabPill(
    tab: Shell,
    selected: Boolean,
    onSelect: () -> Unit,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val title = tab.title
    val video = tab.session.takeIf { tab.player != null }
    val plays = video != null && !video.paused
    // A video that fills the tab says whose it is: a JRWI episode can be opened from any page
    val playing = video?.item.takeIf { !tab.playerMini }
    val jrwi = if (playing != null) playing.jrwi != null else tab.section.group == RailGroup.JRWI
    val tint = if (jrwi) JrwiPurple.Accent else colors.primary
    Tooltip(text = title, modifier = modifier.widthIn(max = TAB_MAX_WIDTH).fillMaxHeight()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier.fillMaxHeight()
                    .clip(TabShape)
                    .background(
                        tint.copy(
                            alpha =
                                when {
                                    selected -> TAB_SHOWN_ALPHA
                                    hovered -> TAB_HOVERED_ALPHA
                                    else -> TAB_ALPHA
                                }
                        )
                    )
                    .hoverable(hover)
                    .onMiddleClick { onClose?.invoke() }
                    .clickable(onClick = onSelect)
                    .padding(start = 10.dp, end = 4.dp),
        ) {
            AppIcon(
                name =
                    when {
                        video == null -> tab.section.icon
                        plays -> "ic_play"
                        else -> "ic_pause"
                    },
                contentDescription = if (video == null) null else if (plays) "Plays" else "Paused",
                tint = tint,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            if (onClose != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(20.dp).clip(CircleShape).clickable(onClick = onClose),
                ) {
                    AppIcon(
                        name = "ic_x",
                        contentDescription = "Close tab",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(12.dp),
                    )
                }
            } else {
                Spacer(Modifier.width(6.dp))
            }
        }
    }
}

@Composable
private fun NewTabButton(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Tooltip(text = "New tab (Ctrl+T)") {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier.size(26.dp)
                    .clip(TabShape)
                    .background(
                        if (hovered) colors.onSurface.copy(alpha = 0.08f) else Color.Transparent
                    )
                    .hoverable(hover)
                    .clickable(onClick = onClick),
        ) {
            AppIcon(
                name = "ic_plus",
                contentDescription = "New tab",
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

private val TabShape = RoundedCornerShape(7.dp)

// How much of its colour a tab has: the one that shows, one under the mouse, and the others
private const val TAB_SHOWN_ALPHA = 0.38f
private const val TAB_HOVERED_ALPHA = 0.26f
private const val TAB_ALPHA = 0.18f

/** How wide a tab gets while there's room for it. */
private val TAB_MAX_WIDTH = 220.dp
