package org.qemugd.andfus

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

data class UsbProbeResult(
    val vendor: String,
    val product: String,
    val revision: String,
    val blockSize: Long,
    val totalBlocks: Long,
    val capacityBytes: Long,
    val details: String
)

object UsbMassStorage {
    private const val CBW_SIGNATURE = 0x43425355
    private const val CSW_SIGNATURE = 0x53425355
    private const val TIMEOUT_MS = 5000
    private const val INQUIRY_LENGTH = 36
    private val nextTag = AtomicInteger(1)

    fun probe(manager: UsbManager, device: UsbDevice): UsbProbeResult {
        val candidate = findMassStorageInterface(device)
            ?: throw IllegalStateException("No USB mass-storage bulk interface was found.")

        val connection = manager.openDevice(device)
            ?: throw IllegalStateException("Android could not open this USB device.")

        try {
            if (!connection.claimInterface(candidate.usbInterface, true)) {
                throw IllegalStateException("Could not claim the USB mass-storage interface.")
            }

            val inquiry = executeCommand(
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

            val vendor = asciiField(inquiryData, 8, 8)
            val product = asciiField(inquiryData, 16, 16)
            val revision = asciiField(inquiryData, 32, 4)

            val capacityCommand = ByteArray(10)
            capacityCommand[0] = 0x25
            val capacityData = requireSuccessful(
                executeCommand(connection, candidate.input, candidate.output, capacityCommand, 8),
                "SCSI READ CAPACITY(10)"
            )
            if (capacityData.size < 8) {
                throw IllegalStateException("The device returned a short READ CAPACITY response.")
            }

            val lastLba = readUnsignedBigEndian(capacityData, 0, 4)
            val blockSize = readUnsignedBigEndian(capacityData, 4, 4)
            if (blockSize <= 0) {
                throw IllegalStateException("The device reported an invalid logical block size.")
            }
            if (lastLba == 0xFFFFFFFFL) {
                throw IllegalStateException("This device needs READ CAPACITY(16), which is not supported by this probe yet.")
            }

            val totalBlocks = lastLba + 1
            val capacityBytes = totalBlocks * blockSize
            return UsbProbeResult(
                vendor = vendor,
                product = product,
                revision = revision,
                blockSize = blockSize,
                totalBlocks = totalBlocks,
                capacityBytes = capacityBytes,
                details = "SCSI INQUIRY and READ CAPACITY(10) completed successfully"
            )
        } finally {
            try {
                connection.releaseInterface(candidate.usbInterface)
            } catch (_: Exception) {
            }
            connection.close()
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
            if (usbInterface.interfaceClass != 8) continue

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

    private data class CommandResult(val data: ByteArray, val status: Int)

    private fun executeCommand(
        connection: UsbDeviceConnection,
        input: UsbEndpoint,
        output: UsbEndpoint,
        cdb: ByteArray,
        dataLength: Int
    ): CommandResult {
        require(cdb.isNotEmpty() && cdb.size <= 16) { "Invalid SCSI command block length." }
        require(dataLength >= 0) { "Invalid SCSI transfer length." }

        val tag = nextTag.getAndIncrement()
        val cbw = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(CBW_SIGNATURE)
            putInt(tag)
            putInt(dataLength)
            put(0x80.toByte()) // Data-in command.
            put(0) // Logical unit number.
            put(cdb.size.toByte())
            put(cdb)
            while (position() < 31) put(0)
        }.array()

        val sent = connection.bulkTransfer(output, cbw, cbw.size, TIMEOUT_MS)
        if (sent != cbw.size) {
            throw IllegalStateException("USB command wrapper transfer failed (sent $sent of 31 bytes).")
        }

        val data = ByteArray(dataLength)
        var received = 0
        while (received < dataLength) {
            val scratch = ByteArray(minOf(4096, dataLength - received))
            val count = connection.bulkTransfer(input, scratch, scratch.size, TIMEOUT_MS)
            if (count <= 0) {
                throw IllegalStateException("USB data-in transfer stopped after $received of $dataLength bytes.")
            }
            val copied = minOf(count, dataLength - received)
            System.arraycopy(scratch, 0, data, received, copied)
            received += copied
        }

        val csw = ByteArray(13)
        var cswBytes = 0
        while (cswBytes < csw.size) {
            val scratch = ByteArray(csw.size - cswBytes)
            val count = connection.bulkTransfer(input, scratch, scratch.size, TIMEOUT_MS)
            if (count <= 0) {
                throw IllegalStateException("USB command status wrapper was not returned.")
            }
            System.arraycopy(scratch, 0, csw, cswBytes, count)
            cswBytes += count
        }

        val status = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
        val signature = status.int
        val returnedTag = status.int
        status.int // residue
        val commandStatus = csw[12].toInt() and 0xFF

        if (signature != CSW_SIGNATURE || returnedTag != tag) {
            throw IllegalStateException("USB command status wrapper did not match the request.")
        }
        return CommandResult(data, commandStatus)
    }

    private fun requireSuccessful(result: CommandResult, commandName: String): ByteArray {
        if (result.status != 0) {
            throw IllegalStateException("$commandName failed with SCSI status ${result.status}.")
        }
        return result.data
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
}
