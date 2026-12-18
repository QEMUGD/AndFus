package org.qemugd.andfus

import android.content.ContentResolver
import android.net.Uri
import java.io.InputStream
import java.nio.charset.Charset

data class ImageReport(
    val sizeBytes: Long,
    val format: String,
    val partitionScheme: String,
    val bootable: String,
    val volumeLabel: String,
    val details: String
)

object ImageInspector {
    private val ascii: Charset = Charsets.US_ASCII

    fun inspect(resolver: ContentResolver, uri: Uri): ImageReport {
        val size = try {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        } catch (_: Exception) {
            -1L
        }

        val header = ByteArray(1024)
        var isoFormat = false
        var isoBootable = false
        var udfPresent = false
        var volumeLabel = ""
        var partitionScheme = "Not detected"
        var format = "Unknown disk image"
        val details = mutableListOf<String>()

        resolver.openInputStream(uri).use { raw ->
            val input = requireNotNull(raw) { "Unable to open image for inspection." }
            val headerBytes = readUpTo(input, header)

            val hasMbrSignature = headerBytes >= 512 &&
                header[510] == 0x55.toByte() && header[511] == 0xAA.toByte()
            val mbrCount = if (hasMbrSignature) countMbrPartitions(header) else 0
            val active = if (hasMbrSignature) hasActiveMbrPartition(header) else false

            if (headerBytes >= 1024 && String(header, 512, 8, ascii) == "EFI PART") {
                partitionScheme = "GPT"
                format = "GPT disk image"
                details.add("GPT header found at LBA 1")
            } else if (hasMbrSignature) {
                partitionScheme = "MBR"
                format = "MBR disk image"
                details.add(mbrCount.toString() + " MBR partition entries")
                if (active) details.add("Active partition flag found")
            }

            val isoStart = 16L * 2048L
            skipFully(input, (isoStart - headerBytes).coerceAtLeast(0))
            var descriptorCount = 0
            while (descriptorCount < 64) {
                val descriptor = ByteArray(2048)
                if (!readExactly(input, descriptor)) break
                val id = String(descriptor, 1, 5, ascii)
                if (id == "CD001") {
                    isoFormat = true
                    when (descriptor[0].toInt() and 0xFF) {
                        0 -> {
                            val systemId = String(descriptor, 7, 23, ascii).trim()
                            if (systemId.startsWith("EL TORITO SPECIFICATION")) {
                                isoBootable = true
                                details.add("El Torito boot record found")
                            }
                        }
                        1 -> {
                            volumeLabel = String(descriptor, 40, 32, ascii).trim()
                        }
                        255 -> break
                    }
                } else {
                    val identifier = String(descriptor, 1, 5, ascii)
                    if (identifier == "BEA01" || identifier == "NSR02" || identifier == "NSR03") {
                        udfPresent = true
                    }
                    if (descriptor.all { it == 0.toByte() }) break
                }
                descriptorCount++
            }
        }

        if (isoFormat) {
            format = if (udfPresent) "ISO 9660 / UDF image" else "ISO 9660 image"
            partitionScheme = "Optical-disc layout"
        }
        if (udfPresent && !isoFormat) format = "UDF image"

        val bootable = when {
            isoBootable -> "El Torito boot record found"
            partitionScheme == "MBR" && details.contains("Active partition flag found") ->
                "Active MBR partition (boot files not verified)"
            partitionScheme == "GPT" -> "GPT layout found (EFI boot files not verified)"
            else -> "Not confirmed by image metadata"
        }

        if (volumeLabel.isBlank()) volumeLabel = "Not found"
        if (details.isEmpty()) details.add("No recognized boot or partition metadata found")

        return ImageReport(
            sizeBytes = size,
            format = format,
            partitionScheme = partitionScheme,
            bootable = bootable,
            volumeLabel = volumeLabel,
            details = details.joinToString(" · ")
        )
    }

    private fun readUpTo(input: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) break
            if (count > 0) offset += count
        }
        return offset
    }

    private fun readExactly(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) return false
            if (count > 0) offset += count
        }
        return true
    }

    private fun skipFully(input: InputStream, amount: Long) {
        var remaining = amount
        val scratch = ByteArray(4096)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val count = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (count < 0) return
                remaining -= count
            }
        }
    }

    private fun countMbrPartitions(header: ByteArray): Int {
        var count = 0
        for (index in 0 until 4) {
            val offset = 446 + index * 16
            val type = header[offset + 4].toInt() and 0xFF
            val sectors = (header[offset + 12].toLong() and 0xFF) or
                ((header[offset + 13].toLong() and 0xFF) shl 8) or
                ((header[offset + 14].toLong() and 0xFF) shl 16) or
                ((header[offset + 15].toLong() and 0xFF) shl 24)
            if (type != 0 && sectors != 0L) count++
        }
        return count
    }

    private fun hasActiveMbrPartition(header: ByteArray): Boolean =
        (0 until 4).any { index -> header[446 + index * 16] == 0x80.toByte() }
}
