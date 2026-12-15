package org.atypicalspeech.voice.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.Log
import org.atypicalspeech.voice.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * Reads text aloud in Hebrew (she can't read the result).
 * Gemini TTS (natural voice), streamed so it starts speaking ~1 s after the request, with a disk cache, so repeated phrases play instantly and cost nothing.
 * Falls back to the phone's own Google voice when there's no key, no internet, or Gemini takes longer than [TIMEOUT_MS].
 */
class Speaker(context: Context) : TextToSpeech.OnInitListener {
    companion object {
        const val MODEL = "gemini-3.8-flash-tts"
        const val VOICE = "Kore"
        const val TIMEOUT_MS = 5000
        private const val MAX_CACHE = 300
        private val all = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Speaker, Boolean>())
        private val main = android.os.Handler(android.os.Looper.getMainLooper())

        /** Silences every speaker in the app (she started recording: don't talk over her or into her note). */
        fun stopAll() = main.post { synchronized(all) { all.toList() }.forEach { it.stop() } }
    }

    private val app = context.applicationContext
    private val cache = File(app.filesDir, "tts_cache").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var ready = false
    private val tts = TextToSpeech(app, this)
    init { synchronized(all) { all.add(this) } }
    private var player: MediaPlayer? = null
    @Volatile private var track: AudioTrack? = null
    private var job: Job? = null

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        if (tts.setLanguage(Locale("he", "IL")) < 0) tts.setLanguage(Locale("iw", "IL"))
        ready = true
    }

    fun speak(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        stop()
        job = scope.launch {
            val f = File(cache, key(t) + ".wav")
            if (f.exists()) { play(f); return@launch }
            if (BuildConfig.GEMINI_KEY.isEmpty()) { fallback(t); return@launch }
            val t0 = System.currentTimeMillis()
            val r = withContext(Dispatchers.IO) { streamGemini(t, t0) }
            Log.i("AtypicalVoice", "gemini tts done ${System.currentTimeMillis() - t0} ms, ${r.pcm.size} bytes, complete=${r.complete}")
            when {
                r.complete -> withContext(Dispatchers.IO) { f.writeBytes(wav(r.pcm, 24000)); trimCache() }
                !r.started -> fallback(t)  // nothing played yet: the phone's voice reads it instead
                // broke off mid-sentence: she heard part of it; don't cache, don't repeat it in another voice
            }
        }
    }

    fun stop() {
        job?.cancel()
        track?.run { runCatching { pause(); flush(); release() } }
        track = null
        player?.run { runCatching { stop() }; release() }
        player = null
        if (ready) tts.stop()
    }

    private fun play(f: File) {
        f.setLastModified(System.currentTimeMillis())  // keeps frequent phrases in the cache
        player = MediaPlayer().apply {
            setDataSource(f.path)
            setOnCompletionListener { it.release(); if (player === it) player = null }
            prepare()
            start()
        }
    }

    private fun fallback(text: String) {
        if (ready) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "utterance")
    }

    /**
     * Streams Gemini TTS (SSE) into an AudioTrack: playback starts with the first chunk (~0.7 s on the laptop vs ~3 s
     * for the whole file). Returns all PCM (24 kHz 16-bit mono) for the cache, or null if no audio came in time,
     * in which case nothing was played and the caller falls back to the phone's voice.
     */
    private class Stream(val pcm: ByteArray, val started: Boolean, val complete: Boolean)

    private fun streamGemini(text: String, t0: Long): Stream {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))))
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", VOICE)))))
        val c = URL("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:streamGenerateContent?alt=sse")
            .openConnection() as HttpURLConnection
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS  // also bounds the wait for the first chunk
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("x-goog-api-key", BuildConfig.GEMINI_KEY)
        val all = ByteArrayOutputStream()
        var at: AudioTrack? = null
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (job?.isActive == false) break
                    if (!line.startsWith("data:")) continue
                    val ev = JSONObject(line.substring(5))
                    ev.optJSONObject("usageMetadata")?.let { Log.i("AtypicalVoice", "gemini tts usage $it") }
                    val parts = ev.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                    for (i in 0 until parts.length()) {
                        val data = parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data") ?: continue
                        var pcm = Base64.decode(data, Base64.DEFAULT)
                        if (pcm.size > 44 && String(pcm, 0, 4) == "RIFF") pcm = pcm.copyOfRange(44, pcm.size)  // just in case
                        val out = at ?: newTrack().also {
                            Log.i("AtypicalVoice", "gemini tts first audio ${System.currentTimeMillis() - t0} ms")
                            track = it; it.play(); at = it
                        }
                        out.write(pcm, 0, pcm.size)  // blocks while the track's buffer is full: paces us to real time
                        all.write(pcm)
                    }
                }
            }
            return Stream(all.toByteArray(), at != null, all.size() > 0 && job?.isActive != false)
        } catch (e: Exception) {
            Log.w("AtypicalVoice", "gemini tts failed: $e")
            return Stream(all.toByteArray(), at != null, false)
        } finally {
            c.disconnect()
        }
    }

    private fun newTrack(): AudioTrack {
        val rate = 24000
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, rate * 2 / 2))  // ~0.5 s
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(pcm.size)
        return ByteArrayOutputStream().apply { write(h.array()); write(pcm) }.toByteArray()
    }

    private fun key(text: String): String = MessageDigest.getInstance("SHA-1")
        .digest("$MODEL|$VOICE|$text".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun trimCache() {
        val files = cache.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(MAX_CACHE).forEach { it.delete() }
    }

    fun shutdown() {
        stop()
        tts.shutdown()
    }
}
