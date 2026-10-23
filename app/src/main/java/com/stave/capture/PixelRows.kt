package com.stave.capture

import java.nio.ByteBuffer

/**
 * Converts an RGBA_8888 image plane, whose rows may be padded to [rowStride] bytes, into packed
 * ARGB ints. Pure so it can be tested without a real screen.
 */
fun rgbaRowsToArgb(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): IntArray {
    val out = IntArray(width * height)
    val row = ByteArray(width * pixelStride)
    for (y in 0 until height) {
        buffer.position(y * rowStride)
        buffer.get(row, 0, minOf(row.size, buffer.remaining()))
        var i = 0
        for (x in 0 until width) {
            val r = row[i].toInt() and 0xFF
            val g = row[i + 1].toInt() and 0xFF
            val b = row[i + 2].toInt() and 0xFF
            out[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            i += pixelStride
        }
    }
    return out
}
