package org.atypicalspeech.voice.core

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Records 16 kHz mono until [silenceMs] of silence after speech, [stop], [maxMs], or [noSpeechMs] without speech.
 * Energy VAD with an adaptive noise floor. Blocking: run off the main thread.
 */
class Recorder(
    private val silenceMs: Int = 2000,
    private val maxMs: Int = 30_000,
    private val noSpeechMs: Int = 8_000,
) {
    companion object {
        /** True while our own keyboard/app is recording, so the WhatsApp watcher doesn't mistake it for WhatsApp's. */
        @Volatile var active = false
    }

    @Volatile private var stopRequested = false
    fun stop() { stopRequested = true }
    /** While true (she is holding the button), silence never ends the recording. */
    @Volatile var holding = false
    /** Diagnostics of the last recording, for the log. */
    var stats = ""
        private set

    @SuppressLint("MissingPermission")
    fun record(onLevel: (Float) -> Unit = {}): FloatArray {
        val rate = 16000
        val frame = rate * 30 / 1000  // 30 ms
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, max(minBuf, frame * 2 * 4))
        val out = ArrayList<ShortArray>()
        val buf = ShortArray(frame)
        var floor = 0.003f
        var speechFrames = 0
        var started = false
        var lastSpeechMs = 0
        var elapsed = 0
        var maxRms = 0f
        active = true
        rec.startRecording()
        try {
            while (!stopRequested && elapsed < maxMs) {
                val n = rec.read(buf, 0, frame)
                if (n <= 0) break
                out.add(buf.copyOf(n))
                elapsed += n * 1000 / rate
                var sum = 0.0
                for (i in 0 until n) { val s = buf[i] / 32768f; sum += s * s }
                val rms = sqrt(sum / n).toFloat()
                onLevel(rms)
                if (rms > maxRms) maxRms = rms
                val speech = rms > max(0.01f, floor * 3f)
                if (!speech) floor = 0.95f * floor + 0.05f * rms
                speechFrames = if (speech) speechFrames + 1 else 0
                if (speechFrames >= 3) { started = true; lastSpeechMs = elapsed }
                if (!holding && started && elapsed - lastSpeechMs >= silenceMs) break
                if (!holding && !started && elapsed >= noSpeechMs) break
            }
        } finally {
            rec.stop()
            rec.release()
            active = false
        }
        val total = out.sumOf { it.size }
        stats = "len=${elapsed}ms speechDetected=$started lastSpeech=${lastSpeechMs}ms maxRms=%.4f floor=%.4f stoppedByUser=$stopRequested"
            .format(maxRms, floor)
        // She stopped it herself (tap / release): always give the model the audio, whatever the VAD thought.
        if (stopRequested) return if (total >= rate * 3 / 10) concat(out, total) else FloatArray(0)
        if (!started) return FloatArray(0)
        // Auto-stop on silence: keep 0.5 s of trailing silence; the model doesn't need the rest.
        val keep = minOf(total, (lastSpeechMs + 500) * rate / 1000)
        return concat(out, keep)
    }

    private fun concat(out: List<ShortArray>, keep: Int): FloatArray {
        val res = FloatArray(keep)
        var k = 0
        loop@ for (chunk in out) for (s in chunk) { if (k >= keep) break@loop; res[k++] = s / 32768f }
        return res
    }
}
