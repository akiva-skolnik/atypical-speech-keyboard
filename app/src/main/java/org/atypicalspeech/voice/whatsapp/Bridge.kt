package org.atypicalspeech.voice.whatsapp

import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Client for the WhatsApp bridge (apps/wa_bridge), which runs on this phone ([BridgeProcess]) as a linked device on her
 * number and posts the transcript as a reply to her note, in the background. We send only the note's SHA-256 (WhatsApp
 * knows the same hash) and the text.
 */
object Bridge {
    @Volatile private var url = ""
    @Volatile private var token = ""

    fun configure(url: String, token: String) { this.url = url; this.token = token }

    val enabled: Boolean get() = url.isNotEmpty() && token.isNotEmpty()

    class Result(val ok: Boolean, val code: Int, val body: String) {
        /** Worth retrying later (no network, bridge restarting); 4xx answers are final. */
        val retry: Boolean get() = !ok && (code <= 0 || code >= 500)
    }

    fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
        f.inputStream().use { s -> val buf = ByteArray(64 * 1024); while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    /** One request to the bridge (blocking; call off the main thread). */
    fun call(method: String, path: String, body: JSONObject? = null, readTimeoutMs: Int = 30_000): Result = try {
        val c = URL(url.trimEnd('/') + path).openConnection() as HttpURLConnection
        c.connectTimeout = 5_000
        c.readTimeout = readTimeoutMs
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val resp = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        Result(code in 200..299, code, resp.take(300))
    } catch (e: Exception) {
        Result(false, -1, e.toString().take(300))
    }

    /** Posts a transcript, retrying network/bridge failures with backoff for up to [maxMs] (her phone is often offline). */
    suspend fun send(sha: String, text: String, durMs: Long, timeMs: Long, maxMs: Long = 6 * 3600_000L): Result {
        val start = System.currentTimeMillis()
        var wait = 15_000L
        val body = JSONObject().put("sha256", sha).put("text", text).put("duration_ms", durMs).put("time_ms", timeMs)
        while (true) {
            // The bridge may first connect to WhatsApp (~5 s) and then waits up to 45 s for its copy of the note.
            val r = call("POST", "/transcript", body, readTimeoutMs = 90_000)
            if (!r.retry || System.currentTimeMillis() - start + wait > maxMs) return r
            delay(wait)
            wait = minOf(wait * 2, 15 * 60_000L)
        }
    }
}
