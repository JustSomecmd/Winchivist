package dev.jdtech.tubedroid.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Rect
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import java.awt.Canvas
import java.awt.Component
import java.awt.Container
import javax.swing.SwingUtilities

/**
 * What Windows gives its own window bars, for Winchivist's: the snap layouts that show when the
 * mouse rests on the maximize button (Windows 11), and the window's menu on a right click.
 *
 * Windows shows snap layouts only for what it's told is a maximize button, so Winchivist's is named
 * as one when Windows asks what's under the mouse (`WM_NCHITTEST`, answered `HTMAXBUTTON`). The
 * window's picture is drawn in a child window of its own, which passes that question on to the
 * window for the button's place (`HTTRANSPARENT`). The mouse there then talks to Windows rather
 * than to the page, so the button's look under the mouse and its click are taken from Windows'
 * messages here. Anything that fails leaves the bar as it was, with the button working as before.
 */
internal class WindowsFrame
private constructor(
    private val top: WinDef.HWND,
    private val layer: WinDef.HWND,
    private val onMaximize: () -> Unit,
    private val onCommand: (Command) -> Unit,
) {
    /** The commands of the window's menu. */
    enum class Command {
        RESTORE,
        MINIMIZE,
        MAXIMIZE,
        CLOSE,
    }

    /** Where the maximize button is, in pixels from the page's top left. */
    @Volatile var button: Rect? = null

    /** Whether the mouse is on the maximize button, as Windows tells it. */
    var underButton by mutableStateOf(false)

    /** Whether the window is maximized, for which commands the menu offers. */
    @Volatile var maximized = false

    private var pressed = false
    private var topBefore: Pointer? = null
    private var layerBefore: Pointer? = null

    // Kept here so they aren't collected while Windows calls them
    private val topProc = WinUser.WindowProc { hwnd, message, w, l ->
        topMessage(hwnd, message, w, l)
    }
    private val layerProc = WinUser.WindowProc { hwnd, message, w, l ->
        layerMessage(hwnd, message, w, l)
    }

    private fun install(): Boolean {
        val user = User32.INSTANCE
        // A maximize button in the window's style, without which Windows offers no snap layouts
        val style = user.GetWindowLong(top, GWL_STYLE)
        user.SetWindowLong(top, GWL_STYLE, style or WS_MAXIMIZEBOX or WS_MINIMIZEBOX)
        topBefore = user.SetWindowLongPtr(top, GWLP_WNDPROC, procPointer(topProc))
        if (topBefore == null) return false
        layerBefore = user.SetWindowLongPtr(layer, GWLP_WNDPROC, procPointer(layerProc))
        if (layerBefore == null) {
            user.SetWindowLongPtr(top, GWLP_WNDPROC, topBefore)
            return false
        }
        return true
    }

    /** Gives the window back its own handling, as the window closes. */
    fun uninstall() {
        val user = User32.INSTANCE
        runCatching { layerBefore?.let { user.SetWindowLongPtr(layer, GWLP_WNDPROC, it) } }
        runCatching { topBefore?.let { user.SetWindowLongPtr(top, GWLP_WNDPROC, it) } }
        layerBefore = null
        topBefore = null
    }

    /** Opens the window's menu at the mouse, as a right click on Windows' own bar does. */
    fun showMenu() {
        User32.INSTANCE.PostMessage(top, WM_SHOW_MENU, WinDef.WPARAM(0), WinDef.LPARAM(0))
    }

    /** Whether the mouse is on the maximize button, from where Windows says it is. */
    fun mouseOnButton(): Boolean {
        val point = WinDef.POINT()
        if (!User32.INSTANCE.GetCursorPos(point)) return false
        return onButton(point.x, point.y)
    }

    private fun onButton(x: Int, y: Int): Boolean {
        val bounds = button ?: return false
        val rect = WinDef.RECT()
        if (!User32.INSTANCE.GetWindowRect(layer, rect)) return false
        return bounds.contains(
            androidx.compose.ui.geometry.Offset((x - rect.left).toFloat(), (y - rect.top).toFloat())
        )
    }

    private fun layerMessage(
        hwnd: WinDef.HWND,
        message: Int,
        w: WinDef.WPARAM,
        l: WinDef.LPARAM,
    ): WinDef.LRESULT {
        // The page passes the question on for the button's place, so the window answers it
        if (message == WM_NCHITTEST && onButton(xOf(l), yOf(l))) {
            return WinDef.LRESULT(HTTRANSPARENT.toLong())
        }
        return User32.INSTANCE.CallWindowProc(layerBefore, hwnd, message, w, l)
    }

    private fun topMessage(
        hwnd: WinDef.HWND,
        message: Int,
        w: WinDef.WPARAM,
        l: WinDef.LPARAM,
    ): WinDef.LRESULT {
        when (message) {
            WM_NCHITTEST ->
                if (onButton(xOf(l), yOf(l))) return WinDef.LRESULT(HTMAXBUTTON.toLong())
            WM_NCMOUSEMOVE -> {
                val on = w.toInt() == HTMAXBUTTON
                // Passed on too, as Windows times the snap layouts from the mouse resting there
                SwingUtilities.invokeLater { underButton = on }
            }
            WM_NCMOUSELEAVE -> SwingUtilities.invokeLater { underButton = false }
            WM_NCLBUTTONDOWN,
            WM_NCLBUTTONDBLCLK ->
                if (w.toInt() == HTMAXBUTTON) {
                    pressed = true
                    return WinDef.LRESULT(0)
                }
            WM_NCLBUTTONUP ->
                if (w.toInt() == HTMAXBUTTON) {
                    if (pressed) {
                        SwingUtilities.invokeLater {
                            underButton = false
                            onMaximize()
                        }
                    }
                    pressed = false
                    return WinDef.LRESULT(0)
                }
            WM_SHOW_MENU -> {
                menu(hwnd)?.let { command -> SwingUtilities.invokeLater { onCommand(command) } }
                return WinDef.LRESULT(0)
            }
        }
        return User32.INSTANCE.CallWindowProc(topBefore, hwnd, message, w, l)
    }

    // Made and shown on the thread that owns the window, as Windows asks for its menus
    private fun menu(hwnd: WinDef.HWND): Command? {
        val menus = Menus.instance ?: return null
        val menu = menus.CreatePopupMenu() ?: return null
        try {
            val big = maximized
            menus.AppendMenuW(menu, if (big) MF_STRING else MF_GRAYED, RESTORE, "Restore")
            menus.AppendMenuW(menu, MF_STRING, MINIMIZE, "Minimize")
            menus.AppendMenuW(menu, if (big) MF_GRAYED else MF_STRING, MAXIMIZE, "Maximize")
            menus.AppendMenuW(menu, MF_SEPARATOR, 0, null)
            menus.AppendMenuW(menu, MF_STRING, CLOSE, "Close\tAlt+F4")
            val point = WinDef.POINT()
            User32.INSTANCE.GetCursorPos(point)
            val chosen =
                menus.TrackPopupMenu(
                    menu,
                    TPM_RETURNCMD or TPM_RIGHTBUTTON,
                    point.x,
                    point.y,
                    0,
                    hwnd,
                    null,
                )
            return when (chosen) {
                RESTORE -> Command.RESTORE
                MINIMIZE -> Command.MINIMIZE
                MAXIMIZE -> Command.MAXIMIZE
                CLOSE -> Command.CLOSE
                else -> null
            }
        } finally {
            menus.DestroyMenu(menu)
        }
    }

    /** The menu calls that JNA's own list of Windows' calls doesn't have. */
    @Suppress("FunctionName")
    internal interface Menus : StdCallLibrary {
        fun CreatePopupMenu(): WinDef.HMENU?

        fun AppendMenuW(menu: WinDef.HMENU, flags: Int, id: Int, text: String?): Boolean

        fun TrackPopupMenu(
            menu: WinDef.HMENU,
            flags: Int,
            x: Int,
            y: Int,
            reserved: Int,
            owner: WinDef.HWND,
            rect: WinDef.RECT?,
        ): Int

        fun DestroyMenu(menu: WinDef.HMENU): Boolean

        companion object {
            val instance: Menus? by lazy {
                runCatching {
                    Native.load("user32", Menus::class.java, W32APIOptions.DEFAULT_OPTIONS)
                }
                    .getOrNull()
            }
        }
    }

    companion object {
        /**
         * Sets it up for [window], or gives null where it can't be: not Windows, or a window whose
         * page isn't drawn in a child window of its own.
         */
        fun install(
            window: ComposeWindow,
            onMaximize: () -> Unit,
            onCommand: (Command) -> Unit,
        ): WindowsFrame? {
            if (!Platform.isWindows()) return null
            return try {
                val top = WinDef.HWND(Native.getWindowPointer(window) ?: return null)
                val canvas = pageCanvas(window) ?: return null
                val layer = WinDef.HWND(Native.getComponentPointer(canvas) ?: return null)
                WindowsFrame(top, layer, onMaximize, onCommand).takeIf { it.install() }
            } catch (e: Throwable) {
                System.err.println("Snap layouts and the window menu couldn't be set up: $e")
                null
            }
        }

        // The page's own drawing surface: the largest of Skia's canvases, not a video's
        private fun pageCanvas(window: ComposeWindow): Canvas? {
            val found = mutableListOf<Canvas>()
            fun look(component: Component) {
                if (
                    component is Canvas &&
                        component.javaClass.name.startsWith("org.jetbrains.skiko")
                ) {
                    found += component
                }
                if (component is Container) component.components.forEach(::look)
            }
            look(window)
            return found.maxByOrNull { it.width.toLong() * it.height }
        }

        private fun procPointer(proc: WinUser.WindowProc): Pointer =
            com.sun.jna.CallbackReference.getFunctionPointer(proc)

        private fun xOf(l: WinDef.LPARAM): Int = (l.toLong() and 0xFFFF).toShort().toInt()

        private fun yOf(l: WinDef.LPARAM): Int = ((l.toLong() shr 16) and 0xFFFF).toShort().toInt()

        private const val GWL_STYLE = -16
        private const val GWLP_WNDPROC = -4
        private const val WS_MAXIMIZEBOX = 0x00010000
        private const val WS_MINIMIZEBOX = 0x00020000
        private const val WM_NCHITTEST = 0x0084
        private const val WM_NCMOUSEMOVE = 0x00A0
        private const val WM_NCLBUTTONDOWN = 0x00A1
        private const val WM_NCLBUTTONUP = 0x00A2
        private const val WM_NCLBUTTONDBLCLK = 0x00A3
        private const val WM_NCMOUSELEAVE = 0x02A2
        private const val WM_SHOW_MENU = 0x8000 + 0x57 // WM_APP + a number of Winchivist's own
        private const val HTTRANSPARENT = -1
        private const val HTMAXBUTTON = 9
        private const val MF_STRING = 0x0
        private const val MF_GRAYED = 0x1
        private const val MF_SEPARATOR = 0x800
        private const val TPM_RIGHTBUTTON = 0x2
        private const val TPM_RETURNCMD = 0x100
        private const val RESTORE = 1
        private const val MINIMIZE = 2
        private const val MAXIMIZE = 3
        private const val CLOSE = 4
    }
}
