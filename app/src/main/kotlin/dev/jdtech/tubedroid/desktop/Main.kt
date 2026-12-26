package dev.jdtech.tubedroid.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import dev.jdtech.tubedroid.desktop.player.awaitPlaybackSaves
import dev.jdtech.tubedroid.desktop.screens.SettingsScreen
import dev.jdtech.tubedroid.desktop.ui.LocalOwnWindowBar
import dev.jdtech.tubedroid.desktop.ui.OwnFrame
import dev.jdtech.tubedroid.desktop.ui.TubedroidTheme
import dev.jdtech.tubedroid.desktop.ui.WINDOW_EDGE
import dev.jdtech.tubedroid.desktop.ui.WindowBar
import dev.jdtech.tubedroid.desktop.ui.installImageLoader
import dev.jdtech.tubedroid.desktop.ui.releaseImageMemory
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.SwingUtilities
import kotlinx.coroutines.delay
import org.jetbrains.skia.Image

/** The window, so the player can make it fill the screen. */
val LocalWindowState = staticCompositionLocalOf<WindowState> { error("No window") }

/** The app's window itself, for the player's controls to float over. None in the page renders. */
val LocalAppWindow = staticCompositionLocalOf<java.awt.Window?> { null }

/** Whether the window is open, and how often it was asked to come to the front. */
private class WindowSwitch(open: Boolean) {
    var open by mutableStateOf(open)
        private set

    var shown by mutableStateOf(0)
        private set

    fun show() {
        open = true
        shown++
    }

    fun hide() {
        open = false
    }
}

fun main(args: Array<String>) {
    val settings = AppSettings()
    val icon = windowIcon()
    val canUseTray = icon != null && isTraySupported
    // Started by Windows it waits in the tray, if staying there is still switched on
    val switch = WindowSwitch(open = !(START_IN_TRAY in args && settings.keepInTray && canUseTray))
    // Started a second time, the Winchivist that's running shows its window and this one leaves
    val only = SingleInstance(onShow = { SwingUtilities.invokeLater { switch.show() } })
    if (!only.claim()) return
    // The entry Windows starts it from follows the program, should it have been installed elsewhere
    if (settings.startWithWindows && StartWithWindows.available) {
        Thread({ StartWithWindows.set(true) }, "start-with-windows")
            .apply { isDaemon = true }
            .start()
    }

    // A window can't change its frame once it shows, so this is as it was at the start
    val ownBar = settings.ownWindowBar
    val graph = AppGraph(settings)
    installImageLoader(graph.api, graph.jrwi.api, settings.imageCacheMb)
    val checks = BackgroundChecks(graph)
    // One stream from the coordinator and one from the archiver, for every page and tab
    graph.live.start()
    graph.progress.start()
    graph.sharedSettings.start(graph.live.coordinatorEvents)
    graph.history.follow(graph.live.coordinatorEvents)
    graph.holdings.start(graph.live.coordinatorEvents)
    graph.jrwiLook.start(graph.live.coordinatorEvents)
    graph.seen.start(graph.live.coordinatorEvents)
    graph.changes.start(graph.live)
    graph.playlists.start(graph.live)

    application {
        val windowState = rememberWindowState(width = 1360.dp, height = 860.dp)
        val tabs = remember { Tabs(graph.audio) }
        // The audio player's next episode as video, in the tab that shows, while there's a window
        SideEffect {
            graph.audio.openVideo = { request ->
                switch.open.also { open -> if (open) tabs.current.play(request) }
            }
        }
        val trayState = rememberTrayState()
        val quit = {
            // The program hearing an episode is stopped, and where the sound got to is saved
            graph.compute.close()
            graph.audio.close()
            awaitPlaybackSaves()
            exitApplication()
        }

        // The checks run for the servers that are set up, and tell what they find through the tray
        // The coordinator, when it's set up, tells about either server
        val notifies =
            (settings.notifyNewItems &&
                (graph.jellyfin.isSignedIn || settings.isCoordinatorConfigured)) ||
                (settings.notifyBots && (settings.isConfigured || settings.isCoordinatorConfigured))
        val tray = canUseTray && (settings.keepInTray || notifies)
        if (tray && icon != null) {
            Tray(
                icon = icon,
                state = trayState,
                tooltip = "Winchivist",
                onAction = switch::show,
                menu = {
                    Item("Open Winchivist", onClick = switch::show)
                    Separator()
                    Item("Quit", onClick = quit)
                },
            )
        }
        if (tray && notifies) {
            LaunchedEffect(Unit) {
                checks.run { title, text -> trayState.sendNotification(Notification(title, text)) }
            }
        }

        // What closing the window does, from Windows or from the window's own bar
        val close: () -> Unit = {
            if (tray && settings.keepInTray) {
                // Sound keeps playing from the tray; a video has nowhere to show
                tabs.closePlayers()
                switch.hide()
                releaseImageMemory()
            } else {
                quit()
            }
        }
        if (switch.open) {
            Window(
                onCloseRequest = close,
                state = windowState,
                title = "Winchivist",
                icon = icon,
                // With its own bar the window has no frame of Windows' own
                undecorated = ownBar,
                onPreviewKeyEvent = { event ->
                    // Alt+Left goes back, as in a browser
                    if (
                        event.type == KeyEventType.KeyDown &&
                            event.isAltPressed &&
                            event.key == Key.DirectionLeft
                    ) {
                        tabs.current.back()
                        true
                    } else {
                        false
                    }
                },
                // Escape goes back too, once whatever has the focus, such as a menu, has let it
                // pass
                onKeyEvent = { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                        tabs.current.back()
                        true
                    } else {
                        false
                    }
                },
            ) {
                window.minimumSize = java.awt.Dimension(960, 600)
                if (ownBar) OwnWindowFrame(window, windowState)
                LaunchedEffect(switch.shown) {
                    if (switch.shown > 0) {
                        windowState.isMinimized = false
                        // Windows only flashes the taskbar button of a window that asks to come
                        // forward, but lets one that's on top for a moment through
                        window.isAlwaysOnTop = true
                        window.toFront()
                        window.isAlwaysOnTop = false
                        window.requestFocus()
                    }
                }
                CompositionLocalProvider(
                    LocalApp provides graph,
                    LocalWindowState provides windowState,
                    LocalAppWindow provides window,
                    LocalOwnWindowBar provides ownBar,
                ) {
                    TubedroidTheme(accent = graph.settings.accent) {
                        // The first start asks for TubeArchivist; the other servers are in
                        // Settings
                        var skipped by remember { mutableStateOf(false) }
                        val anySetUp =
                            graph.settings.isConfigured ||
                                graph.settings.isJrwiConfigured ||
                                graph.jellyfin.isSignedIn
                        val started = anySetUp || skipped
                        // The tabs and their keys come with the pages
                        if (started) TabKeys(tabs, window)
                        val strip: (@Composable RowScope.() -> Unit)? =
                            if (started) ({ TabStrip(tabs) }) else null
                        Column(
                            modifier =
                                Modifier.fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            // Full screen is the video alone
                            if (windowState.placement != WindowPlacement.Fullscreen) {
                                if (ownBar) {
                                    WindowBar(
                                        state = windowState,
                                        window = window,
                                        onClose = close,
                                        tabsFrom = SIDEBAR_WIDTH,
                                        tabs = strip,
                                        onSearch =
                                            if (started) ({ tabs.current.searchFor(it) }) else null,
                                    )
                                } else if (started) {
                                    // Under Windows' own bar, which nothing can be put in
                                    TabBar(tabs)
                                }
                            }
                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                if (started) {
                                    TabsContent(tabs)
                                } else {
                                    SettingsScreen(
                                        firstRun = true,
                                        onDone = {},
                                        onSkip = { skipped = true },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Looks after a window that has Winchivist's own bar, in the things Windows' frame did for it:
 * where it goes when maximized, where its edges can be pulled, and its corners.
 */
@Composable
private fun OwnWindowFrame(window: ComposeWindow, state: WindowState) {
    val placement = state.placement
    LaunchedEffect(window, placement) {
        val floating = placement == WindowPlacement.Floating
        // Compose's edges for resizing don't know of a maximized window or of full screen, where
        // pulling one would resize what fills the screen
        window.undecoratedResizerThickness = if (floating) WINDOW_EDGE else 0.dp
        // At the very start the window isn't one of Windows' yet
        var waited = 0
        while (!window.isDisplayable && waited++ < 50) delay(100)
        OwnFrame.roundCorners(window, round = floating)
    }
    // Kept right for the screen the window is on, for a maximize that doesn't come from the bar
    DisposableEffect(window) {
        val moved =
            object : ComponentAdapter() {
                override fun componentMoved(event: ComponentEvent) {
                    if (window.placement == WindowPlacement.Floating) {
                        OwnFrame.keepOffTheTaskbar(window)
                    }
                }
            }
        OwnFrame.keepOffTheTaskbar(window)
        window.addComponentListener(moved)
        onDispose { window.removeComponentListener(moved) }
    }
}

/** The logo on the taskbar and in the bar of Windows' own, as in the installer. */
private fun windowIcon(): Painter? {
    val bytes =
        Thread.currentThread().contextClassLoader?.getResourceAsStream("winchivist.png")?.use {
            it.readBytes()
        } ?: return null
    return BitmapPainter(Image.makeFromEncoded(bytes).toComposeImageBitmap())
}
