package com.omar.microscopeviewer.camera

/**
 * Mirrors and/or turns upside down an NV21 frame in place: [width] × [height]
 * brightness bytes, then half as many rows of interleaved colour pairs.
 *
 * Not thread-safe: [rowBuffer] is reused between calls.
 */
class FrameFlip {

    private var rowBuffer = ByteArray(0)

    fun apply(frame: ByteArray, width: Int, height: Int, mirror: Boolean, upsideDown: Boolean) {
        if (frame.size < width * height * 3 / 2) return
        val colourStart = width * height
        if (mirror) {
            // A brightness row reverses byte by byte; a colour row pair by pair.
            for (row in 0 until height) reverseBytes(frame, row * width, width)
            for (row in 0 until height / 2) reversePairs(frame, colourStart + row * width, width)
        }
        if (upsideDown) {
            reverseRows(frame, 0, width, height)
            reverseRows(frame, colourStart, width, height / 2)
        }
    }

    private fun reverseBytes(data: ByteArray, start: Int, length: Int) {
        var left = start
        var right = start + length - 1
        while (left < right) {
            val keep = data[left]
            data[left++] = data[right]
            data[right--] = keep
        }
    }

    private fun reversePairs(data: ByteArray, start: Int, length: Int) {
        var left = start
        var right = start + length - 2
        while (left < right) {
            val first = data[left]
            val second = data[left + 1]
            data[left] = data[right]
            data[left + 1] = data[right + 1]
            data[right] = first
            data[right + 1] = second
            left += 2
            right -= 2
        }
    }

    private fun reverseRows(data: ByteArray, start: Int, width: Int, rows: Int) {
        if (rowBuffer.size < width) rowBuffer = ByteArray(width)
        var top = start
        var bottom = start + (rows - 1) * width
        while (top < bottom) {
            data.copyInto(rowBuffer, 0, top, top + width)
            data.copyInto(data, top, bottom, bottom + width)
            rowBuffer.copyInto(data, bottom, 0, width)
            top += width
            bottom -= width
        }
    }
}
