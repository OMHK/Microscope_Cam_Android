package com.omar.microscopeviewer.camera

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

private const val DESCRIPTOR_INTERFACE = 0x04
private const val DESCRIPTOR_CLASS_SPECIFIC_INTERFACE = 0x24
private const val SUBCLASS_VIDEO_STREAMING = 2
private const val VS_FRAME_MJPEG = 0x07

/**
 * Largest MJPEG frame size the camera advertises, read straight from its USB
 * descriptors. The video library only reports sizes after opening the camera,
 * which is too late to choose the starting size without a restart.
 *
 * Null if there's no USB permission yet or the camera lists no MJPEG sizes.
 */
fun highestMjpegResolution(context: Context, device: UsbDevice): Resolution? {
    val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    val descriptors = runCatching {
        val connection = usbManager.openDevice(device) ?: return null
        try {
            connection.rawDescriptors
        } finally {
            connection.close()
        }
    }.getOrNull() ?: return null
    return largestMjpegFrame(descriptors)
}

private fun largestMjpegFrame(bytes: ByteArray): Resolution? {
    fun u8(index: Int) = bytes[index].toInt() and 0xFF
    fun u16(index: Int) = u8(index) or (u8(index + 1) shl 8)

    var best: Resolution? = null
    var inVideoStreaming = false
    var start = 0
    while (start + 2 <= bytes.size) {
        val length = u8(start)
        if (length < 2 || start + length > bytes.size) break
        val type = u8(start + 1)
        if (type == DESCRIPTOR_INTERFACE && length >= 9) {
            // Audio interfaces reuse the same class-specific subtype numbers.
            inVideoStreaming = u8(start + 5) == UsbConstants.USB_CLASS_VIDEO &&
                u8(start + 6) == SUBCLASS_VIDEO_STREAMING
        } else if (inVideoStreaming && type == DESCRIPTOR_CLASS_SPECIFIC_INTERFACE &&
            length >= 9 && u8(start + 2) == VS_FRAME_MJPEG
        ) {
            val size = Resolution(u16(start + 5), u16(start + 7))
            val current = best
            if (current == null || size.width * size.height > current.width * current.height) best = size
        }
        start += length
    }
    return best
}
