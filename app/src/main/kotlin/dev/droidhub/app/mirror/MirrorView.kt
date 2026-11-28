package dev.droidhub.app.mirror

import androidx.compose.runtime.collectAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.droidhub.adb.ScrcpyProtocol
import dev.droidhub.adb.ScrcpySession
import dev.droidhub.engine.emulator.EmulatorControl
import dev.droidhub.engine.emulator.EmulatorDiscovery
import dev.droidhub.app.ui.AppMotion
import dev.droidhub.app.ui.Banner
import dev.droidhub.app.ui.BannerKind
import dev.droidhub.app.ui.IconAction
import dev.droidhub.app.ui.LocalStrings
import dev.droidhub.app.ui.TonalAction
import dev.droidhub.app.ui.t
import dev.droidhub.services.DroidHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Image as SkiaImage

sealed interface MirrorState {
    data object Idle : MirrorState
    data class Preparing(val ja: String, val en: String) : MirrorState
    /** [reduced]: the encoder only took the small settings, so the picture is smaller than usual. */
    data class Running(val deviceName: String, val reduced: Boolean = false) : MirrorState
    data class Failed(val message: String) : MirrorState

    /** FFmpeg isn't available for this OS and CPU. */
    data object Unavailable : MirrorState

    /** The device runs an Android older than the mirroring server supports. [release] is what it calls itself, as "4.4". */
    data class TooOld(val release: String?, val sdk: Int) : MirrorState
}

/**
 * One device's screen, mirrored and controlled. An emulator whose gRPC service DroidHub can reach is shown through
 * the emulator itself, at the panel's size and on any Android version; anything else through scrcpy's server. The
 * newest frame replaces the last, so a slow redraw shows less often rather than falling behind.
 */
@Stable
class MirrorController(private val lab: DroidHub, val serial: String, private val scope: CoroutineScope) {
    var state by mutableStateOf<MirrorState>(MirrorState.Idle)
        private set
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set
    var frameSize by mutableStateOf(IntSize.Zero)
        private set
    @Volatile private var link: MirrorLink? = null
    private var job: Job? = null
    @Volatile private var viewport = IntSize.Zero

    /** Input goes out in order, one at a time, off the UI thread. */
    private val input = kotlinx.coroutines.channels.Channel<() -> Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private val sender: (() -> Unit) -> Unit = { action -> input.trySend(action) }

    init {
        scope.launch(Dispatchers.IO) { for (action in input) runCatching { action() } }
    }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            try {
                val opened = openEmulator() ?: openScrcpy() ?: return@launch
                link = opened
                if (viewport.width > 0) opened.viewport(viewport.width, viewport.height)
                state = MirrorState.Running(opened.deviceName, reduced = opened.reduced)
                // A sleeping screen mirrors as black, so it's woken first. WAKEUP does nothing to a screen that's on.
                opened.key(KEYCODE_WAKEUP, 0)
                opened.pump({ isActive }) { image, size ->
                    frameSize = size
                    frame = image
                }
            } catch (e: Exception) {
                if (isActive) {
                    // What the other side said explains far more than the socket closing ("EOFException").
                    val said = link?.log().orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
                    lab.log.warn("Mirror", "Mirroring $serial ended: $e" + said.takeLast(12).joinToString("") { "\n  $it" })
                    state = MirrorState.Failed(link?.failure() ?: e.message ?: e.javaClass.simpleName)
                }
            } finally {
                link?.let { runCatching { it.close() } }
                link = null
            }
        }
    }

    /** The emulator's own gRPC service, when this is an emulator started with it (DroidHub starts them that way). */
    private fun openEmulator(): MirrorLink? {
        val port = EmulatorDiscovery.consolePort(serial) ?: return null
        val endpoint = EmulatorDiscovery.find(lab.backend.emulatorDiscoveryDirs(), port) ?: return null
        state = MirrorState.Preparing("エミュレーターに接続しています", "Connecting to the emulator")
        val control = EmulatorControl(endpoint)
        return try {
            // Android's own size of the screen in use first: a folded foldable's outer screen isn't what the
            // emulator's service reports. The service's answer is there for when adb can't say.
            val (width, height) = kotlinx.coroutines.runBlocking { lab.adbClient.shell(serial, "wm size", timeoutMillis = 10_000).stdout }
                .let { dev.droidhub.adb.parseWmSize(it, physical = true) }
                ?: control.displaySize() ?: error("The emulator didn't give its screen size")
            EmulatorLink(control, serial, IntSize(width, height), sender) { command ->
                kotlinx.coroutines.runBlocking { lab.adbClient.shell(serial, command, timeoutMillis = 10_000).combined }
                    .also { reply -> if (reply.isNotBlank() && !command.startsWith("dumpsys")) lab.log.info("Mirror", "$serial: `$command` said: ${reply.trim().take(200)}") }
            }
        } catch (e: Exception) {
            // Mirroring still works through scrcpy, as before.
            lab.log.warn("Mirror", "The emulator's own screen isn't available for $serial, using scrcpy: $e")
            runCatching { control.close() }
            null
        }
    }

    private suspend fun openScrcpy(): MirrorLink? {
        if (!H264Decoder.available(lab.paths.cache.resolve("javacpp"))) {
            state = MirrorState.Unavailable
            return null
        }
        // The server is a Java program for Android 5.0 and later; older ones can't run it at all.
        val sdk = lab.adbClient.getProp(serial, "ro.build.version.sdk")?.trim()?.toIntOrNull()
        if (sdk != null && sdk < ScrcpyProtocol.MIN_SDK) {
            state = MirrorState.TooOld(lab.adbClient.getProp(serial, "ro.build.version.release")?.trim()?.ifBlank { null }, sdk)
            return null
        }
        state = MirrorState.Preparing("ミラーリング用のサーバーを準備しています", "Getting the mirroring server ready")
        val jar = lab.mirror.ensureServer()
        state = MirrorState.Preparing("端末に接続しています", "Connecting to the device")
        val s = ScrcpySession.open(lab.adbClient, serial, jar, scope, sdk, onRetry = {
            lab.log.info("Mirror", "The video encoder on $serial refused the usual settings; trying again within H.264 Level 2")
            state = MirrorState.Preparing("この端末の映像エンコーダーに合わせています", "Adjusting to this device's video encoder")
        })
        if (s.codec != ScrcpyProtocol.CODEC_H264) {
            s.close()
            error("Unexpected codec ${"%08x".format(s.codec)}")
        }
        return ScrcpyLink(s, sender)
    }

    fun stop() {
        job?.cancel()
        link?.let { runCatching { it.close() } }
        link = null
        state = MirrorState.Idle
    }

    fun restart() {
        stop()
        start()
    }

    /** The area the picture is shown in, in pixels. An emulator then sends pictures that fit it. */
    fun viewport(width: Int, height: Int) {
        viewport = IntSize(width, height)
        link?.viewport(width, height)
    }

    fun touch(action: Int, x: Float, y: Float) { link?.touch(action, x, y) }
    fun scroll(x: Float, y: Float, dx: Float, dy: Float) { link?.scroll(x, y, dx, dy) }
    fun key(keycode: Int, metaState: Int = 0) { link?.key(keycode, metaState) }
    fun text(value: String) { link?.text(value) }
    fun back() { link?.back() }
    fun notifications() { link?.notifications() }
    fun rotate() { link?.rotate() }

    /** The posture last asked for, so the switch shows it; null until one is. */
    var posture by mutableStateOf<Int?>(null)
        private set

    fun posture(value: Int) {
        posture = value
        link?.posture(value)
    }
}

private const val KEYCODE_WAKEUP = 224

/** Android key codes for the keys that don't type a character. */
private val SPECIAL_KEYS = mapOf(
    Key.Enter to 66, Key.NumPadEnter to 66, Key.Backspace to 67, Key.Delete to 112, Key.Tab to 61, Key.Escape to 111,
    Key.DirectionUp to 19, Key.DirectionDown to 20, Key.DirectionLeft to 21, Key.DirectionRight to 22,
    Key.MoveHome to 122, Key.MoveEnd to 123, Key.PageUp to 92, Key.PageDown to 93,
)

/**
 * The mirrored screen, scaled to fit, with the device's buttons beside it. A click is a tap, dragging swipes, the wheel
 * scrolls, a right click goes back, and typing goes to whatever has focus on the device.
 */
@Composable
fun MirrorPane(lab: DroidHub, serial: String, modifier: Modifier = Modifier, vertical: Boolean = false) {
    val controller = remember(serial) { MirrorController(lab, serial, lab.scope) }
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.stop() }
    }
    // A foldable DroidHub runs gets its fold switch, from the device's definition.
    val devices by lab.devices.devices.collectAsState()
    val runtime by lab.devices.runtime.collectAsState()
    val foldable = remember(devices, runtime, serial) { devices.firstOrNull { runtime[it.id]?.serial == serial }?.foldable }
    if (vertical) {
        // In the narrow side panel: the screen above, its buttons in a row below it.
        Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            MirrorScreen(controller, Modifier.weight(1f).fillMaxWidth())
            ReducedNote(controller)
            foldable?.let { FoldSwitch(controller, it) }
            MirrorButtons(controller, vertical = false)
        }
    } else {
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                MirrorScreen(controller, Modifier.weight(1f).fillMaxWidth())
                ReducedNote(controller)
                foldable?.let { FoldSwitch(controller, it) }
            }
            MirrorButtons(controller, vertical = true)
        }
    }
}

/** Closed, half open, open (or folded back, for one that folds outwards): the postures the device's definition lists. */
@Composable
private fun FoldSwitch(controller: MirrorController, model: dev.droidhub.model.FoldableModel) {
    val strings = LocalStrings.current
    val postures = remember(model) { model.hinge.postures.split(',').mapNotNull { it.trim().toIntOrNull() } }
    if (postures.size < 2) return
    val current = controller.posture ?: if (3 in postures) 3 else postures.last()
    dev.droidhub.app.ui.Segmented(postures, current, { p ->
        when (p) {
            1 -> strings.t("閉じる", "Closed")
            2 -> strings.t("半開き", "Half open")
            3 -> strings.t("開く", "Open")
            4 -> strings.t("外側に折る", "Folded back")
            else -> "$p"
        }
    }) { controller.posture(it) }
}

/** Says why the picture is small, when the device's encoder only took the small settings. */
@Composable
private fun ReducedNote(controller: MirrorController) {
    if ((controller.state as? MirrorState.Running)?.reduced != true) return
    Text(
        t(
            "この端末の映像エンコーダーは小さい画面にしか対応していないため、低い解像度で表示しています。",
            "This device's video encoder only handles small pictures, so the screen is shown at a low resolution.",
        ),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

@Composable
private fun MirrorScreen(controller: MirrorController, modifier: Modifier) {
    val focus = remember { FocusRequester() }
        BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
            val frame = controller.frame
            val size = controller.frameSize
            // An emulator sends its pictures at the size they're shown at, so they're as sharp as the panel allows.
            val boxWidth = constraints.maxWidth
            val boxHeight = constraints.maxHeight
            androidx.compose.runtime.LaunchedEffect(boxWidth, boxHeight) { controller.viewport(boxWidth, boxHeight) }
            AnimatedContent(controller.state::class to (frame != null), transitionSpec = { AppMotion.pageChange() }, label = "mirrorState") { _ ->
                when (val state = controller.state) {
                    is MirrorState.Running -> if (frame != null && size.width > 0) {
                        val scale = minOf(maxWidth.value / size.width, maxHeight.value / size.height)
                        Image(
                            frame, state.deviceName, contentScale = ContentScale.Fit,
                            modifier = Modifier.size((size.width * scale).dp, (size.height * scale).dp)
                                .clip(MaterialTheme.shapes.large)
                                .background(Color.Black)
                                .focusRequester(focus)
                                .focusable()
                                .onPreviewKeyEvent { e ->
                                    if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    val special = SPECIAL_KEYS[e.key]
                                    val meta = (if (e.isShiftPressed) 1 else 0) or (if (e.isAltPressed) 2 else 0) or (if (e.isCtrlPressed) 0x1000 else 0)
                                    when {
                                        special != null -> controller.key(special, meta)
                                        !e.isCtrlPressed && !e.isAltPressed && !e.isMetaPressed && e.utf16CodePoint >= 32 ->
                                            controller.text(String(Character.toChars(e.utf16CodePoint)))
                                        else -> return@onPreviewKeyEvent false
                                    }
                                    true
                                }
                                .pointerInput(controller) {
                                    awaitPointerEventScope {
                                        var pressed = false
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull() ?: continue
                                            val x = (change.position.x / this.size.width).coerceIn(0f, 1f)
                                            val y = (change.position.y / this.size.height).coerceIn(0f, 1f)
                                            when (event.type) {
                                                PointerEventType.Press -> {
                                                    runCatching { focus.requestFocus() }
                                                    if (event.buttons.isSecondaryPressed) controller.back()
                                                    else { pressed = true; controller.touch(ScrcpyProtocol.ACTION_DOWN, x, y) }
                                                }
                                                PointerEventType.Move -> if (pressed) controller.touch(ScrcpyProtocol.ACTION_MOVE, x, y)
                                                PointerEventType.Release -> if (pressed) { pressed = false; controller.touch(ScrcpyProtocol.ACTION_UP, x, y) }
                                                PointerEventType.Scroll -> controller.scroll(x, y, -change.scrollDelta.x, -change.scrollDelta.y)
                                            }
                                            change.consume()
                                        }
                                    }
                                },
                        )
                    } else Waiting(t("最初の画面を待っています", "Waiting for the first picture"))
                    is MirrorState.Preparing -> Waiting(LocalStrings.current.t(state.ja, state.en))
                    is MirrorState.Failed -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Banner(BannerKind.ERROR, t("ミラーリングできませんでした", "Mirroring stopped"), detail = state.message)
                        TonalAction(t("再接続", "Reconnect"), Icons.Outlined.Replay) { controller.restart() }
                    }
                    MirrorState.Unavailable -> Banner(
                        BannerKind.INFO, t("この環境ではミラーリングを使えません", "Mirroring isn't available here"),
                        detail = t("映像の復号に使う FFmpeg が、この OS と CPU 向けには配布されていません。", "FFmpeg, which decodes the video, isn't published for this OS and CPU."),
                    )
                    is MirrorState.TooOld -> Banner(
                        BannerKind.INFO, t("この端末の画面は表示できません", "This device's screen can't be shown"),
                        detail = t(
                            "画面の表示は Android 5.0 以上に対応しています。この端末は Android ${state.release ?: "?"}（API ${state.sdk}）です。",
                            "Showing the screen needs Android 5.0 or later. This device runs Android ${state.release ?: "?"} (API ${state.sdk}).",
                        ),
                        modifier = Modifier.padding(24.dp),
                    )
                    MirrorState.Idle -> Waiting(t("準備しています", "Getting ready"))
                }
            }
        }
}

/** The device's own buttons, in the order Android shows them, then the rest. */
@Composable
private fun MirrorButtons(controller: MirrorController, vertical: Boolean) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.extraLarge) {
            val buttons: @Composable () -> Unit = {
                val running = controller.state is MirrorState.Running
                IconAction(Icons.AutoMirrored.Outlined.ArrowBack, t("戻る", "Back"), enabled = running) { controller.back() }
                IconAction(Icons.Outlined.Circle, t("ホーム", "Home"), enabled = running) { controller.key(3) }
                IconAction(Icons.Outlined.CropSquare, t("最近のアプリ", "Recent apps"), enabled = running) { controller.key(187) }
                IconAction(Icons.Outlined.Notifications, t("通知を開く", "Open notifications"), enabled = running) { controller.notifications() }
                IconAction(Icons.Outlined.ScreenRotation, t("回転", "Rotate"), enabled = running) { controller.rotate() }
                IconAction(Icons.AutoMirrored.Outlined.VolumeUp, t("音量を上げる", "Volume up"), enabled = running) { controller.key(24) }
                IconAction(Icons.AutoMirrored.Outlined.VolumeDown, t("音量を下げる", "Volume down"), enabled = running) { controller.key(25) }
                IconAction(Icons.Outlined.PowerSettingsNew, t("電源ボタン", "Power button"), enabled = running) { controller.key(26) }
                IconAction(Icons.Outlined.Replay, t("再接続", "Reconnect")) { controller.restart() }
            }
            if (vertical) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) { buttons() }
            } else {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(0.dp)) { buttons() }
            }
        }
}

@Composable
private fun Waiting(text: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LoadingIndicator(Modifier.size(56.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
