package org.atypicalspeech.voice.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    /** Reads a 16-bit PCM WAV (mono or the first channel). Returns samples and sample rate. */
    fun read(f: File): Pair<FloatArray, Int> {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var rate = 16000
        var channels = 1
        while (pos + 8 <= b.limit()) {
            val id = String(ByteArray(4) { b.get(pos + it) })
            val size = b.getInt(pos + 4)
            if (id == "fmt ") { channels = b.getShort(pos + 10).toInt(); rate = b.getInt(pos + 12) }
            if (id == "data") {
                val n = minOf(size, b.limit() - pos - 8) / 2 / channels
                return FloatArray(n) { b.getShort(pos + 8 + it * 2 * channels) / 32768f } to rate
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk in ${f.name}")
    }

    fun write(f: File, samples: FloatArray, rate: Int = 16000) {
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) data.putShort((s.coerceIn(-1f, 1f) * 32767).toInt().toShort())
        RandomAccessFile(f, "rw").use { r ->
            r.setLength(0)
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
            h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2)
                .putShort(2).putShort(16)
            h.put("data".toByteArray()).putInt(samples.size * 2)
            r.write(h.array())
            r.write(data.array())
        }
    }
}
