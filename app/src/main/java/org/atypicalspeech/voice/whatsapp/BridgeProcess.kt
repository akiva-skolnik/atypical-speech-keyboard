package org.atypicalspeech.voice.whatsapp

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.security.SecureRandom

/**
 * Runs apps/wa_bridge on the phone itself: the Go program is shipped as lib/arm64-v8a/libwabridge.so (an executable,
 * built with GOOS=android) and started as a child process listening on 127.0.0.1 only. It holds her WhatsApp
 * linked-device keys in files/wa/ (app-private), connects only when a transcript is ready, and disconnects when idle.
 * The token is random per install, so other apps on the phone can't use the port.
 */
object BridgeProcess {
    const val PORT = 18765
    @Volatile private var running = false

    fun binary(context: Context) = File(context.applicationInfo.nativeLibraryDir, "libwabridge.so")

    fun token(context: Context): String {
        val p = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        p.getString("token", null)?.let { return it }
        val t = Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP or Base64.URL_SAFE)
        p.edit().putString("token", t).apply()
        return t
    }

    /** Starts the bridge and keeps it running (restarts it if it exits). Safe to call repeatedly. */
    fun start(context: Context, scope: CoroutineScope) {
        val app = context.applicationContext
        val bin = binary(app)
        if (!bin.exists()) { WaLog.event("bridge_missing", "path" to bin.path); return }
        Bridge.configure("http://127.0.0.1:$PORT", token(app))
        synchronized(this) { if (running) return; running = true }
        scope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val dir = File(app.filesDir, "wa").apply { mkdirs() }
                    val log = File(dir, "bridge.log")
                    if (log.length() > 1_000_000) log.delete()
                    val pb = ProcessBuilder(bin.path).directory(dir).redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
                    pb.environment().putAll(mapOf(
                        "API_TOKEN" to token(app), "DATA_DIR" to dir.path,
                        // Which voice notes she sent (hashes only): in the shared app folder, so a USB file-transfer
                        // copy (tools/phone_sync.py) can read it. Keys stay private in DATA_DIR.
                        "NOTES_PATH" to File(app.getExternalFilesDir(null), "wa_notes.jsonl").path, "LISTEN" to "127.0.0.1:$PORT",
                        "IDLE_DISCONNECT" to "3m", "DEVICE_NAME" to "Voice transcripts", "WA_LOG" to "INFO", "PRINT_QR" to "0"))
                    val p = runCatching { pb.start() }.getOrElse { WaLog.event("bridge_start_failed", "error" to it.toString()); null }
                    if (p == null) { delay(60_000); continue }
                    WaLog.event("bridge_started")
                    val code = p.waitFor()
                    WaLog.event("bridge_exited", "code" to code)
                    delay(if (code == 2) 2_000 else 15_000)  // 2 = unlinked: restart straight into pairing mode
                }
            } finally {
                running = false
            }
        }
        // Linked devices that stay offline ~14 days are unlinked by WhatsApp: connect briefly twice a day.
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(12 * 3600_000L)
                val r = Bridge.call("POST", "/wake")
                WaLog.event("bridge_wake", "code" to r.code)
            }
        }
    }
}
