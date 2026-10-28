package com.stave.notation.playback

import java.io.File
import java.io.RandomAccessFile

/**
 * Writes 16-bit stereo PCM WAV, a block at a time. The header's sizes are filled in on [close],
 * so the length needn't be known up front.
 */
class WavWriter(file: File, private val sampleRate: Int) : AutoCloseable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0) }
    private var frames = 0L
    private val buffer = ByteArray(4096 * 4)

    init { header(0) }

    /** [count] interleaved stereo frames from [samples], -1..1 (clipped). */
    fun write(samples: FloatArray, count: Int) {
        var i = 0
        while (i < count) {
            val n = minOf(count - i, buffer.size / 4)
            for (k in 0 until n * 2) {
                val v = (samples[(i * 2) + k].coerceIn(-1f, 1f) * 32767f).toInt()
                buffer[k * 2] = v.toByte()
                buffer[k * 2 + 1] = (v shr 8).toByte()
            }
            out.write(buffer, 0, n * 4)
            i += n
        }
        frames += count
    }

    override fun close() {
        out.seek(0)
        header(frames * 4)
        out.close()
    }

    private fun header(dataBytes: Long) {
        fun int32(v: Long) { out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())) }
        fun int16(v: Int) { out.write(byteArrayOf(v.toByte(), (v shr 8).toByte())) }
        out.write("RIFF".toByteArray()); int32(36 + dataBytes); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); int32(16); int16(1); int16(2); int32(sampleRate.toLong()); int32(sampleRate * 4L); int16(4); int16(16)
        out.write("data".toByteArray()); int32(dataBytes)
    }
}
