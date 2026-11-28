package dev.droidhub.engine.qemu

import dev.droidhub.model.ImageFormat
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path

/** How DroidHub can use an image file. */
enum class ImageAction { BOOT_DIRECTLY, CONVERT_THEN_BOOT, NOT_BOOTABLE }

data class ImageInspection(
    val format: ImageFormat,
    val action: ImageAction,
    val qemuFormat: String?,
    val explanationJa: String,
    val explanationEn: String,
)

/**
 * Classifies disk images by their content signature, not by extension, so a renamed file still gets the right
 * handling. The offsets come from each format's published specification.
 */
object ImageInspector {
    fun detect(file: Path): ImageFormat {
        if (!Files.isRegularFile(file)) return ImageFormat.UNKNOWN
        val size = Files.size(file)
        RandomAccessFile(file.toFile(), "r").use { raf ->
            fun bytesAt(offset: Long, count: Int): ByteArray? {
                if (offset < 0 || offset + count > size) return null
                raf.seek(offset)
                return ByteArray(count).also { raf.readFully(it) }
            }
            fun matches(offset: Long, expected: ByteArray) = bytesAt(offset, expected.size)?.contentEquals(expected) == true
            fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

            return when {
                matches(0, byteArrayOf('Q'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 0xFB.toByte())) -> ImageFormat.QCOW2
                matches(0, ascii("vhdxfile")) -> ImageFormat.VHDX
                matches(0, ascii("KDMV")) || matches(0, ascii("# Disk DescriptorFile")) -> ImageFormat.VMDK
                matches(0x40, byteArrayOf(0x7F, 0x10, 0xDA.toByte(), 0xBE.toByte())) -> ImageFormat.VDI
                matches(0, ascii("ANDROID!")) -> ImageFormat.ANDROID_BOOT
                // Sparse magic 0xED26FF3A is stored little-endian.
                matches(0, byteArrayOf(0x3A, 0xFF.toByte(), 0x26, 0xED.toByte())) -> ImageFormat.ANDROID_SPARSE
                matches(0x8001, ascii("CD001")) -> ImageFormat.ISO
                matches(size - 512, ascii("conectix")) || matches(0, ascii("conectix")) -> ImageFormat.VHD
                matches(0, byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4)) -> ImageFormat.ZIP_ARCHIVE
                matches(510, byteArrayOf(0x55, 0xAA.toByte())) -> ImageFormat.RAW
                else -> ImageFormat.UNKNOWN
            }
        }
    }

    fun inspect(file: Path): ImageInspection = plan(detect(file))

    fun plan(format: ImageFormat): ImageInspection = when (format) {
        ImageFormat.ISO -> ImageInspection(format, ImageAction.BOOT_DIRECTLY, "raw",
            "ISO: QEMU の CD-ROM として直接起動します。", "ISO: boots directly as a QEMU CD-ROM.")
        ImageFormat.QCOW2 -> ImageInspection(format, ImageAction.BOOT_DIRECTLY, "qcow2",
            "QCOW2: QEMU で直接起動します。スナップショットにも対応します。", "QCOW2: boots directly in QEMU, with snapshot support.")
        ImageFormat.RAW -> ImageInspection(format, ImageAction.BOOT_DIRECTLY, "raw",
            "RAW / IMG: 差分ディスク経由で起動します (元ファイルは変更しません)。", "RAW / IMG: boots through an overlay disk; the original file isn't modified.")
        ImageFormat.VHD -> ImageInspection(format, ImageAction.CONVERT_THEN_BOOT, "vpc",
            "VHD: qemu-img で QCOW2 に変換してから起動します。", "VHD: converted to QCOW2 with qemu-img before booting.")
        ImageFormat.VHDX -> ImageInspection(format, ImageAction.CONVERT_THEN_BOOT, "vhdx",
            "VHDX: qemu-img で QCOW2 に変換してから起動します。", "VHDX: converted to QCOW2 with qemu-img before booting.")
        ImageFormat.VMDK -> ImageInspection(format, ImageAction.CONVERT_THEN_BOOT, "vmdk",
            "VMDK: qemu-img で QCOW2 に変換してから起動します。", "VMDK: converted to QCOW2 with qemu-img before booting.")
        ImageFormat.VDI -> ImageInspection(format, ImageAction.CONVERT_THEN_BOOT, "vdi",
            "VDI: qemu-img で QCOW2 に変換してから起動します。", "VDI: converted to QCOW2 with qemu-img before booting.")
        ImageFormat.ANDROID_SPARSE -> ImageInspection(format, ImageAction.NOT_BOOTABLE, null,
            "Android sparse イメージは単体では起動できません。AVD 用の完全なイメージ、またはディスク全体のイメージが必要です。",
            "An Android sparse image can't boot by itself. A full AVD image or whole-disk image is required.")
        ImageFormat.ANDROID_BOOT -> ImageInspection(format, ImageAction.NOT_BOOTABLE, null,
            "Android boot イメージ単体では起動できません。カーネルとシステムパーティションを含む完全なイメージが必要です。",
            "An Android boot image can't boot by itself. A complete image with kernel and system partitions is required.")
        ImageFormat.ZIP_ARCHIVE -> ImageInspection(format, ImageAction.NOT_BOOTABLE, null,
            "ZIP は直接起動できません。展開し、中のディスクイメージ (qcow2 / img / iso) を追加してください。",
            "ZIP can't boot directly. Extract it and add the disk image inside (qcow2 / img / iso).")
        else -> ImageInspection(format, ImageAction.NOT_BOOTABLE, null,
            "形式を判定できませんでした。起動可能なディスクイメージではない可能性があります。",
            "Couldn't identify the format. This may not be a bootable disk image.")
    }
}
