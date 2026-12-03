package com.omar.microscopeviewer.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Identifies any UVC-compliant camera by USB interface class rather than a
 * specific vendor/product ID — works with the M13 or any other UVC camera
 * without a hardware-ID lookup. Most consumer UVC cameras are composite
 * devices (an Interface Association Descriptor puts the top-level device
 * class at "Miscellaneous"), so the Video class only shows up per-interface;
 * checking every interface, as done here, covers both composite and
 * non-composite devices. This is also why res/xml/device_filter.xml's
 * class-based manifest filter is best-effort only (device-level class
 * matching misses composite descriptors) — this runtime check is the
 * reliable path and does not depend on that filter matching.
 */
private fun UsbDevice.isUvcCamera(): Boolean =
    (0 until interfaceCount).any { getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }

sealed interface UsbConnectionState {
    data object Absent : UsbConnectionState
    data object AwaitingPermission : UsbConnectionState
    data class PermissionDenied(val device: UsbDevice) : UsbConnectionState
    data class Ready(val device: UsbDevice) : UsbConnectionState
}

/**
 * Owns USB attach/detach/permission plumbing for any UVC camera (see
 * [isUvcCamera]), per design doc Section 6 (Phase 1). Deliberately has no
 * knowledge of UVC/streaming — that lives behind [MicroscopeSource] in the
 * `camera` package.
 */
class UsbDeviceMonitor(private val context: Context) {

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    private val _state = MutableStateFlow<UsbConnectionState>(UsbConnectionState.Absent)
    val state: StateFlow<UsbConnectionState> = _state.asStateFlow()

    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val device = intent.getUsbDeviceExtra() ?: return
            if (!device.isUvcCamera()) return

            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> onDeviceAttached(device)
                UsbManager.ACTION_USB_DEVICE_DETACHED -> _state.value = UsbConnectionState.Absent
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    _state.value = if (granted) {
                        UsbConnectionState.Ready(device)
                    } else {
                        UsbConnectionState.PermissionDenied(device)
                    }
                }
            }
        }
    }

    /** Call from onCreate/onStart. Also re-checks any device already attached. */
    fun start() {
        if (!registered) {
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(ACTION_USB_PERMISSION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            registered = true
        }
        scanAttachedDevices()
    }

    fun stop() {
        if (registered) {
            context.unregisterReceiver(receiver)
            registered = false
        }
    }

    /** First UVC device found, if any is attached — regardless of permission state. */
    fun currentUvcDevice(): UsbDevice? = usbManager.deviceList.values.firstOrNull { it.isUvcCamera() }

    /** Every UVC device currently attached, for a manual device-picker UI. */
    fun listUvcDevices(): List<UsbDevice> = usbManager.deviceList.values.filter { it.isUvcCamera() }

    /** The last device that streamed successfully (by VID/PID), if it's currently attached. */
    fun trustedDevice(): UsbDevice? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val vendorId = prefs.getInt(KEY_VENDOR_ID, -1)
        val productId = prefs.getInt(KEY_PRODUCT_ID, -1)
        if (vendorId == -1 || productId == -1) return null
        return usbManager.deviceList.values.firstOrNull {
            it.isUvcCamera() && it.vendorId == vendorId && it.productId == productId
        }
    }

    /** Remembers [device] (by VID/PID) as the one to auto-open from now on. */
    fun markTrusted(device: UsbDevice) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt(KEY_VENDOR_ID, device.vendorId)
            .putInt(KEY_PRODUCT_ID, device.productId)
            .apply()
    }

    private fun scanAttachedDevices() {
        val device = usbManager.deviceList.values.firstOrNull { it.isUvcCamera() }
            ?: run { _state.value = UsbConnectionState.Absent; return }
        onDeviceAttached(device)
    }

    private fun onDeviceAttached(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            _state.value = UsbConnectionState.Ready(device)
        } else {
            _state.value = UsbConnectionState.AwaitingPermission
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            val permissionIntent = PendingIntent.getBroadcast(
                context, 0, Intent(ACTION_USB_PERMISSION), flags
            )
            usbManager.requestPermission(device, permissionIntent)
        }
    }

    private fun Intent.getUsbDeviceExtra(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.omar.microscopeviewer.USB_PERMISSION"
        private const val PREFS_NAME = "usb_trust"
        private const val KEY_VENDOR_ID = "trusted_vendor_id"
        private const val KEY_PRODUCT_ID = "trusted_product_id"
    }
}
