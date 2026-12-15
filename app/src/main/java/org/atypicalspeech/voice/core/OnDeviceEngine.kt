package org.atypicalspeech.voice.core

import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File

/**
 * Her model on the phone, via sherpa-onnx (NeMo TDT transducer; layout from tools/export_sherpa_onnx.py).
 * Prefers the int8 files when present.
 */
class OnDeviceEngine(dir: File, threads: Int) : AsrEngine {
    private val recognizer: OfflineRecognizer
    val loadMs: Long
    val description: String

    init {
        fun pick(name: String): String {
            val q = File(dir, "$name.int8.onnx")
            val f = if (q.exists()) q else File(dir, "$name.onnx")
            require(f.exists()) { "missing ${f.path}" }
            return f.path
        }
        val t0 = SystemClock.elapsedRealtime()
        val encoder = pick("encoder")
        val model = OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(encoder = encoder, decoder = pick("decoder"), joiner = pick("joiner")),
            tokens = File(dir, "tokens.txt").path,
            numThreads = threads,
            modelType = "nemo_transducer",
        )
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 128, dither = 0f),
            modelConfig = model,
            decodingMethod = "greedy_search",
        )
        recognizer = OfflineRecognizer(config = config)
        loadMs = SystemClock.elapsedRealtime() - t0
        description = "${File(encoder).name}, $threads threads"
    }

    @Synchronized
    override fun transcribe(samples: FloatArray, sampleRate: Int): AsrResult {
        val t0 = SystemClock.elapsedRealtime()
        val stream = recognizer.createStream()
        stream.acceptWaveform(samples, sampleRate)
        recognizer.decode(stream)
        val text = recognizer.getResult(stream).text.trim()
        stream.release()
        return AsrResult(text, samples.size / sampleRate.toFloat(), SystemClock.elapsedRealtime() - t0)
    }

    override fun release() = recognizer.release()
}
