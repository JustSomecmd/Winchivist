package dev.jdtech.tubedroid.desktop

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinFavoritesScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinFolderScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinHomeScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinItemScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinLibrariesScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinLibraryScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinPersonScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinPlaylistsScreen
import dev.jdtech.tubedroid.desktop.jellyfin.JellyfinShowScreen
import dev.jdtech.tubedroid.desktop.jrwi.ComputeAskCard
import dev.jdtech.tubedroid.desktop.jrwi.JrwiArchiverScreen
import dev.jdtech.tubedroid.desktop.jrwi.JrwiComputeScreen
import dev.jdtech.tubedroid.desktop.jrwi.JrwiHomeScreen
import dev.jdtech.tubedroid.desktop.jrwi.JrwiItemScreen
import dev.jdtech.tubedroid.desktop.jrwi.JrwiPurple
import dev.jdtech.tubedroid.desktop.jrwi.JrwiSheetTheme
import dev.jdtech.tubedroid.desktop.jrwi.JrwiShowScreen
import dev.jdtech.tubedroid.desktop.jrwi.JrwiShowsScreen
import dev.jdtech.tubedroid.desktop.jrwi.JrwiStatsScreen
import dev.jdtech.tubedroid.desktop.player.AudioBar
import dev.jdtech.tubedroid.desktop.player.AudioPlayer
import dev.jdtech.tubedroid.desktop.player.AudioScreen
import dev.jdtech.tubedroid.desktop.player.AudioWhereToNext
import dev.jdtech.tubedroid.desktop.player.NowPlayingPanel
import dev.jdtech.tubedroid.desktop.player.PlayerRequest
import dev.jdtech.tubedroid.desktop.player.PlayerScreen
import dev.jdtech.tubedroid.desktop.player.PlayerSession
import dev.jdtech.tubedroid.desktop.screens.ChannelScreen
import dev.jdtech.tubedroid.desktop.screens.ChannelsScreen
import dev.jdtech.tubedroid.desktop.screens.DownloadsScreen
import dev.jdtech.tubedroid.desktop.screens.HistoryScreen
import dev.jdtech.tubedroid.desktop.screens.HomeScreen
import dev.jdtech.tubedroid.desktop.screens.JrwiOnThisPcScreen
import dev.jdtech.tubedroid.desktop.screens.OnThisPcScreen
import dev.jdtech.tubedroid.desktop.screens.PlaylistPickerDialog
import dev.jdtech.tubedroid.desktop.screens.PlaylistScreen
import dev.jdtech.tubedroid.desktop.screens.PlaylistsScreen
import dev.jdtech.tubedroid.desktop.screens.QueueScreen
import dev.jdtech.tubedroid.desktop.screens.RemovedScreen
import dev.jdtech.tubedroid.desktop.screens.SearchScreen
import dev.jdtech.tubedroid.desktop.screens.SearchService
import dev.jdtech.tubedroid.desktop.screens.SettingsScreen
import dev.jdtech.tubedroid.desktop.screens.StatsScreen
import dev.jdtech.tubedroid.desktop.screens.TaServerSettingsScreen
import dev.jdtech.tubedroid.desktop.screens.VideoScreen
import dev.jdtech.tubedroid.desktop.screens.VideosScreen
import dev.jdtech.tubedroid.desktop.screens.WhichSettingsToKeep
import dev.jdtech.tubedroid.desktop.ui.AppIcon
import dev.jdtech.tubedroid.desktop.ui.LocalOwnWindowBar
import dev.jdtech.tubedroid.desktop.ui.OnComingBack
import dev.jdtech.tubedroid.desktop.ui.ServerSideTheme
import dev.jdtech.tubedroid.desktop.ui.Spacings
import dev.jdtech.tubedroid.desktop.ui.WINDOW_EDGE
import dev.jdtech.tubedroid.desktop.ui.WinchivistLogo
import dev.jdtech.tubedroid.desktop.ui.onMiddleClick
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One tab of the window: its sections and their history, its player when a video plays, and what
 * shows over it. Each section keeps its own pages, so switching sections and back keeps your place.
 * The [audio] player is the app's, which the video player takes over from and hands back to.
 */
class Shell(
    private val audio: AudioPlayer? = null,
    /** Where its messages show: the bottom of the window, the same for every tab. */
    val snackbar: SnackbarHostState = SnackbarHostState(),
    start: Section = Section.HOME,
) : Navigator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Tells this tab from the others. */
    val id: Long = ids.incrementAndGet()

    var section by mutableStateOf(start)
        private set

    private val stacks = Section.entries.associateWith { mutableStateListOf(PageEntry(it.root)) }

    var player by mutableStateOf<PlayerRequest?>(null)
        private set

    /**
     * Whether the video plays as the mini player: in a small box in a corner of the window, with
     * the pages around it to use.
     */
    var playerMini by mutableStateOf(false)
        private set

    /** What shows over the whole window, such as a post's pictures, or null. */
    var overlay by mutableStateOf<(@Composable () -> Unit)?>(null)
        private set

    /** This tab's video player while it has a video open, for the tab to say what plays. */
    internal var session by mutableStateOf<PlayerSession?>(null)

    // The last search asked for from the window's bar, for the search page to take up
    private var asked by mutableStateOf<SearchAsk?>(null)

    override val searchAsked: SearchAsk?
        get() = asked

    override fun searchFor(text: String) {
        elsewhere()?.let {
            it.searchFor(text)
            return
        }
        if (text.isBlank()) return
        asked = SearchAsk(text.trim(), ids.incrementAndGet())
        // Search's own first page, which is where the words go
        select(Section.SEARCH)
    }

    /** Opens another tab beside this one and gives it back. Set by the tabs this one is among. */
    internal var newTab: (() -> Shell)? = null

    // Until when what's asked for next goes to a new tab, after inNewTab()
    private var inNewTabUntil = 0L

    val current: PageEntry
        get() = stacks.getValue(section).last()

    val canGoBack: Boolean
        get() = stacks.getValue(section).size > 1

    /**
     * What its tab is called: the video that fills it, or else the page it shows. A section's first
     * page goes by the section's name, and a page further in by what it says it's called.
     */
    val title: String
        get() {
            val playing = session?.item?.title
            if (player != null && !playerMini && playing != null) return playing
            val stack = stacks.getValue(section)
            return if (stack.size > 1) stack.last().title ?: section.label else section.tabLabel
        }

    override fun inNewTab() {
        if (newTab != null) inNewTabUntil = System.currentTimeMillis() + IN_NEW_TAB_MS
    }

    /** The new tab that what's asked for now goes to, when [inNewTab] was called just before. */
    private fun elsewhere(): Shell? {
        val asked = System.currentTimeMillis() <= inNewTabUntil
        inNewTabUntil = 0L
        return if (asked) newTab?.invoke() else null
    }

    /** Goes to a section, or back to its first page when it's already showing. */
    override fun select(target: Section) {
        elsewhere()?.let {
            it.select(target)
            return
        }
        if (target == section) {
            val stack = stacks.getValue(section)
            while (stack.size > 1) stack.removeAt(stack.lastIndex).dispose()
        } else {
            section = target
        }
    }

    override fun open(route: Route) {
        elsewhere()?.let {
            it.open(route)
            return
        }
        stacks.getValue(section).add(PageEntry(route))
    }

    override fun back() {
        inNewTabUntil = 0L
        if (overlay != null) {
            overlay = null
            return
        }
        // The whole player is what's in front. The mini player leaves going back to the pages
        if (player != null && !playerMini) {
            player = null
            return
        }
        if (audio?.expanded == true) {
            audio.expanded = false
            return
        }
        val stack = stacks.getValue(section)
        if (stack.size > 1) stack.removeAt(stack.lastIndex).dispose()
    }

    override fun play(request: PlayerRequest) {
        elsewhere()?.let {
            it.play(request)
            return
        }
        // A video that's asked for plays whole, also when another was in the mini player
        playerMini = false
        // The audio player makes way, and hands its place on when it had the same thing
        player = audio?.handOverTo(request) ?: request
    }

    override fun listen(request: PlayerRequest) {
        // The audio player is the window's, whichever tab asks
        inNewTabUntil = 0L
        if (audio == null) {
            playerMini = false
            player = request
            return
        }
        closePlayer()
        audio.play(request)
    }

    fun closePlayer() {
        player = null
        playerMini = false
    }

    /** Makes the video that plays the mini player, with the pages around it. */
    fun shrinkPlayer() {
        if (player != null) playerMini = true
    }

    /** The mini player's video over the whole window again. */
    fun growPlayer() {
        playerMini = false
    }

    override fun overlay(content: @Composable () -> Unit) {
        // What's over the window is this tab's, and nothing for a new one
        inNewTabUntil = 0L
        overlay = content
    }

    override fun closeOverlay() {
        overlay = null
    }

    /**
     * Moves to a section that's there when the one showing isn't, such as before its server is set
     * up or after signing out of it.
     */
    fun keepTo(available: List<Section>) {
        if (section !in available) section = available.firstOrNull() ?: Section.SETTINGS
    }

    override fun message(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }

    /** Ends the tab: its video closes and its pages' work stops. */
    fun dispose() {
        closePlayer()
        overlay = null
        stacks.values.forEach { stack -> stack.forEach { it.dispose() } }
        scope.cancel()
    }

    private companion object {
        val ids = AtomicLong()

        // Long enough for a card that looks something up before it opens its video
        const val IN_NEW_TAB_MS = 4_000L
    }
}

/** Whether the page shown has one before it to go back to. */
val LocalCanGoBack = staticCompositionLocalOf { false }

/**
 * The tab that shows: its pages, or its video over them. The videos of the other tabs are kept as
 * they are, out of sight: each plays on in its own player until another starts, so going back to
 * its tab finds it where it is.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TabsContent(tabs: Tabs) {
    val shell = tabs.current
    val available = availableSections(shell)
    LaunchedEffect(available, shell) { shell.keepTo(available) }
    Box(
        modifier =
            Modifier.fillMaxSize().onPointerEvent(PointerEventType.Press) { event ->
                // The mouse's back button goes back, as in a browser
                if (event.button == PointerButton.Back) tabs.current.back()
            }
    ) {
        val request = shell.player
        val audio = LocalApp.current.audio
        // Back at the window with something paused in the audio player: another device may
        // have gone on with it since. The video player does the same for itself
        OnComingBack(LocalAppWindow.current) { audio.session?.let { if (it.paused) it.catchUp() } }
        // What the compute box has to say after a yes to its question, wherever that was given
        val compute = LocalApp.current.compute
        LaunchedEffect(compute.notice) {
            compute.notice?.let {
                tabs.current.message(it)
                compute.noticeShown()
            }
        }
        val mini = request != null && shell.playerMini
        // The pages of the tab that shows. Another tab's wait as they were, as a section's do
        if (request == null || mini) {
            key(shell.id) {
                CompositionLocalProvider(LocalNavigator provides shell) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            Row(modifier = Modifier.fillMaxSize()) {
                                Sidebar(shell, available)
                                // The pages on a panel of their own, a step lighter than the
                                // window around them, as Windows 11's own apps have it
                                Surface(
                                    color = MaterialTheme.colorScheme.background,
                                    shape = PANEL_SHAPE,
                                    border =
                                        BorderStroke(
                                            1.dp,
                                            MaterialTheme.colorScheme.outlineVariant.copy(
                                                alpha = 0.45f
                                            ),
                                        ),
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                ) {
                                    val entry = shell.current
                                    AnimatedContent(
                                        targetState = entry,
                                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                                        label = "page",
                                    ) { page ->
                                        CompositionLocalProvider(
                                            LocalPageEntry provides page,
                                            LocalPageName provides { name -> page.title = name },
                                            LocalCanGoBack provides
                                                (page === entry && shell.canGoBack),
                                        ) {
                                            PageContent(page.route)
                                        }
                                    }
                                }
                                // Now playing, at the right while the audio player's bar shows
                                if (audio.panelOpen && audio.active) {
                                    NowPlayingPanel(
                                        audio = audio,
                                        modifier = Modifier.padding(horizontal = 6.dp),
                                    )
                                }
                            }
                            // The compute box asking whether now is a good time, over whatever
                            // page shows and above the audio player's bar. Not while a video
                            // plays, which in the mini player has that corner
                            AudioWhereToNext(
                                audio = audio,
                                modifier =
                                    Modifier.align(Alignment.BottomEnd).padding(Spacings.default),
                            )
                            // The coordinator's settings met for the first time: whose to keep
                            val shared = LocalApp.current.sharedSettings
                            if (shared.asking) {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shadowElevation = 6.dp,
                                    modifier =
                                        Modifier.align(Alignment.TopEnd)
                                            .padding(Spacings.default)
                                            .widthIn(max = 420.dp),
                                ) {
                                    Box(modifier = Modifier.padding(Spacings.medium)) {
                                        WhichSettingsToKeep(shared)
                                    }
                                }
                            }
                            // A watched download: delete it? At the bottom left, as the mini
                            // player and the compute box have the right
                            PlaylistPickerDialog()
                            DeleteOfferCard(
                                modifier =
                                    Modifier.align(Alignment.BottomStart).padding(Spacings.default)
                            )
                            if (request == null) {
                                ComputeAskCard(
                                    modifier =
                                        Modifier.align(Alignment.BottomEnd)
                                            .padding(Spacings.default)
                                )
                            }
                        }
                        // While something is loaded in it, the audio player's bar
                        AudioBar(audio)
                    }
                    if (audio.expanded) AudioScreen(audio)
                }
            }
        }
        // A window with its own bar is resized from just inside its edges, where the mouse
        // doesn't get through a video's picture: the video keeps that far from them
        val framed =
            LocalOwnWindowBar.current &&
                LocalWindowState.current.placement == WindowPlacement.Floating
        // Every tab's video. One player per video, for both its sizes and for as long as its
        // tab has it, so it plays on as it's made small or whole, and while another tab shows
        tabs.all.forEach { tab ->
            // By its tab, whatever its place among them: a tab opened before it leaves it be
            key(tab.id) {
                val playing = tab.player
                if (playing != null) {
                    key(playing) {
                        val shown = tab === shell
                        val small = tab.playerMini
                        CompositionLocalProvider(LocalNavigator provides tab) {
                            Box(
                                modifier =
                                    if (!shown) {
                                        // Out of the window's sight, and next to nothing to draw
                                        Modifier.offset(x = -HIDDEN_VIDEO, y = -HIDDEN_VIDEO)
                                            .size(1.dp)
                                    } else if (small) {
                                        Modifier.align(Alignment.BottomEnd)
                                            .padding(Spacings.default)
                                            .shadow(16.dp)
                                            .background(MaterialTheme.colorScheme.outline)
                                            .padding(1.dp)
                                    } else if (framed) {
                                        Modifier.fillMaxSize()
                                            .padding(
                                                start = WINDOW_EDGE,
                                                end = WINDOW_EDGE,
                                                bottom = WINDOW_EDGE,
                                            )
                                    } else {
                                        Modifier.fillMaxSize()
                                    }
                            ) {
                                PlayerScreen(
                                    request = playing,
                                    onClose = tab::closePlayer,
                                    mini = small,
                                    onMini = tab::shrinkPlayer,
                                    onFull = tab::growPlayer,
                                    shown = shown,
                                    onSession = { tab.session = it },
                                )
                            }
                        }
                    }
                }
            }
        }
        shell.overlay?.let { content ->
            CompositionLocalProvider(LocalNavigator provides shell) {
                Box(modifier = Modifier.fillMaxSize()) { content() }
            }
        }
        SnackbarHost(
            hostState = tabs.snackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        )
    }
}

/** How far outside the window a video sits while its tab isn't the one that shows. */
private val HIDDEN_VIDEO = 64.dp

/**
 * The sections there are to go to: each server's once it's set up, what was saved to this computer
 * while there's anything to show, and Settings always.
 */
@Composable
private fun availableSections(shell: Shell): List<Section> {
    val app = LocalApp.current
    val tubeArchivist = app.settings.isConfigured
    val jrwi = app.settings.isJrwiConfigured
    val jellyfin = app.jellyfin.isSignedIn
    // The files that were only saved; what's kept track of has its own pages
    val downloads =
        app.downloads.items.any { it.kept == null } || shell.section == Section.DOWNLOADS
    return Section.entries.filter { section ->
        when (section.group) {
            RailGroup.TUBEARCHIVIST -> tubeArchivist
            RailGroup.JRWI -> jrwi
            RailGroup.JELLYFIN -> jellyfin
            RailGroup.END ->
                when (section) {
                    Section.DOWNLOADS -> downloads
                    // Kept by the media coordinator
                    Section.HISTORY -> app.settings.isCoordinatorConfigured
                    Section.SEARCH -> tubeArchivist || jrwi || jellyfin
                    else -> true
                }
        }
    }
}

/**
 * The sidebar, as Windows 11's own apps have it: each server's pages under its name, the page that
 * shows marked by a short bar in the server's colour (TubeArchivist's, the JRWI archiver's purple,
 * and the app's accent for Jellyfin), and Settings at the bottom. Search is in the window's bar
 * when the window has Winchivist's own, and here otherwise.
 */
@Composable
private fun Sidebar(shell: Shell, available: List<Section>) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var updateOpen by remember { mutableStateOf(false) }
    val ownBar = LocalOwnWindowBar.current
    // Once at the start, quietly: there's nothing to say when GitHub can't be reached
    LaunchedEffect(Unit) {
        runCatching {
            delay(UPDATE_CHECK_DELAY_MS)
            app.updates.checkForUpdate()
        }
    }

    Column(modifier = Modifier.width(SIDEBAR_WIDTH).fillMaxHeight()) {
        if (ownBar) {
            // The logo and the name are in the window's own bar, right above
            Spacer(Modifier.height(2.dp))
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 10.dp),
            ) {
                WinchivistLogo(modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Winchivist",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (available.any { it.group == RailGroup.TUBEARCHIVIST }) {
                // TubeArchivist's own colours, as its server's pages have them, on a block of them
                ServerSideTheme(onServer = true) {
                    val colour = MaterialTheme.colorScheme.primary
                    SidebarGroup(MaterialTheme.colorScheme.surfaceContainerHigh) {
                        SidebarHeader(
                            "TubeArchivist",
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            start = 14.dp,
                        )
                        SidebarItems(shell, available, RailGroup.TUBEARCHIVIST, colour)
                    }
                }
            }
            if (available.any { it.group == RailGroup.JRWI }) {
                // The archive's purple, as its pages have it
                JrwiSheetTheme {
                    SidebarGroup(JrwiPurple.Sheet) {
                        SidebarHeader("JRWI", JrwiPurple.Accent, start = 14.dp)
                        SidebarItems(shell, available, RailGroup.JRWI, JrwiPurple.Accent)
                    }
                }
            }
            if (available.any { it.group == RailGroup.JELLYFIN }) {
                SidebarHeader("Jellyfin", MaterialTheme.colorScheme.onSurfaceVariant)
                SidebarItems(
                    shell,
                    available,
                    RailGroup.JELLYFIN,
                    MaterialTheme.colorScheme.primary,
                )
            }
        }
        app.updates.available?.let { release ->
            SidebarItem(
                label = "Update to ${release.version}",
                icon = "ic_download",
                selected = false,
                colour = MaterialTheme.colorScheme.primary,
                accent = true,
                onClick = { updateOpen = true },
            )
            if (updateOpen) {
                UpdateDialog(
                    release = release,
                    progress = app.updates.progress,
                    onInstall = {
                        scope.launch {
                            try {
                                app.updates.install()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                updateOpen = false
                                shell.message("Couldn't download the update: ${e.message}")
                            }
                        }
                    },
                    onDismiss = { if (app.updates.progress == null) updateOpen = false },
                )
            }
        }
        SidebarItems(
            shell,
            // Search is in the window's own bar, where it has one
            available.filter { !(ownBar && it == Section.SEARCH) },
            RailGroup.END,
            MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
    }
}

/** A server's pages in the sidebar, on a block of the server's own colour. */
@Composable
private fun SidebarGroup(color: Color, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier =
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(color)
                .padding(bottom = 6.dp)
    ) {
        content()
    }
}

/** How wide the sidebar is, which is where the tabs in the window's bar start. */
internal val SIDEBAR_WIDTH = 248.dp

/** The pages' panel: its top left corner rounded, as in Windows 11's own apps. */
private val PANEL_SHAPE = RoundedCornerShape(topStart = 8.dp)

@Composable
private fun SidebarItems(shell: Shell, available: List<Section>, group: RailGroup, colour: Color) {
    available
        .filter { it.group == group }
        .forEach { section ->
            SidebarItem(
                label = section.label,
                icon = section.icon,
                selected = shell.section == section,
                colour = colour,
                onClick = { shell.select(section) },
                onNewTab = {
                    shell.inNewTab()
                    shell.select(section)
                },
            )
        }
}

/**
 * A line of the sidebar: icon and name, on a lighter ground with a short bar in [colour] at its
 * left while its section shows. With [onNewTab], the middle mouse button opens it in a new tab.
 */
@Composable
private fun SidebarItem(
    label: String,
    icon: String,
    selected: Boolean,
    colour: Color,
    onClick: () -> Unit,
    accent: Boolean = false,
    onNewTab: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 1.dp)
                .height(36.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(
                    if (selected) colors.onSurface.copy(alpha = 0.08f) else Color.Transparent
                )
                .onMiddleClick { onNewTab?.invoke() }
                .clickable(onClick = onClick)
    ) {
        if (selected) {
            Box(
                modifier =
                    Modifier.align(Alignment.CenterStart)
                        .width(3.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colour)
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
        ) {
            AppIcon(
                name = icon,
                contentDescription = null,
                tint = if (accent) colour else colors.onSurface,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (accent) colour else colors.onSurface,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SidebarHeader(text: String, colour: Color, start: Dp = 20.dp) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = colour,
        modifier = Modifier.padding(start = start, top = 14.dp, bottom = 4.dp),
    )
}

/** Offers a newer Winchivist; installing closes the app while the installer runs. */
@Composable
private fun UpdateDialog(
    release: Updates.Release,
    progress: Float?,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Winchivist ${release.version} is out") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Installing downloads it from GitHub and closes Winchivist while the " +
                        "installer runs. Your settings stay."
                )
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onInstall, enabled = progress == null) { Text("Install") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = progress == null) { Text("Later") }
        },
    )
}

private const val UPDATE_CHECK_DELAY_MS = 5_000L

@Composable
private fun PageContent(route: Route) {
    when (route) {
        Route.Home -> HomeScreen()
        Route.Videos -> VideosScreen()
        Route.Channels -> ChannelsScreen()
        Route.Playlists -> PlaylistsScreen()
        Route.Downloads -> DownloadsScreen()
        Route.OnThisPc -> OnThisPcScreen()
        Route.JrwiOnThisPc -> JrwiOnThisPcScreen()
        Route.Search -> SearchScreen(start = null)
        Route.Stats -> StatsScreen()
        Route.History -> HistoryScreen()
        Route.Queue -> QueueScreen()
        Route.Removed -> RemovedScreen()
        Route.JellyfinHome -> JellyfinHomeScreen()
        Route.JellyfinMovies -> JellyfinLibraryScreen(movies = true)
        Route.JellyfinShows -> JellyfinLibraryScreen(movies = false)
        Route.Settings -> SettingsScreen(firstRun = false, onDone = {})
        Route.TaSettings -> TaServerSettingsScreen()
        is Route.Channel -> ChannelScreen(route.channelId)
        is Route.Video -> VideoScreen(route.videoId, route.playlistId)
        is Route.Playlist -> PlaylistScreen(route.playlistId)
        is Route.JellyfinItem -> JellyfinItemScreen(route.itemId)
        is Route.JellyfinShow -> JellyfinShowScreen(route.seriesId)
        Route.JellyfinLibraries -> JellyfinLibrariesScreen()
        Route.JellyfinFavorites -> JellyfinFavoritesScreen()
        Route.JellyfinPlaylists -> JellyfinPlaylistsScreen()
        is Route.JellyfinFolder -> JellyfinFolderScreen(route)
        is Route.JellyfinPerson -> JellyfinPersonScreen(route)
        Route.JrwiHome -> JrwiHomeScreen()
        Route.JrwiShows -> JrwiShowsScreen()
        Route.JrwiArchiver -> JrwiArchiverScreen()
        Route.JrwiStats -> JrwiStatsScreen()
        Route.JrwiCompute -> JrwiComputeScreen()
        is Route.JrwiShowPage -> JrwiShowScreen(route.showId)
        is Route.JrwiPost -> JrwiItemScreen(route.postId)
        is Route.JrwiSearch ->
            SearchScreen(start = SearchService.JRWI, show = route.show, tag = route.tag)
    }
}
