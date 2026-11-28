package dev.droidhub.platform

import java.nio.file.Path
import kotlin.io.path.exists

/**
 * The app's name as users see it, in one place, since it's still a working title. The code keeps its own package name
 * (dev.droidhub), which nobody sees.
 */
object AppIdentity {
    const val NAME = "DroidHub"

    /** The name before it, whose folders and installation are taken over rather than left behind. */
    const val LEGACY_NAME = "DroidLab"

    /**
     * The app's folder under [base]: the new name's, unless only the old one exists. Devices and images can be many
     * gigabytes, so they stay where they are instead of being moved, and nothing a user has is put at risk.
     */
    fun folder(base: Path, name: String = NAME, legacy: String = LEGACY_NAME): Path {
        val current = base.resolve(name)
        val old = base.resolve(legacy)
        return if (!current.exists() && old.exists()) old else current
    }
}
