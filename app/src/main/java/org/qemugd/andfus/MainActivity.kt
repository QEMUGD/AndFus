package org.qemugd.andfus

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var status: TextView
    private lateinit var deviceList: TextView
    private lateinit var deviceContainer: LinearLayout
    private lateinit var imageInfo: TextView
    private lateinit var checksumButton: Button
    private lateinit var imageButton: Button
    private lateinit var refreshButton: Button
    private lateinit var flashButton: Button
    private lateinit var cancelFlashButton: Button
    private lateinit var flashProgress: ProgressBar
    private lateinit var flashProgressText: TextView
    private lateinit var activityLog: TextView

    private var selectedImage: Uri? = null
    private var selectedImageName = "No image selected"
    private var selectedImageSize = -1L
    private var selectedDevice: UsbDevice? = null
    private val deviceProbes = mutableMapOf<Int, UsbProbeResult>()
    private val deviceButtons = mutableMapOf<Int, Button>()
    private var isFlashing = false
    private val cancelFlashRequested = AtomicBoolean(false)

    private val worker = Executors.newSingleThreadExecutor()
    private val logLines = mutableListOf<String>()
    private val permissionAction = "org.qemugd.andfus.USB_PERMISSION"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            }
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (device != null && selectedDevice?.deviceId == device.deviceId) {
                if (granted) {
                    status.text = "USB permission granted. Reading selected drive information…"
                    probeDevice(device)
                } else {
                    status.text = "USB permission was not granted for the selected drive."
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        loadActivityLog()
        val filter = IntentFilter(permissionAction)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(permissionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(permissionReceiver, filter)
        }
        buildScreen()
        refreshDevices()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            setBackgroundColor(0xFF101018.toInt())
        }

        fun label(value: String, size: Float, color: Int = 0xFFFFFFFF.toInt()) =
            TextView(this).apply {
                text = value
                textSize = size
                setTextColor(color)
                setPadding(0, 6, 0, 6)
            }

        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            contentDescription = "Rufus USB drive icon"
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(84, 84))
        root.addView(label("AndFus", 30f))
        root.addView(label("Rufus-inspired bootable USB creator for Android", 14f, 0xFFBDBDCC.toInt()))

        root.addView(label("IMAGE", 12f, 0xFFB58CFF.toInt()))
        imageButton = Button(this).apply {
            text = "Choose ISO / disk image"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, REQUEST_IMAGE)
            }
        }
        root.addView(imageButton, matchWrap())

        imageInfo = label("No image selected.", 14f, 0xFFE0D7FF.toInt())
        root.addView(imageInfo)

        checksumButton = Button(this).apply {
            text = "Calculate MD5 · SHA-1 · SHA-256 · SHA-512"
            isEnabled = false
            setOnClickListener { calculateChecksums() }
        }
        root.addView(checksumButton, matchWrap())

        root.addView(label("USB MASS-STORAGE DEVICES", 12f, 0xFFB58CFF.toInt()))
        deviceList = label("Connect a USB flash drive through an OTG adapter.", 14f)
        root.addView(deviceList)
        deviceContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(deviceContainer, matchWrap())
        refreshButton = Button(this).apply {
            text = "Refresh USB devices"
            setOnClickListener { refreshDevices() }
        }
        root.addView(refreshButton, matchWrap())

        root.addView(label("FLASH MODE", 12f, 0xFFB58CFF.toInt()))
        root.addView(label(
            "RAW / DD image write — writes the image bytes from the beginning of the selected USB drive.",
            13f, 0xFFE0D7FF.toInt()
        ))
        root.addView(label(
            "Works with raw disk images and hybrid bootable ISOs. Standard Windows installation ISOs usually need Rufus-style file extraction and boot setup, which this mode does not do.",
            12f, 0xFFFFCC80.toInt()
        ))

        flashButton = Button(this).apply {
            text = "Flash raw image to selected USB"
            isEnabled = false
            setOnClickListener { confirmFlash() }
        }
        root.addView(flashButton, matchWrap())

        cancelFlashButton = Button(this).apply {
            text = "Cancel safely after current USB transfer"
            isEnabled = false
            visibility = View.GONE
            setOnClickListener {
                if (isFlashing) {
                    cancelFlashRequested.set(true)
                    isEnabled = false
                    text = "Cancelling after current USB transfer…"
                    status.text = "Cancellation requested. Keep the USB drive connected until the current transfer stops."
                }
            }
        }
        root.addView(cancelFlashButton, matchWrap())

        flashProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            visibility = View.GONE
        }
        root.addView(flashProgress, matchWrap())
        flashProgressText = label("", 12f, 0xFFE0D7FF.toInt())
        root.addView(flashProgressText)

        root.addView(label("STATUS", 12f, 0xFFB58CFF.toInt()))
        status = label("Ready. Select an image and a USB drive.", 14f, 0xFFE0D7FF.toInt())
        root.addView(status)

        root.addView(label("ACTIVITY LOG", 12f, 0xFFB58CFF.toInt()))
        activityLog = label("No activity recorded yet.", 11f, 0xFFBDBDCC.toInt())
        root.addView(activityLog)
        root.addView(Button(this).apply {
            text = "Export diagnostic log"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, "AndFus-diagnostic-log.txt")
                }
                startActivityForResult(intent, REQUEST_LOG)
            }
        }, matchWrap())

        setContentView(ScrollView(this).apply { addView(root) })
        updateFlashControls()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun refreshDevices() {
        if (isFlashing) return
        val devices = usbManager.deviceList.values.filter { device ->
            (0 until device.interfaceCount).any { index ->
                val intf = device.getInterface(index)
                intf.interfaceClass == 8 && intf.interfaceSubclass == 6 && intf.interfaceProtocol == 0x50
            }
        }

        deviceContainer.removeAllViews()
        deviceButtons.clear()
        if (devices.isEmpty()) {
            selectedDevice = null
            deviceProbes.clear()
            deviceList.text = "No USB Mass Storage BOT devices found. Connect a flash drive with an OTG adapter."
            updateFlashControls()
            return
        }

        val selectedId = selectedDevice?.deviceId
        if (selectedId != null && devices.none { it.deviceId == selectedId }) {
            selectedDevice = null
        }
        val connectedIds = devices.map { it.deviceId }.toSet()
        deviceProbes.keys.retainAll(connectedIds)
        devices.forEach { device ->
            val button = Button(this).apply {
                isAllCaps = false
                text = deviceButtonText(device)
                setOnClickListener { selectDevice(device) }
            }
            deviceContainer.addView(button, matchWrap())
            deviceButtons[device.deviceId] = button
        }
        updateFlashControls()
    }

    private fun deviceButtonText(device: UsbDevice): String {
        val selected = selectedDevice?.deviceId == device.deviceId
        val probe = deviceProbes[device.deviceId]
        val marker = if (selected) "✓ SELECTED  " else "Select  "
        val ids = "VID %04X · PID %04X".format(device.vendorId, device.productId)
        val permission = if (usbManager.hasPermission(device)) "permission granted" else "tap to grant permission"
        val capacity = probe?.let { " · ${formatBytes(it.capacityBytes)}" } ?: ""
        return marker + "${device.deviceName}  ($ids) · $permission$capacity"
    }

    private fun selectDevice(device: UsbDevice) {
        if (isFlashing) return
        appendLog("Selected USB target VID %04X PID %04X".format(device.vendorId, device.productId))
        selectedDevice = device
        deviceProbes.remove(device.deviceId)
        deviceList.text = "Selected USB device: ${device.deviceName}"
        refreshDeviceButtonLabels()
        updateFlashControls()

        if (usbManager.hasPermission(device)) {
            probeDevice(device)
        } else {
            val pendingIntent = PendingIntent.getBroadcast(
                this,
                device.deviceId,
                Intent(permissionAction).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            )
            usbManager.requestPermission(device, pendingIntent)
            status.text = "Approve Android's USB permission prompt for this drive."
        }
    }

    private fun refreshDeviceButtonLabels() {
        deviceButtons.forEach { (deviceId, button) ->
            val device = usbManager.deviceList.values.firstOrNull { it.deviceId == deviceId }
            if (device != null) {
                button.text = deviceButtonText(device)
                button.isEnabled = !isFlashing
            }
        }
    }

    private fun probeDevice(device: UsbDevice) {
        status.text = "Reading USB device identity and capacity…"
        updateFlashControls()
        worker.execute {
            try {
                val probe = UsbMassStorage.probe(usbManager, device)
                runOnUiThread {
                    if (selectedDevice?.deviceId == device.deviceId) {
                        deviceProbes[device.deviceId] = probe
                        deviceList.text =
                            "Selected: ${probe.vendor} ${probe.product} (rev ${probe.revision})\n" +
                            "Capacity: ${formatBytes(probe.capacityBytes)} · " +
                            "${probe.totalBlocks} blocks × ${probe.blockSize} bytes"
                        refreshDeviceButtonLabels()
                        status.text = "Drive ready. Select Flash to begin raw/DD writing."
                        appendLog("USB target ready: ${probe.vendor} ${probe.product}, ${formatBytes(probe.capacityBytes)}")
                        updateFlashControls()
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (selectedDevice?.deviceId == device.deviceId) {
                        deviceProbes.remove(device.deviceId)
                        status.text = "Could not identify this USB drive: ${error.message}"
                        appendLog("USB probe failed: ${error.message}")
                        updateFlashControls()
                    }
                }
            }
        }
    }

    private fun describeImage(uri: Uri) {
        appendLog("Selected image: ${uri.lastPathSegment ?: uri}")
        val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected image"
        selectedImageName = displayName
        val mimeType = contentResolver.getType(uri) ?: "Unknown file type"
        selectedImageSize = try {
            contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        } catch (_: Exception) {
            -1L
        }
        val sizeText = if (selectedImageSize >= 0) formatBytes(selectedImageSize) else "Size unavailable"
        imageInfo.text = "$displayName\n$mimeType · $sizeText\nInspecting boot and partition metadata…"
        checksumButton.isEnabled = true
        status.text = "Image selected. Inspecting its format and boot metadata."
        updateFlashControls()

        worker.execute {
            try {
                val report = ImageInspector.inspect(contentResolver, uri)
                runOnUiThread {
                    if (selectedImage == uri) {
                        imageInfo.text = "$displayName\n$mimeType · $sizeText\n" +
                            "Format: ${report.format}\n" +
                            "Layout: ${report.partitionScheme}\n" +
                            "Boot: ${report.bootable}\n" +
                            "Volume label: ${report.volumeLabel}\n" +
                            "Details: ${report.details}"
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (selectedImage == uri) {
                        imageInfo.text = "$displayName\n$mimeType · $sizeText\nInspection failed: ${error.message}"
                    }
                }
            }
        }
    }

    private fun updateFlashControls() {
        val device = selectedDevice
        val probe = device?.let { deviceProbes[it.deviceId] }
        val imageReady = selectedImage != null && selectedImageSize > 0L
        val driveReady = device != null && probe != null && usbManager.hasPermission(device)
        val fits = probe != null && selectedImageSize > 0L && selectedImageSize <= probe.capacityBytes
        flashButton.isEnabled = !isFlashing && imageReady && driveReady && fits
        checksumButton.isEnabled = selectedImage != null && !isFlashing
        imageButton.isEnabled = !isFlashing
        refreshButton.isEnabled = !isFlashing
        deviceButtons.values.forEach { it.isEnabled = !isFlashing }
        cancelFlashButton.isEnabled = isFlashing && !cancelFlashRequested.get()
        cancelFlashButton.visibility = if (isFlashing) View.VISIBLE else View.GONE
        if (!isFlashing && imageReady && probe != null && !fits) {
            status.text = "Image is larger than the selected USB drive. Choose a larger drive."
        }
    }

    private fun confirmFlash() {
        val image = selectedImage ?: return
        val device = selectedDevice ?: return
        val probe = deviceProbes[device.deviceId] ?: return
        if (!flashButton.isEnabled) return

        AlertDialog.Builder(this)
            .setTitle("Erase and flash this USB drive?")
            .setMessage(
                "RAW / DD MODE\n\n" +
                    "Image: $selectedImageName\n" +
                    "Image size: ${formatBytes(selectedImageSize)}\n" +
                    "USB device: ${probe.vendor} ${probe.product}\n" +
                    "USB ID: VID %04X · PID %04X\n".format(device.vendorId, device.productId) +
                    "Drive capacity: ${formatBytes(probe.capacityBytes)}\n\n" +
                    "This overwrites sectors from the beginning of the selected USB drive. " +
                    "The image length (rounded up to a full sector) is written; space after the image is left unchanged. " +
                    "Existing files may become inaccessible. Make sure this is the correct drive.\n\n" +
                    "This is raw image writing, not Rufus Windows ISO extraction mode."
            )
            .setNegativeButton("Cancel", null)
            .setPositiveButton("ERASE AND FLASH") { _, _ ->
                startRawFlash(image, device, probe)
            }
            .show()
    }

    private fun startRawFlash(image: Uri, device: UsbDevice, probe: UsbProbeResult) {
        if (isFlashing) return
        isFlashing = true
        appendLog("Raw flash started: $selectedImageName to ${probe.vendor} ${probe.product}")
        cancelFlashRequested.set(false)
        cancelFlashButton.text = "Cancel safely after current USB transfer"
        flashProgress.visibility = View.VISIBLE
        flashProgress.progress = 0
        flashProgressText.text = "Starting raw image write…"
        flashButton.isEnabled = false
        checksumButton.isEnabled = false
        status.text = "Writing image to ${probe.vendor} ${probe.product}. Do not unplug the USB drive."
        deviceContainer.isEnabled = false
        updateFlashControls()

        worker.execute {
            try {
                val result = UsbMassStorage.flashRawImage(
                    usbManager,
                    device,
                    contentResolver,
                    image,
                    probe.capacityBytes,
                    cancelFlashRequested
                ) { stage, completed, total ->
                    runOnUiThread {
                        val stageProgress = if (total > 0L) {
                            ((completed.toDouble() / total.toDouble()) * 500.0).roundToInt()
                        } else 0
                        val progress = (if (stage == "Verifying") 500 else 0) + stageProgress
                        flashProgress.progress = progress.coerceIn(0, 1000)
                        flashProgressText.text =
                            "$stage: ${formatBytes(completed)} / ${formatBytes(total)} · ${(progress / 10.0).toInt()}%"
                    }
                }

                runOnUiThread {
                    isFlashing = false
                    flashProgress.progress = 1000
                    flashProgressText.text =
                        "${formatBytes(result.bytesWritten)} written and ${formatBytes(result.verifiedBytes)} verified."
                    status.text =
                        "Raw image write and read-back verification completed. The drive confirmed cache synchronization. Safely eject before unplugging."
                    appendLog("Flash complete: ${formatBytes(result.bytesWritten)} written and verified.")
                    cancelFlashButton.visibility = View.GONE
                    refreshDevices()
                    updateFlashControls()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    isFlashing = false
                    flashProgressText.text = if (error is CancellationException) "Flash cancelled." else "Flash did not complete."
                    status.text = if (error is CancellationException) {
                        "FLASH CANCELLED: the USB drive may contain a partially written image. Reflash it before using it."
                    } else {
                        "FLASH FAILED: ${error.message ?: "Unknown USB error"}. The USB drive may contain a partially written image."
                    }
                    appendLog(if (error is CancellationException) "Flash cancelled; target may be partially written." else "Flash failed: ${error.message}")
                    cancelFlashButton.visibility = View.GONE
                    refreshDevices()
                    updateFlashControls()
                }
            }
        }
    }

    private fun calculateChecksums() {
        val uri = selectedImage ?: return
        checksumButton.isEnabled = false
        status.text = "Calculating checksums… Keep AndFus open."
        worker.execute {
            try {
                val algorithms = listOf("MD5", "SHA-1", "SHA-256", "SHA-512")
                val digests = algorithms.associateWith { MessageDigest.getInstance(it) }
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Android could not open this image." }
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count > 0) digests.values.forEach { it.update(buffer, 0, count) }
                    }
                }
                val report = digests.entries.joinToString("\n") { (name, digest) ->
                    "$name: ${digest.digest().joinToString("") { byte -> "%02x".format(byte) }}"
                }
                runOnUiThread {
                    status.text = "Checksums complete:\n$report"
                    appendLog("Checksum calculation completed for $selectedImageName")
                    updateFlashControls()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    status.text = "Checksum failed: ${error.message ?: "Unknown error"}"
                    appendLog("Checksum failed: ${error.message}")
                    updateFlashControls()
                }
            }
        }
    }


    private fun loadActivityLog() {
        val saved = getSharedPreferences("andfus", Context.MODE_PRIVATE)
            .getString("activity_log", "") ?: ""
        logLines.clear()
        if (saved.isNotBlank()) logLines.addAll(saved.lines().takeLast(100))
    }

    private fun appendLog(message: String) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        logLines.add("[$timestamp] $message")
        while (logLines.size > 100) logLines.removeAt(0)
        getSharedPreferences("andfus", Context.MODE_PRIVATE).edit()
            .putString("activity_log", logLines.joinToString("\n"))
            .apply()
        activityLog.text = logLines.joinToString("\n")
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

    @Deprecated("Deprecated by Android; retained for API compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_LOG && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.openOutputStream(uri, "w").use { stream ->
                    requireNotNull(stream) { "Could not open the selected destination." }
                        .write(logLines.joinToString("\n").toByteArray(Charsets.UTF_8))
                }
                status.text = "Diagnostic log exported."
            } catch (error: Exception) {
                status.text = "Could not export log: ${error.message}"
            }
            return
        }
        if (requestCode == REQUEST_IMAGE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            selectedImage = uri
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Some document providers grant access only for the current activity session.
            }
            describeImage(uri)
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(permissionReceiver)
        } catch (_: Exception) {
        }
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_IMAGE = 100
        private const val REQUEST_LOG = 101
    }
}
