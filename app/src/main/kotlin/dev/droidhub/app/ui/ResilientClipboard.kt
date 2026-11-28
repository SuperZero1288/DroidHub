package dev.droidhub.app.ui

import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.NativeClipboard
import kotlinx.coroutines.delay

/**
 * Windows lets only one program hold the clipboard at a time, so opening it fails whenever another one has it, such as
 * a clipboard manager or a remote desktop tool. Unhandled, that exception would take the whole window down, for
 * something as small as pressing Ctrl+C on selected text. So it's tried again briefly, and then reported.
 */
class ResilientClipboard(private val delegate: Clipboard, private val onFailure: () -> Unit) : Clipboard {
    override val nativeClipboard: NativeClipboard get() = delegate.nativeClipboard

    override suspend fun getClipEntry(): ClipEntry? = runCatching { delegate.getClipEntry() }.getOrNull()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        repeat(ATTEMPTS) { attempt ->
            try {
                delegate.setClipEntry(clipEntry)
                return
            } catch (_: IllegalStateException) {
                if (attempt < ATTEMPTS - 1) delay(RETRY_MILLIS)
            }
        }
        onFailure()
    }

    private companion object {
        const val ATTEMPTS = 6
        const val RETRY_MILLIS = 100L
    }
}
