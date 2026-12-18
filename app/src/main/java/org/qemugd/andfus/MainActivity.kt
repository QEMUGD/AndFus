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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var usbManager: UsbManager
    private lateinit var status: TextView
    private lateinit var deviceList: TextView
    private var selectedIso: Uri? = null
    private val permissionAction = "org.qemugd.andfus.USB_PERMISSION"

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != permissionAction) return
            val device = if (Build.VERSION.SDK_INT >= 33)
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            status.text = if (granted && device != null)
                "USB permission granted: ${device.deviceName}. Flashing is not enabled yet."
            else "USB permission denied."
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
            TextView(this).apply { text = value; textSize = size; setTextColor(color) }
        root.addView(label("AndFus", 30f))
        root.addView(label("Rufus-inspired bootable USB creator for Android", 14f, 0xFFBDBDCC.toInt()))
        root.addView(label("IMAGE", 12f, 0xFFB58CFF.toInt()))
        root.addView(Button(this).apply {
            text = "Choose ISO image"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, 100)
            }
        }, matchWrap())
        status = label("No ISO selected.", 14f, 0xFFE0D7FF.toInt())
        root.addView(status)
        root.addView(label("USB DEVICES", 12f, 0xFFB58CFF.toInt()))
        deviceList = label("Searching for USB devices…", 14f)
        root.addView(deviceList)
        root.addView(Button(this).apply {
            text = "Refresh USB devices"
            setOnClickListener { refreshDevices() }
        }, matchWrap())
        root.addView(label("Initial build: device detection and permission only. It does not write or format drives yet.", 12f, 0xFFFFCC80.toInt()))
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun refreshDevices() {
        val devices = usbManager.deviceList.values.toList()
        if (devices.isEmpty()) {
            deviceList.text = "No USB devices found. Connect a USB OTG adapter and flash drive."
            return
        }
        deviceList.text = devices.mapIndexed { index, d ->
            "${index + 1}. ${d.deviceName}\n   VID: %04X  PID: %04X\n   Interfaces: %d"
                .format(d.vendorId, d.productId, d.interfaceCount)
        }.joinToString("\n\n")
        devices.forEach { device ->
            if (!usbManager.hasPermission(device)) {
                val pending = PendingIntent.getBroadcast(
                    this, device.deviceId, Intent(permissionAction).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                )
                usbManager.requestPermission(device, pending)
            }
        }
    }

    @Deprecated("Deprecated by Android; retained for API compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK) {
            selectedIso = data?.data
            status.text = selectedIso?.lastPathSegment?.let { "Selected image: $it" } ?: "ISO selected."
            selectedIso?.let {
                contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    override fun onDestroy() {
        try { unregisterReceiver(permissionReceiver) } catch (_: Exception) { }
        super.onDestroy()
    }
}
