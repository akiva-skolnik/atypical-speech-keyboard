package org.atypicalspeech.voice.core

data class AsrResult(
    val text: String,
    val audioSec: Float,
    val computeMs: Long,
    /** Lowest word confidence (0..1), or null if the engine can't tell. */
    val conf: Float? = null,
)

interface AsrEngine {
    /** Blocking; call off the main thread. [samples] are mono floats in [-1, 1]. */
    fun transcribe(samples: FloatArray, sampleRate: Int = 16000): AsrResult
    fun release()
}
