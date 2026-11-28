package dev.droidhub.app

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.CallbackReference
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.win32.W32APIOptions

/**
 * Windows only: removes the visible frame while keeping the window a real, resizable top-level window.
 *
 * AWT's undecorated windows have no WS_THICKFRAME, and tiling window managers such as GlazeWM then treat them as
 * fixed-size and leave them floating. So the frame styles are added back, and WM_NCCALCSIZE gives the frame's area to
 * the client, which leaves nothing of the frame to see.
 */
internal object WindowsFrame {
    private const val GWL_STYLE = -16
    private const val GWLP_WNDPROC = -4
    private const val WS_CAPTION = 0x00C00000
    private const val WS_THICKFRAME = 0x00040000
    private const val WS_MINIMIZEBOX = 0x00020000
    private const val WS_MAXIMIZEBOX = 0x00010000
    private const val WM_NCCALCSIZE = 0x0083
    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOMOVE = 0x0002
    private const val SWP_NOZORDER = 0x0004
    private const val SWP_NOACTIVATE = 0x0010
    private const val SWP_FRAMECHANGED = 0x0020
    private const val SM_CXSIZEFRAME = 32
    private const val SM_CYSIZEFRAME = 33
    private const val SM_CXPADDEDBORDER = 92
    private const val WM_NCLBUTTONDOWN = 0x00A1
    private const val HTCAPTION = 2
    private const val WM_BEGIN_MOVE = 0x8000 + 0x44

    private interface Extra : Library {
        fun IsZoomed(hwnd: HWND): Boolean
        fun GetDpiForWindow(hwnd: HWND): Int
        fun GetSystemMetricsForDpi(index: Int, dpi: Int): Int
        fun ReleaseCapture(): Boolean
    }

    private val extra: Extra by lazy { Native.load("user32", Extra::class.java, W32APIOptions.DEFAULT_OPTIONS) }

    // Held for the life of the window: if these were collected, the native side would call into freed memory.
    private val installed = mutableMapOf<Long, WinUser.WindowProc>()

    /** The window's style bits, for checking what a window manager will see. */
    fun styleOf(window: ComposeWindow): Int = User32.INSTANCE.GetWindowLong(HWND(Pointer(window.windowHandle)), GWL_STYLE)

    const val SIZING_FRAME = WS_THICKFRAME

    /**
     * Returns false, leaving the window as it was, if anything is unavailable. A plain frame beats a broken one.
     *
     * A window that isn't [resizable] gets no sizing frame and no maximize box. GlazeWM opens a window without
     * WS_THICKFRAME as floating instead of tiling it (`window_state_to_create` in its `manage_window.rs`), so the setup
     * keeps its own size and can be dragged anywhere.
     */
    fun install(window: ComposeWindow, resizable: Boolean = true, onError: (Throwable) -> Unit): Boolean = try {
        val handle = window.windowHandle
        val hwnd = HWND(Pointer(handle))
        val user32 = User32.INSTANCE
        val original = user32.GetWindowLongPtr(hwnd, GWLP_WNDPROC).toPointer()
        val proc = WinUser.WindowProc { h, message, wParam, lParam ->
            if (message == WM_NCCALCSIZE && wParam.toLong() != 0L) {
                onCalcSize(h, lParam)
                LRESULT(0)
            } else if (message == WM_BEGIN_MOVE) {
                beginSystemMove(h)
                LRESULT(0)
            } else {
                user32.CallWindowProc(original, h, message, wParam, lParam)
            }
        }
        installed[handle] = proc
        user32.SetWindowLongPtr(hwnd, GWLP_WNDPROC, CallbackReference.getFunctionPointer(proc))
        val style = user32.GetWindowLong(hwnd, GWL_STYLE)
        val next = if (resizable) style or WS_CAPTION or WS_THICKFRAME or WS_MINIMIZEBOX or WS_MAXIMIZEBOX
        else (style or WS_CAPTION or WS_MINIMIZEBOX) and (WS_THICKFRAME or WS_MAXIMIZEBOX).inv()
        user32.SetWindowLong(hwnd, GWL_STYLE, next)
        user32.SetWindowPos(hwnd, null, 0, 0, 0, 0, SWP_NOMOVE or SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE or SWP_FRAMECHANGED)
        true
    } catch (e: Throwable) {
        onError(e)
        false
    }

    /**
     * Continues a drag as the system's own window move, exactly as if it had started on a native title bar. Window
     * managers such as GlazeWM and Windows' snapping only recognise a move made this way. Moving the window by hand with
     * setLocation would look right until the window manager put it back.
     *
     * This has to run on the thread that owns the window, which is the only one that can release the mouse capture and
     * enter the system's move loop. Posting a message gets it there from the UI thread.
     */
    fun startSystemMove(window: ComposeWindow) {
        User32.INSTANCE.PostMessage(HWND(Pointer(window.windowHandle)), WM_BEGIN_MOVE, WPARAM(0), LPARAM(0))
    }

    private fun beginSystemMove(hwnd: HWND) {
        val user32 = User32.INSTANCE
        val cursor = WinDef.POINT()
        if (!user32.GetCursorPos(cursor)) return
        extra.ReleaseCapture()
        val position = (cursor.x and 0xFFFF).toLong() or ((cursor.y and 0xFFFF).toLong() shl 16)
        user32.DefWindowProc(hwnd, WM_NCLBUTTONDOWN, WPARAM(HTCAPTION.toLong()), LPARAM(position))
    }

    /**
     * The proposed client rectangle stays the whole window, except when maximized: Windows then places the frame
     * outside the screen, so without this inset the edges of the app would be cut off.
     */
    private fun onCalcSize(hwnd: HWND, lParam: LPARAM) {
        if (!extra.IsZoomed(hwnd)) return
        val dpi = extra.GetDpiForWindow(hwnd)
        val padding = extra.GetSystemMetricsForDpi(SM_CXPADDEDBORDER, dpi)
        val x = extra.GetSystemMetricsForDpi(SM_CXSIZEFRAME, dpi) + padding
        val y = extra.GetSystemMetricsForDpi(SM_CYSIZEFRAME, dpi) + padding
        // NCCALCSIZE_PARAMS starts with the RECT to adjust: left, top, right, bottom.
        val rect = Pointer(lParam.toLong())
        rect.setInt(0, rect.getInt(0) + x)
        rect.setInt(4, rect.getInt(4) + y)
        rect.setInt(8, rect.getInt(8) - x)
        rect.setInt(12, rect.getInt(12) - y)
    }
}
