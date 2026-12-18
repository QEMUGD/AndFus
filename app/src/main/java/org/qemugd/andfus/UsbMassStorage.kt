package org.qemugd.andfus

import android.content.ContentResolver
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.Uri
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CancellationException

data class UsbProbeResult(
    val vendor: String,
    val product: String,
    val revision: String,
    val blockSize: Long,
    val totalBlocks: Long,
    val capacityBytes: Long,
    val details: String
)

data class FlashResult(
    val bytesWritten: Long,
    val capacityBytes: Long,
    val blockSize: Long,
    val verifiedBytes: Long
)

object UsbMassStorage {
    private const val CBW_SIGNATURE = 0x43425355
    private const val CSW_SIGNATURE = 0x53425355
    private const val TIMEOUT_MS = 15000
    private const val INQUIRY_LENGTH = 36
    private const val MAX_USB_TRANSFER = 16 * 1024
    private val nextTag = AtomicInteger(1)

    fun probe(manager: UsbManager, device: UsbDevice): UsbProbeResult {
        val candidate = findMassStorageInterface(device)
            ?: throw IllegalStateException("No USB Mass Storage BOT interface was found.")
        val connection = manager.openDevice(device)
            ?: throw IllegalStateException("Android could not open this USB device.")

        try {
            claim(connection, candidate)
            val inquiry = executeDataIn(
                connection,
                candidate.input,
                candidate.output,
                byteArrayOf(0x12, 0x00, 0x00, 0x00, INQUIRY_LENGTH.toByte(), 0x00),
                INQUIRY_LENGTH
            )
            val inquiryData = requireSuccessful(inquiry, "SCSI INQUIRY")
            if (inquiryData.size < INQUIRY_LENGTH) {
                throw IllegalStateException("The device returned a short SCSI INQUIRY response.")
            }

            val capacityCommand = ByteArray(10).apply { this[0] = 0x25 }
            val capacityData = requireSuccessful(
                executeDataIn(connection, candidate.input, candidate.output, capacityCommand, 8),
                "SCSI READ CAPACITY(10)"
            )
            if (capacityData.size < 8) {
                throw IllegalStateException("The device returned a short READ CAPACITY response.")
            }

            val lastLba = readUnsignedBigEndian(capacityData, 0, 4)
            val blockSize = readUnsignedBigEndian(capacityData, 4, 4)
            if (blockSize <= 0L || blockSize > MAX_USB_TRANSFER) {
                throw IllegalStateException("Unsupported logical block size: ${blockSize} bytes.")
            }
            if (lastLba == 0xFFFFFFFFL) {
                throw IllegalStateException("This drive requires READ CAPACITY(16); capacities at or above 2 TiB are not supported yet.")
            }

            val totalBlocks = lastLba + 1
            if (totalBlocks > Long.MAX_VALUE / blockSize) {
                throw IllegalStateException("The drive reported an invalid capacity.")
            }
            return UsbProbeResult(
                vendor = asciiField(inquiryData, 8, 8),
                product = asciiField(inquiryData, 16, 16),
                revision = asciiField(inquiryData, 32, 4),
                blockSize = blockSize,
                totalBlocks = totalBlocks,
                capacityBytes = totalBlocks * blockSize,
                details = "SCSI INQUIRY and READ CAPACITY(10) completed"
            )
        } finally {
            releaseAndClose(connection, candidate)
        }
    }

    /**
     * Writes an image byte-for-byte from LBA 0 using SCSI WRITE(10).
     * This is raw/DD mode: it does not repartition, format, extract ISO files,
     * or install a separate bootloader.
     */
    fun flashRawImage(
        manager: UsbManager,
        device: UsbDevice,
        resolver: ContentResolver,
        imageUri: Uri,
        expectedCapacityBytes: Long,
        cancelRequested: AtomicBoolean,
        onProgress: (stage: String, completed: Long, total: Long) -> Unit
    ): FlashResult {
        val imageSize = resolver.openFileDescriptor(imageUri, "r")?.use { it.statSize }
            ?: -1L
        if (imageSize <= 0L) {
            throw IllegalStateException("The image size is unavailable or the image is empty.")
        }

        val probe = probe(manager, device)
        if (probe.capacityBytes != expectedCapacityBytes) {
            throw IllegalStateException("The USB device capacity changed after selection. Select the drive again.")
        }
        if (imageSize > probe.capacityBytes) {
            throw IllegalStateException(
                "Image is ${formatBytes(imageSize)} but the selected drive is only ${formatBytes(probe.capacityBytes)}."
            )
        }
        val blockSize = probe.blockSize.toInt()
        val totalBlocks = ((imageSize - 1L) / probe.blockSize) + 1L
        if (totalBlocks > probe.totalBlocks) {
            throw IllegalStateException("The image does not fit on the selected USB drive.")
        }
        if (totalBlocks > 0x1_0000_0000L) {
            throw IllegalStateException("This drive requires SCSI WRITE(16), which is not supported by this build.")
        }

        val candidate = findMassStorageInterface(device)
            ?: throw IllegalStateException("The USB Mass Storage BOT interface disappeared.")
        val connection = manager.openDevice(device)
            ?: throw IllegalStateException("Could not reopen the selected USB drive.")

        val blocksPerChunk = maxOf(1, MAX_USB_TRANSFER / blockSize)
        try {
            claim(connection, candidate)
            resolver.openInputStream(imageUri).use { raw ->
                val input = requireNotNull(raw) { "Android could not open the selected image." }
                var bytesRemaining = imageSize
                var currentLba = 0L
                var bytesWritten = 0L

                while (bytesRemaining > 0L) {
                    if (cancelRequested.get()) throw CancellationException("Cancelled between USB write chunks.")
                    val blocksThisChunk = minOf(
                        blocksPerChunk.toLong(),
                        totalBlocks - currentLba
                    ).toInt()
                    val buffer = ByteArray(blocksThisChunk * blockSize)
                    val bytesFromImage = minOf(bytesRemaining, buffer.size.toLong()).toInt()
                    readExactly(input, buffer, bytesFromImage)

                    write10(
                        connection,
                        candidate.input,
                        candidate.output,
                        currentLba,
                        blocksThisChunk,
                        buffer
                    )

                    bytesRemaining -= bytesFromImage
                    bytesWritten += bytesFromImage
                    currentLba += blocksThisChunk
                    onProgress("Writing", bytesWritten, imageSize)
                }
            }

            synchronizeCache(connection, candidate.input, candidate.output)
            if (cancelRequested.get()) throw CancellationException("Cancelled after the current USB write completed and the drive cache was synchronized.")

            // Re-read the written sectors from the USB device and compare them
            // against a second streamed read of the source image.
            resolver.openInputStream(imageUri).use { raw ->
                val verifyInput = requireNotNull(raw) { "Could not reopen the image for verification." }
                var verifyRemaining = imageSize
                var verifyLba = 0L
                var verifiedBytes = 0L
                while (verifyRemaining > 0L) {
                    if (cancelRequested.get()) throw CancellationException("Verification cancelled between USB read chunks.")
                    val blocksThisChunk = minOf(
                        blocksPerChunk.toLong(),
                        totalBlocks - verifyLba
                    ).toInt()
                    val expected = ByteArray(blocksThisChunk * blockSize)
                    val bytesFromImage = minOf(verifyRemaining, expected.size.toLong()).toInt()
                    readExactly(verifyInput, expected, bytesFromImage)
                    val readCdb = ByteArray(10)
                    readCdb[0] = 0x28 // READ(10)
                    putBigEndian(readCdb, 2, verifyLba, 4)
                    readCdb[7] = ((blocksThisChunk ushr 8) and 0xFF).toByte()
                    readCdb[8] = (blocksThisChunk and 0xFF).toByte()

                    val actual = requireSuccessful(
                        executeDataIn(
                            connection,
                            candidate.input,
                            candidate.output,
                            readCdb,
                            expected.size
                        ),
                        "SCSI READ(10) verification"
                    )
                    if (cancelRequested.get()) throw CancellationException("Verification cancelled after the current USB read.")
                    if (!actual.contentEquals(expected)) {
                        throw IllegalStateException(
                            "Read-back verification failed near USB block $verifyLba. The drive may contain an incomplete image."
                        )
                    }

                    verifyRemaining -= bytesFromImage
                    verifiedBytes += bytesFromImage
                    verifyLba += blocksThisChunk
                    onProgress("Verifying", verifiedBytes, imageSize)
                }
            }

            return FlashResult(
                bytesWritten = imageSize,
                capacityBytes = probe.capacityBytes,
                blockSize = probe.blockSize,
                verifiedBytes = imageSize
            )
        } finally {
            releaseAndClose(connection, candidate)
        }
    }

    private data class Endpoints(
        val usbInterface: UsbInterface,
        val input: UsbEndpoint,
        val output: UsbEndpoint
    )

    private fun findMassStorageInterface(device: UsbDevice): Endpoints? {
        for (index in 0 until device.interfaceCount) {
            val usbInterface = device.getInterface(index)
            // SCSI transparent command set over Bulk-Only Transport (BOT).
            if (usbInterface.interfaceClass != 8 ||
                usbInterface.interfaceSubclass != 6 ||
                usbInterface.interfaceProtocol != 0x50
            ) continue

            var input: UsbEndpoint? = null
            var output: UsbEndpoint? = null
            for (endpointIndex in 0 until usbInterface.endpointCount) {
                val endpoint = usbInterface.getEndpoint(endpointIndex)
                if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                when (endpoint.direction) {
                    UsbConstants.USB_DIR_IN -> input = endpoint
                    UsbConstants.USB_DIR_OUT -> output = endpoint
                }
            }
            if (input != null && output != null) {
                return Endpoints(usbInterface, input, output)
            }
        }
        return null
    }

    private fun claim(connection: UsbDeviceConnection, endpoints: Endpoints) {
        if (!connection.claimInterface(endpoints.usbInterface, true)) {
            throw IllegalStateException("Could not claim the USB mass-storage interface.")
        }
    }

    private fun releaseAndClose(connection: UsbDeviceConnection, endpoints: Endpoints) {
        try {
            connection.releaseInterface(endpoints.usbInterface)
        } catch (_: Exception) {
        }
        connection.close()
    }

    private data class CommandResult(
        val data: ByteArray,
        val status: Int,
        val residue: Long
    )

    private fun executeDataIn(
        connection: UsbDeviceConnection,
        input: UsbEndpoint,
        output: UsbEndpoint,
        cdb: ByteArray,
        dataLength: Int
    ): CommandResult {
        require(dataLength >= 0)
        val tag = sendCommandBlockWrapper(connection, output, cdb, dataLength, dataIn = true)
        val data = ByteArray(dataLength)
        var received = 0
        while (received < dataLength) {
            val scratch = ByteArray(minOf(4096, dataLength - received))
            val count = connection.bulkTransfer(input, scratch, 0, scratch.size, TIMEOUT_MS)
            if (count <= 0) {
                throw IllegalStateException("USB data-in transfer stopped after $received of $dataLength bytes.")
            }
            System.arraycopy(scratch, 0, data, received, count)
            received += count
        }
        val csw = readCommandStatusWrapper(connection, input, tag)
        return CommandResult(data, csw.first, csw.second)
    }

    private fun write10(
        connection: UsbDeviceConnection,
        input: UsbEndpoint,
        output: UsbEndpoint,
        lba: Long,
        blockCount: Int,
        data: ByteArray
    ) {
        require(lba in 0..0xFFFFFFFFL) { "WRITE(10) LBA is out of range." }
        require(blockCount in 1..0xFFFF) { "WRITE(10) block count is out of range." }
        require(data.isNotEmpty() && data.size <= MAX_USB_TRANSFER)
        val cdb = ByteArray(10)
        cdb[0] = 0x2A
        putBigEndian(cdb, 2, lba, 4)
        cdb[7] = ((blockCount ushr 8) and 0xFF).toByte()
        cdb[8] = (blockCount and 0xFF).toByte()

        val tag = sendCommandBlockWrapper(connection, output, cdb, data.size, dataIn = false)
        val sent = connection.bulkTransfer(output, data, 0, data.size, TIMEOUT_MS)
        if (sent != data.size) {
            throw IllegalStateException("USB write transfer was incomplete ($sent of ${data.size} bytes).")
        }

        val csw = readCommandStatusWrapper(connection, input, tag)
        if (csw.first != 0 || csw.second != 0L) {
            throw IllegalStateException(
                "USB drive rejected a WRITE(10) command (status ${csw.first}, residue ${csw.second})."
            )
        }
    }

    private fun synchronizeCache(
        connection: UsbDeviceConnection,
        input: UsbEndpoint,
        output: UsbEndpoint
    ) {
        val cdb = ByteArray(10)
        cdb[0] = 0x35 // SYNCHRONIZE CACHE(10)
        val tag = sendCommandBlockWrapper(connection, output, cdb, 0, dataIn = false)
        val csw = readCommandStatusWrapper(connection, input, tag)
        if (csw.first != 0 || csw.second != 0L) {
            throw IllegalStateException(
                "Image bytes were sent, but the USB drive did not confirm cache synchronization (status ${csw.first})."
            )
        }
    }

    private fun sendCommandBlockWrapper(
        connection: UsbDeviceConnection,
        output: UsbEndpoint,
        cdb: ByteArray,
        transferLength: Int,
        dataIn: Boolean
    ): Int {
        require(cdb.isNotEmpty() && cdb.size <= 16) { "Invalid SCSI command block length." }
        require(transferLength >= 0)
        val tag = nextTag.getAndIncrement()
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(CBW_SIGNATURE)
            putInt(tag)
            putInt(transferLength)
            put(if (dataIn && transferLength > 0) 0x80.toByte() else 0x00.toByte())
            put(0) // LUN
            put(cdb.size.toByte())
            put(cdb)
            while (position() < 31) put(0)
        }.array()

        val sent = connection.bulkTransfer(output, cbw, 0, cbw.size, TIMEOUT_MS)
        if (sent != cbw.size) {
            throw IllegalStateException("USB command wrapper transfer failed (sent $sent of 31 bytes).")
        }
        return tag
    }

    private fun readCommandStatusWrapper(
        connection: UsbDeviceConnection,
        input: UsbEndpoint,
        expectedTag: Int
    ): Pair<Int, Long> {
        val csw = ByteArray(13)
        var offset = 0
        while (offset < csw.size) {
            val count = connection.bulkTransfer(input, csw, offset, csw.size - offset, TIMEOUT_MS)
            if (count <= 0) {
                throw IllegalStateException("USB command status wrapper was not returned.")
            }
            offset += count
        }

        val buffer = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        val signature = buffer.int
        val returnedTag = buffer.int
        val residue = buffer.int.toLong() and 0xFFFFFFFFL
        val status = csw[12].toInt() and 0xFF
        if (signature != CSW_SIGNATURE || returnedTag != expectedTag) {
            throw IllegalStateException("USB command status wrapper did not match the request.")
        }
        if (status == 2) {
            throw IllegalStateException("USB Mass Storage BOT phase error. Reconnect the drive before retrying.")
        }
        return status to residue
    }

    private fun requireSuccessful(result: CommandResult, commandName: String): ByteArray {
        if (result.status != 0) {
            throw IllegalStateException("$commandName failed with SCSI status ${result.status}.")
        }
        if (result.residue != 0L) {
            throw IllegalStateException("$commandName returned an unexpected data residue.")
        }
        return result.data
    }

    private fun readExactly(input: InputStream, buffer: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val count = input.read(buffer, offset, length - offset)
            if (count < 0) {
                throw IllegalStateException("Image ended unexpectedly after $offset of $length bytes in a block.")
            }
            if (count > 0) offset += count
        }
        // Unfilled bytes are zero padding for the final logical block.
    }

    private fun asciiField(data: ByteArray, start: Int, length: Int): String =
        String(data, start, length, Charsets.US_ASCII).trim()

    private fun readUnsignedBigEndian(data: ByteArray, start: Int, length: Int): Long {
        var value = 0L
        for (offset in 0 until length) {
            value = (value shl 8) or (data[start + offset].toLong() and 0xFF)
        }
        return value
    }

    private fun putBigEndian(data: ByteArray, start: Int, value: Long, length: Int) {
        for (offset in 0 until length) {
            val shift = 8 * (length - offset - 1)
            data[start + offset] = ((value ushr shift) and 0xFF).toByte()
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        do {
            value /= 1024.0
            unit++
        } while (value >= 1024.0 && unit < units.lastIndex)
        return "%.2f %s".format(value, units[unit])
    }
}
