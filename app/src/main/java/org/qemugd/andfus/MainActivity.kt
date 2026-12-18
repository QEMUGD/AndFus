package org.qemugd.andfus

import android.app.Activity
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
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.security.MessageDigest
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var status: TextView
    private lateinit var deviceList: TextView
    private lateinit var imageInfo: TextView
    private lateinit var checksumButton: Button
    private var selectedImage: Uri? = null
    private val worker = Executors.newSingleThreadExecutor()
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
            if (granted && device != null) {
                status.text = "USB permission granted: ${device.deviceName}. Reading device information…"
                probeDevice(device)
            } else {
                status.text = "USB permission was not granted."
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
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
        root.addView(Button(this).apply {
            text = "Choose ISO / disk image"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, REQUEST_IMAGE)
            }
        }, matchWrap())

        imageInfo = label("No image selected.", 14f, 0xFFE0D7FF.toInt())
        root.addView(imageInfo)

        checksumButton = Button(this).apply {
            text = "Calculate MD5 · SHA-1 · SHA-256 · SHA-512"
            isEnabled = false
            setOnClickListener { calculateChecksums() }
        }
        root.addView(checksumButton, matchWrap())

        root.addView(label("USB MASS-STORAGE DEVICES", 12f, 0xFFB58CFF.toInt()))
        deviceList = label("Searching for USB storage devices…", 14f)
        root.addView(deviceList)
        root.addView(Button(this).apply {
            text = "Refresh USB devices"
            setOnClickListener { refreshDevices() }
        }, matchWrap())

        root.addView(label("STATUS", 12f, 0xFFB58CFF.toInt()))
        status = label("Ready. Choose an image or connect a USB drive.", 14f, 0xFFE0D7FF.toInt())
        root.addView(status)

        root.addView(label(
            "USB writing and formatting are not enabled in this build. AndFus will not erase or modify a drive.",
            12f, 0xFFFFCC80.toInt()
        ))
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun refreshDevices() {
        val massStorageDevices = usbManager.deviceList.values.filter { device ->
            (0 until device.interfaceCount).any { index ->
                device.getInterface(index).interfaceClass == 8
            }
        }

        if (massStorageDevices.isEmpty()) {
            deviceList.text = "No USB mass-storage devices found. Connect a flash drive through a USB OTG adapter."
            return
        }

        deviceList.text = massStorageDevices.mapIndexed { index, device ->
            val access = if (usbManager.hasPermission(device)) "permission granted" else "permission needed"
            "${index + 1}. ${device.deviceName}\n" +
                "   VID: %04X  PID: %04X\n".format(device.vendorId, device.productId) +
                "   Interfaces: ${device.interfaceCount} · $access"
        }.joinToString("\n\n")

        massStorageDevices.forEach { device ->
            if (!usbManager.hasPermission(device)) {
                val pendingIntent = PendingIntent.getBroadcast(
                    this,
                    device.deviceId,
                    Intent(permissionAction).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                )
                usbManager.requestPermission(device, pendingIntent)
            } else {
                probeDevice(device)
            }
        }
    }

    private fun probeDevice(device: UsbDevice) {
        worker.execute {
            try {
                val probe = UsbMassStorage.probe(usbManager, device)
                runOnUiThread {
                    deviceList.text = deviceList.text.toString() + "\\n\\n" +
                        "SCSI device: ${probe.vendor} ${probe.product} (rev ${probe.revision})\\n" +
                        "Capacity: ${formatBytes(probe.capacityBytes)} · " +
                        "${probe.totalBlocks} blocks × ${probe.blockSize} bytes\\n" +
                        probe.details
                    status.text = "USB storage device identified. Flashing is not implemented yet."
                }
            } catch (error: Exception) {
                runOnUiThread {
                    status.text = "USB device found, but SCSI identification failed: ${error.message}"
                }
            }
        }
    }

    private fun describeImage(uri: Uri) {
        val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected image"
        val mimeType = contentResolver.getType(uri) ?: "Unknown file type"
        val size = try {
            contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        } catch (_: Exception) {
            -1L
        }
        val sizeText = if (size >= 0) formatBytes(size) else "Size unavailable"
        imageInfo.text = "$displayName\n$mimeType · $sizeText\nInspecting boot and partition metadata…"
        checksumButton.isEnabled = true
        status.text = "Image selected. Inspecting its format and boot metadata."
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
                        status.text = "Image inspection complete. Checksum calculation is available."
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (selectedImage == uri) {
                        imageInfo.text = "$displayName\n$mimeType · $sizeText\nInspection failed: ${error.message}"
                        status.text = "Image selected, but metadata inspection failed."
                    }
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
                    checksumButton.isEnabled = true
                }
            } catch (error: Exception) {
                runOnUiThread {
                    status.text = "Checksum failed: ${error.message ?: "Unknown error"}"
                    checksumButton.isEnabled = true
                }
            }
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

    @Deprecated("Deprecated by Android; retained for API compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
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
    }
}
