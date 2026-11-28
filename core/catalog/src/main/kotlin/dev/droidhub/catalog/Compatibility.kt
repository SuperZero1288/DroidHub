package dev.droidhub.catalog

import dev.droidhub.model.Abi
import dev.droidhub.model.EngineKind
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.SystemImage
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostInfo

enum class CompatLevel { ACCELERATED, SOFTWARE_ONLY, UNSUPPORTED, UNKNOWN }

data class Compatibility(val level: CompatLevel, val ja: String, val en: String)

/** Whether an image can run on this host, per the requirements in Google's acceleration docs and SDK metadata. */
object HostCompatibility {
    fun evaluate(image: SystemImage, host: HostInfo, emulatorPublishedForHost: Boolean): Compatibility {
        if (image.baseStatus == ImageStatus.SOURCE_ONLY) return Compatibility(
            CompatLevel.UNKNOWN, "ソースからビルドするまで判定できません。", "Can't be judged until built from source.",
        )
        return when (image.engine) {
            EngineKind.GOOGLE_EMULATOR -> emulator(image, host, emulatorPublishedForHost)
            EngineKind.QEMU -> qemu(image, host)
        }
    }

    private fun emulator(image: SystemImage, host: HostInfo, published: Boolean): Compatibility {
        if (!published) return Compatibility(
            CompatLevel.UNSUPPORTED,
            "${host.label} 向けの Android Emulator は配布されていません。",
            "The Android Emulator is not published for ${host.label}.",
        )
        val abi = image.abi
        return when (host.arch) {
            HostArch.X86_64 -> if (abi == Abi.X86 || abi == Abi.X86_64) Compatibility(
                CompatLevel.ACCELERATED, "ハードウェア支援で動作します。", "Runs with hardware acceleration.",
            ) else Compatibility(
                CompatLevel.UNSUPPORTED,
                "${abi.id} イメージは x86_64 ホストではハードウェア支援を利用できません。x86 / x86_64 イメージを選んでください。",
                "${abi.id} images can't use VM acceleration on an x86_64 host. Choose an x86 or x86_64 image.",
            )
            HostArch.ARM64 -> if (abi == Abi.ARM64_V8A && (image.apiLevel ?: 0) >= 21) Compatibility(
                CompatLevel.ACCELERATED, "ハードウェア支援で動作します。", "Runs with hardware acceleration.",
            ) else Compatibility(
                CompatLevel.UNSUPPORTED,
                "ARM64 ホストでは API 21 以上の arm64-v8a イメージが必要です。",
                "ARM64 hosts need an arm64-v8a image at API 21 or higher.",
            )
        }
    }

    private fun qemu(image: SystemImage, host: HostInfo): Compatibility {
        val abi = image.abi
        val native = when (host.arch) {
            HostArch.X86_64 -> abi == Abi.X86 || abi == Abi.X86_64
            HostArch.ARM64 -> abi == Abi.ARM64_V8A
        }
        return if (native) Compatibility(
            CompatLevel.ACCELERATED, "QEMU のハードウェア支援で動作する構成です。", "Configured for QEMU with hardware acceleration.",
        ) else Compatibility(
            CompatLevel.SOFTWARE_ONLY,
            "${abi.id} はこのホストでは QEMU のソフトウェアエミュレーション (TCG) となり非常に低速です。",
            "${abi.id} needs QEMU software emulation (TCG) on this host and will be very slow.",
        )
    }
}
