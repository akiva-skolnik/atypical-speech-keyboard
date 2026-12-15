package org.atypicalspeech.voice.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keeps every recording + the model's text for later labeling (files/recordings/, index.jsonl). */
class RecordingStore(context: Context) {
    private val dir = File(context.getExternalFilesDir(null), "recordings").apply { mkdirs() }

    fun save(samples: FloatArray, result: AsrResult, source: String, chat: String? = null, extra: Map<String, Any?> = emptyMap()) {
        val name = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date()) + ".wav"
        Wav.write(File(dir, name), samples)
        val row = JSONObject()
            .put("file", name).put("text", result.text).put("source", source)
            .put("duration", result.audioSec.toDouble()).put("compute_ms", result.computeMs)
            .put("time", System.currentTimeMillis())
        if (chat != null) row.put("chat", chat)
        extra.forEach { (k, v) -> row.put(k, v ?: JSONObject.NULL) }
        File(dir, "index.jsonl").appendText(row.toString() + "\n")
    }
}
