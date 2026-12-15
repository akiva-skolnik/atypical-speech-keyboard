package org.atypicalspeech.voice.core

import android.content.Context
import java.io.File

/** One engine per process, shared by the app screen and the keyboard. Loading takes seconds: call from a background thread. */
object Engines {
    private lateinit var app: Context
    @Volatile private var engine: OnDeviceEngine? = null
    @Volatile var lastError: String? = null
        private set

    fun init(context: Context) {
        app = context.applicationContext
        // Created by the app itself: on newer Android, folders that adb creates here aren't visible to the app.
        for (d in listOf("model", "bench/wav", "recordings", "whatsapp")) File(app.getExternalFilesDir(null), d).mkdirs()
    }

    fun modelDir(): File = File(app.getExternalFilesDir(null), "model")

    val loaded: OnDeviceEngine? get() = engine
    @Volatile private var lastUse = 0L

    @Synchronized
    fun get(): OnDeviceEngine? {
        lastUse = System.currentTimeMillis()
        engine?.let { return it }
        // Storage can be briefly unavailable (seen once on her phone with the files in place): retry a few times.
        repeat(4) { attempt ->
            try {
                return OnDeviceEngine(modelDir(), Settings(app).threads).also { engine = it; lastError = null }
            } catch (e: Throwable) {
                val d = modelDir()
                lastError = "${e.message ?: e}\n[try ${attempt + 1}/4; dir exists=${d.exists()} canRead=${d.canRead()} " +
                    "files=${d.list()?.joinToString() ?: "null"}; storage=${android.os.Environment.getExternalStorageState()}]"
                android.util.Log.w("AtypicalVoice", "model load failed: $lastError")
                Thread.sleep(1500)
            }
        }
        return null
    }

    /**
     * Frees the model (~1 GB) after [idleMs] without use. The WhatsApp service keeps the app process alive all day,
     * so otherwise the model would sit in her phone's memory permanently. Reloading takes ~4 s.
     */
    @Synchronized
    fun releaseIfIdle(idleMs: Long) {
        val e = engine ?: return
        if (System.currentTimeMillis() - lastUse < idleMs) return
        engine = null
        e.release()
        android.util.Log.i("AtypicalVoice", "model released after ${idleMs / 60000} min idle")
    }

    @Synchronized
    fun reload(): OnDeviceEngine? {
        engine?.release()
        engine = null
        return get()
    }
}
