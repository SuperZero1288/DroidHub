package dev.droidhub.app

import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.NativeClipboard
import dev.droidhub.app.ui.ResilientClipboard
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class ResilientClipboardTest {
    private class Busy(var failures: Int) : Clipboard {
        var tries = 0
        var written = 0
        override val nativeClipboard: NativeClipboard get() = error("unused")
        override suspend fun getClipEntry(): ClipEntry? = error("cannot open system clipboard")
        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            tries++
            if (failures-- > 0) throw IllegalStateException("cannot open system clipboard")
            written++
        }
    }

    @Test
    fun `a clipboard held for a moment by another program is tried again`() = runBlocking<Unit> {
        val busy = Busy(failures = 2)
        var failed = 0
        ResilientClipboard(busy) { failed++ }.setClipEntry(null)
        assertEquals(1, busy.written)
        assertEquals(0, failed)
    }

    @Test
    fun `a clipboard that stays busy is reported and doesn't take the window down`() = runBlocking<Unit> {
        val busy = Busy(failures = Int.MAX_VALUE)
        var failed = 0
        ResilientClipboard(busy) { failed++ }.setClipEntry(null)
        assertEquals(0, busy.written)
        assertEquals(1, failed)
    }

    @Test
    fun `reading a busy clipboard gives nothing instead of an exception`() = runBlocking<Unit> {
        assertEquals(null, ResilientClipboard(Busy(0)) {}.getClipEntry())
    }
}
