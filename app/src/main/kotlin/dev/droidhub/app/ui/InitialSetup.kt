package dev.droidhub.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewSidebar
import androidx.compose.material.icons.outlined.Window
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import dev.droidhub.model.AppLanguage
import dev.droidhub.model.EmulatorDisplay
import dev.droidhub.model.ThemeMode
import dev.droidhub.services.DroidHub

/** The first-start setup's pages, in order. What to install is the installer's job, so it isn't asked here. */
enum class InitialSetupStep { LANGUAGE, LOOK, EMULATOR, STORAGE, USAGE, DONE }

/**
 * The first-start setup: language, look, where the emulator shows a device, where the big files go, and how much
 * detail to show. Every choice applies at once, so the language and colours change while it's open, and Settings
 * holds the same choices afterwards. Skipping keeps what's there.
 */
@Composable
fun InitialSetup(lab: DroidHub, topInset: Dp, startAt: InitialSetupStep = InitialSetupStep.LANGUAGE, onFinish: () -> Unit) {
    val settings by lab.settings.collectAsState()
    var step by remember { mutableStateOf(startAt) }
    var forward by remember { mutableStateOf(true) }
    val steps = InitialSetupStep.entries
    fun go(to: InitialSetupStep) {
        forward = to.ordinal > step.ordinal
        step = to
    }
    fun finish() {
        lab.updateSettings { it.copy(initialSetupDone = true) }
        onFinish()
    }

    Column(Modifier.fillMaxSize()) {
        Surface(
            Modifier.weight(1f).fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = topInset),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(WindowCornerRadius - 8.dp),
        ) {
            Column(Modifier.fillMaxSize()) {
                val progress by animateFloatAsState((step.ordinal + 1f) / steps.size, AppMotion.settle(), label = "initialSetupProgress")
                LinearWavyProgressIndicator(progress = { progress }, Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 20.dp))
                AnimatedContent(step, Modifier.weight(1f), transitionSpec = { AppMotion.sharedAxis(forward) }, label = "initialSetupStep") { current ->
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
                        Column(
                            Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 28.dp, vertical = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            when (current) {
                                InitialSetupStep.LANGUAGE -> LanguageStep(settings.language) { v -> lab.updateSettings { it.copy(language = v) } }
                                InitialSetupStep.LOOK -> LookStep(settings.theme, settings.themeColor, { v -> lab.updateSettings { it.copy(theme = v) } }) { v -> lab.updateSettings { it.copy(themeColor = v) } }
                                InitialSetupStep.EMULATOR -> EmulatorStep(settings.emulatorDisplay) { v -> lab.updateSettings { it.copy(emulatorDisplay = v) } }
                                InitialSetupStep.STORAGE -> StorageStep(lab)
                                InitialSetupStep.USAGE -> UsageStep(lab)
                                InitialSetupStep.DONE -> DoneStep()
                            }
                        }
                    }
                }
            }
        }
        // The buttons sit outside the sheet, on the window's own colour, as on the setup's pages.
        AnimatedContent(step == InitialSetupStep.DONE, Modifier.fillMaxWidth(), transitionSpec = { fadeIn(AppMotion.effects()) togetherWith fadeOut(AppMotion.fastEffects()) }, label = "initialSetupFooter") { done ->
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (done) {
                    TextButton(onClick = { go(InitialSetupStep.USAGE) }) { Text(t("戻る", "Back")) }
                    Spacer(Modifier.weight(1f))
                    PrimaryAction(t("DroidHub を使い始める", "Start using DroidHub"), Icons.Outlined.RocketLaunch) { finish() }
                } else {
                    TextButton(onClick = { finish() }) { Text(t("スキップ", "Skip")) }
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${step.ordinal + 1} / ${steps.size - 1}",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (step.ordinal > 0) {
                        TextButton(onClick = { go(steps[step.ordinal - 1]) }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, null, Modifier.padding(end = 6.dp))
                            Text(t("戻る", "Back"))
                        }
                    }
                    PrimaryAction(t("次へ", "Next"), Icons.AutoMirrored.Outlined.ArrowForward) { go(steps[step.ordinal + 1]) }
                }
            }
        }
    }
}

@Composable
private fun LanguageStep(current: AppLanguage, onChange: (AppLanguage) -> Unit) {
    // Both languages at once: whoever opens this may not read the one the OS picked.
    Hero(Icons.Outlined.Translate, MaterialShapes.Sunny, t("DroidHub へようこそ", "Welcome to DroidHub"), "Welcome to DroidHub · 使う言語を選んでください / Choose a language", spinning = false)
    Text(
        t("いくつか設定してから始めます。どれもあとで「設定」から変えられます。", "A few choices first. Every one of them can be changed later in Settings."),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ChoiceCard(current == AppLanguage.SYSTEM, Icons.Outlined.Language, "OS に追従 / Follow the OS", t("Windows などの表示言語に合わせます。", "Matches the language your OS shows.")) { onChange(AppLanguage.SYSTEM) }
    ChoiceCard(current == AppLanguage.JA, Icons.Outlined.Translate, "日本語", null) { onChange(AppLanguage.JA) }
    ChoiceCard(current == AppLanguage.EN, Icons.Outlined.Translate, "English", null) { onChange(AppLanguage.EN) }
}

@Composable
private fun LookStep(theme: ThemeMode, color: String?, onTheme: (ThemeMode) -> Unit, onColor: (String?) -> Unit) {
    val strings = LocalStrings.current
    Hero(Icons.Outlined.Palette, MaterialShapes.Flower, t("見た目", "Look"), t("明るさと色を選びます。選ぶとすぐに変わります。", "Pick the brightness and colour. They change as you choose."), spinning = false)
    TermLabel(t("テーマ", "Theme"))
    Segmented(ThemeMode.entries, theme, { mode ->
        when (mode) {
            ThemeMode.SYSTEM -> strings.t("OS に追従", "Follow OS")
            ThemeMode.LIGHT -> strings.t("ライト", "Light")
            ThemeMode.DARK -> strings.t("ダーク", "Dark")
        }
    }, onTheme)
    TermLabel(t("テーマカラー", "Theme colour"), t("選んだ色から、Material の方法で明るさの違う配色一式を作ります。", "A whole set of colours is made from the one chosen, the way Material does it."))
    ThemeColorPicker(color, onColor)
}

@Composable
private fun EmulatorStep(current: EmulatorDisplay, onChange: (EmulatorDisplay) -> Unit) {
    Hero(Icons.Outlined.PhoneAndroid, MaterialShapes.Cookie7Sided, t("Android Emulator の表示", "Where the Android Emulator shows a device"), t("Google 公式の仮想端末を、どこに表示するかを選びます。", "Choose where Google's official virtual devices appear."), spinning = false)
    ChoiceCard(
        current == EmulatorDisplay.EMBEDDED, Icons.Outlined.ViewSidebar,
        t("DroidHub の中に表示", "Inside DroidHub"),
        t("エミュレーターのウィンドウを出さず、DroidHub の右側のパネルに表示して操作します。ウィンドウが増えずすっきりします。", "No emulator window: the device shows in the panel on DroidHub's right, and you use it there. No extra windows."),
    ) { onChange(EmulatorDisplay.EMBEDDED) }
    ChoiceCard(
        current == EmulatorDisplay.WINDOW, Icons.Outlined.Window,
        t("別のウィンドウ（従来どおり）", "Its own window (as before)"),
        t("エミュレーターが自分のウィンドウで表示します。エミュレーター本来の表示なので安定しています。", "The emulator shows the device in its own window. It's the emulator's own display, so it's stable."),
    ) { onChange(EmulatorDisplay.WINDOW) }
    EmulatorDisplayWarning()
}

@Composable
private fun StorageStep(lab: DroidHub) {
    val settings by lab.settings.collectAsState()
    val s = settings.storage
    fun set(change: (dev.droidhub.model.StoragePaths) -> dev.droidhub.model.StoragePaths) = lab.updateSettings { it.copy(storage = change(it.storage)) }
    Hero(Icons.Outlined.Folder, MaterialShapes.Pill, t("保存先", "Storage"), t("大きなファイルの置き場所です。空きの多いドライブを選んでください。", "Where the big files go. Pick a drive with plenty of free space."), spinning = false)
    Text(
        t(
            "Android イメージ・仮想端末のデータ・ダウンロード中のファイルは、どれも 1 つで数 GB になることがあります。Emulator・Platform-Tools・QEMU の場所はインストーラーで選んだものを使い、あとから設定で移動できます。",
            "Android images, device data and downloads can each run to several GB. The Emulator, Platform-Tools and QEMU stay where the installer put them, and can be moved later in Settings.",
        ),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    lab.pathWarnings().forEach { Banner(BannerKind.WARNING, LocalStrings.current.t(it.ja, it.en)) }
    PathRow(lab, t("Android イメージ", "Android images"), lab.paths.images, s.images) { v -> set { it.copy(images = v) } }
    PathRow(lab, t("仮想端末データ", "Device data"), lab.paths.devices, s.devices) { v -> set { it.copy(devices = v) } }
    PathRow(lab, t("ダウンロード", "Downloads"), lab.paths.downloads, s.downloads) { v -> set { it.copy(downloads = v) } }
}

@Composable
private fun UsageStep(lab: DroidHub) {
    val settings by lab.settings.collectAsState()
    Hero(Icons.Outlined.Tune, MaterialShapes.Clover4Leaf, t("使い方に合わせる", "Fit it to how you work"), t("最初から何を表示するかを選びます。", "Choose what shows from the start."), spinning = false)
    SwitchRow(
        t("画面パネルを開いておく", "Keep the screen panel open"),
        t("ウィンドウの右側に、端末の画面を表示するパネルを置きます。", "Keeps the panel that shows a device's screen on the window's right."),
        settings.screenPanelOpen,
    ) { v -> lab.updateSettings { it.copy(screenPanelOpen = v) } }
    SwitchRow(
        t("プレビュー版を既定で表示", "Show previews by default"),
        t("カタログに、まだ正式公開されていない Android も並べます。", "Lists Android versions that aren't released yet in the catalog too."),
        settings.includePreviewChannels,
    ) { v -> lab.updateSettings { it.copy(includePreviewChannels = v) } }
}

@Composable
private fun DoneStep() {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Celebration()
        Text(t("準備ができました", "You're all set"), style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
        Text(
            t("ここで選んだことは「設定」でいつでも変えられます。この画面は「設定」の「初期設定をやり直す」からもう一度開けます。", "Everything chosen here can be changed in Settings at any time, and \"Run the setup again\" there opens these pages once more."),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
}

/** One choice of several, as a card: the chosen one turns from a circle into a cookie with a check. */
@Composable
private fun ChoiceCard(selected: Boolean, icon: ImageVector, title: String, detail: String?, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(if (selected) scheme.secondaryContainer else scheme.surfaceContainerLow, AppMotion.effects(), label = "choiceCard")
    val polygon: RoundedPolygon = if (selected) MaterialShapes.Cookie9Sided else MaterialShapes.Circle
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton },
        shape = MaterialTheme.shapes.large,
        color = container,
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            MorphingIcon(
                if (selected) Icons.Outlined.Check else icon, polygon,
                if (selected) scheme.primary else scheme.surfaceContainerHighest,
                if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                size = 40.dp,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            }
        }
    }
}
