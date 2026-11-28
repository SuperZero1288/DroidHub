package dev.droidhub.model

import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
enum class AppLanguage { SYSTEM, JA, EN }

/**
 * User-overridable storage. A null path means "use the OS default". Every kind can point to a different
 * drive, so large images can live on D:\ while configuration stays in the profile.
 */
@Serializable
data class StoragePaths(
    val androidSdk: String? = null,
    val emulator: String? = null,
    val qemu: String? = null,
    val images: String? = null,
    val devices: String? = null,
    val downloads: String? = null,
    val logs: String? = null,
    val platformTools: String? = null,
    /**
     * Where a downloaded image goes unless another place is chosen for it. Null keeps the usual places: an official
     * image in the Android SDK, any other in [images].
     */
    val imageDownloads: String? = null,
)

@Serializable
enum class EmulatorDisplay { EMBEDDED, WINDOW }

@Serializable
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val storage: StoragePaths = StoragePaths(),
    val adbPathOverride: String? = null,
    val maxConcurrentDownloads: Int = 2,
    val includePreviewChannels: Boolean = false,
    /** Hashes of license texts the user accepted through the UI, keyed by license id. */
    val acceptedLicenses: Map<String, List<String>> = emptyMap(),
    val showUnsupportedImages: Boolean = false,
    /** Hides the getting-started steps on the Dashboard once the user has dismissed them. */
    val onboardingDismissed: Boolean = false,
    /** The tool setup has been offered once, by the setup or at first start, so it isn't offered by itself again. */
    val toolSetupOffered: Boolean = false,
    /**
     * The colour the theme is built from: null for DroidHub's own palette, [SYSTEM_ACCENT] for the OS's accent colour,
     * or "#RRGGBB".
     */
    val themeColor: String? = null,
    /**
     * Where the Android Emulator shows a device: in the app's side panel, or in its own window as before. New users
     * start inside the app; a saved choice stays as it was.
     */
    val emulatorDisplay: EmulatorDisplay = EmulatorDisplay.EMBEDDED,
    /** The screen panel on the right of the window is open. */
    val screenPanelOpen: Boolean = true,
    /** The first-start setup (language, look, emulator display, storage) has been finished or skipped. */
    val initialSetupDone: Boolean = false,
) {
    companion object {
        const val SYSTEM_ACCENT = "system"
    }
}
