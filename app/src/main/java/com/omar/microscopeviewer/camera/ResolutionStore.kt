package com.omar.microscopeviewer.camera

import android.content.Context
import android.hardware.usb.UsbDevice

/**
 * Remembers the chosen preview resolution per camera model (by VID/PID), so
 * different cameras don't share a setting. A camera with nothing saved opens
 * at the largest size it advertises.
 */
class ResolutionStore(context: Context) {

    private val prefs = context.getSharedPreferences("camera_resolution", Context.MODE_PRIVATE)

    fun load(device: UsbDevice): Resolution? {
        val parts = prefs.getString(keyFor(device), null)?.split('x') ?: return null
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        return Resolution(width, height)
    }

    fun save(device: UsbDevice, resolution: Resolution) {
        prefs.edit().putString(keyFor(device), "${resolution.width}x${resolution.height}").apply()
    }

    /** Forgets every picked size, so each camera opens at the default again. */
    fun clear() {
        prefs.edit().clear().apply()
    }

    fun keyFor(device: UsbDevice): String = "%04x:%04x".format(device.vendorId, device.productId)
}
