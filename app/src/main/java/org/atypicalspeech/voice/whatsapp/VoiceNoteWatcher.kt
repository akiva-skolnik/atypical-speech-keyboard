package org.atypicalspeech.voice.whatsapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import org.atypicalspeech.voice.core.Engines
import org.atypicalspeech.voice.core.OpusDecoder
import org.atypicalspeech.voice.core.Recorder
import org.atypicalspeech.voice.core.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * Notices every new WhatsApp voice note, decides whether the phone's owner just recorded it, transcribes hers on the phone, hands
 * the text to [WaAccessibility] to post in the chat she recorded it in, and logs to files/whatsapp/log.jsonl.
 *
 * "Hers?": WhatsApp writes the finished note into the folder in one piece (tested Dec 9), so the file itself doesn't tell.
 * Instead Android's recording callback tells us when another app used the microphone. A note is hers if a recording
 * (not ours) ended shortly before the file appeared and lasted about as long as the note. Received notes come with no
 * recording.
 */
class VoiceNoteWatcher : Service() {
    companion object {
        const val ROOT = "/sdcard/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes"
        const val LEGACY_ROOT = "/sdcard/WhatsApp/Media/WhatsApp Voice Notes"
        // Recording end -> file appears. Offline notes are only written when they're sent (29 s in the Dec 9 test).
        private const val MATCH_WINDOW_MS = 10 * 60_000L
        /** Another app (WhatsApp) is using the microphone right now. */
        @Volatile var othersRecording = false
            private set

        fun start(context: Context) {
            val i = Intent(context, VoiceNoteWatcher::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }
    }

    private data class Rec(val startMs: Long, val endMs: Long, var used: Boolean = false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())
    private val observers = mutableMapOf<String, FileObserver>()
    private val recordings = ArrayDeque<Rec>()
    private var recStart = 0L
    private val seen = mutableSetOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    // Every startForegroundService() call must be answered with startForeground(), also when we're already running.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notification())
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        startForeground(1, notification())
        WaLog.init(this)
        (getSystemService(AUDIO_SERVICE) as AudioManager).registerAudioRecordingCallback(recCallback, main)
        for (root in listOf(ROOT, LEGACY_ROOT)) watchRoot(File(root))
        write(JSONObject().put("event", "watcher_started").put("dirs", observers.keys.joinToString()))
        BridgeProcess.start(this, scope)  // the WhatsApp linked device, on this phone
        A11yGuard.ensure(this)
        A11yGuard.watch(this)
        scope.launch { while (true) { delay(60_000); Engines.releaseIfIdle(15 * 60_000L) } }
        // Right after the process starts, external storage can list as empty (Android 10, seen Dec 10): the week folder
        // wasn't watched and notes were missed. Rescan often at first, then every minute, and pick up any note that
        // appeared since we started without an event.
        scope.launch {
            var i = 0
            while (true) {
                delay(if (i++ < 12) 5_000 else 60_000)
                main.post { rescan() }
            }
        }
    }

    private val recCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            othersRecording = configs.isNotEmpty() && !Recorder.active
            if (configs.isNotEmpty()) Speaker.stopAll()  // any recording (WhatsApp's mic or our keyboard) silences us
            val now = System.currentTimeMillis()
            if (othersRecording && recStart == 0L) {
                recStart = now
                // She may be recording a WhatsApp note: get the bridge online now, so it receives the note live.
                if (Bridge.enabled) scope.launch(Dispatchers.IO) { Bridge.call("POST", "/wake") }
            }
            if (!othersRecording && recStart != 0L) {
                synchronized(recordings) {
                    recordings.addLast(Rec(recStart, now))
                    while (recordings.size > 20) recordings.removeFirst()
                }
                recStart = 0L
            }
        }
    }

    private val startedAt = System.currentTimeMillis()

    private fun rescan() {
        val before = observers.size
        for (root in listOf(ROOT, LEGACY_ROOT)) watchRoot(File(root))
        if (observers.size != before) write(JSONObject().put("event", "watcher_rescan").put("dirs", observers.keys.joinToString()))
        for (path in observers.keys.toList()) File(path).listFiles()
            ?.filter { it.name.endsWith(".opus", true) && it.lastModified() >= startedAt - 5_000 && it.name !in seen }
            ?.forEach { onNewFile(it) }
    }

    private fun watchRoot(root: File) {
        if (!root.isDirectory) return
        // New week folders (e.g. 202651) appear under the root; FileObserver isn't recursive.
        observe(root.path, FileObserver.CREATE or FileObserver.MOVED_TO) { name ->
            val d = File(root, name)
            if (d.isDirectory) main.postDelayed({ watchDir(d) }, 500)
        }
        root.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.takeLast(2)?.forEach { watchDir(it) }
    }

    private fun watchDir(dir: File) {
        observe(dir.path, FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.CREATE) { name ->
            if (name.endsWith(".opus", true)) onNewFile(File(dir, name))
        }
    }

    @Suppress("DEPRECATION")
    private fun observe(path: String, mask: Int, onEvent: (String) -> Unit) {
        if (observers.containsKey(path)) return
        val o = object : FileObserver(path, mask) {
            override fun onEvent(event: Int, name: String?) { if (name != null) main.post { onEvent(name) } }
        }
        o.startWatching()
        observers[path] = o
    }

    private fun onNewFile(f: File) {
        if (!seen.add(f.name)) return
        val appeared = System.currentTimeMillis()
        scope.launch {
            delay(800)  // let the write finish
            val durMs = runCatching {
                MediaMetadataRetriever().run { setDataSource(f.path); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong().also { release() } }
            }.getOrDefault(-1L)
            // Her recordings matched the note within 0.1 s (Dec 9). Each recording can match only one note, so a note
            // received right after hers can't reuse it.
            val rec = synchronized(recordings) {
                recordings.lastOrNull { r ->
                    val len = r.endMs - r.startMs
                    !r.used && appeared - r.endMs in -2_000..MATCH_WINDOW_MS && durMs > 0 && len in (durMs - 300)..(durMs + 1500)
                }?.also { it.used = true }
            }
            val recMs = rec?.let { it.endMs - it.startMs }
            // Also ask the accessibility service which chat was open when the recording ended. No chat open: the
            // microphone was used by something else (a call, a recorder app), so it isn't her note after all.
            val a11y = WaAccessibility.instance
            val chat = rec?.let { a11y?.chatAt(it.endMs - 200) }
            val hers = rec != null && (a11y == null || chat != null)
            val row = JSONObject().put("event", "voice_note").put("file", f.name).put("size", f.length())
                .put("duration_ms", durMs).put("appeared", appeared)
                .put("rec_ms", recMs ?: JSONObject.NULL).put("rec_end_before_ms", rec?.let { appeared - it.endMs } ?: JSONObject.NULL)
                .put("hers", hers).put("chat", chat ?: JSONObject.NULL).put("a11y", a11y != null)
            if (hers) {
                runCatching {
                    val samples = OpusDecoder.decode16k(f)
                    val r = Engines.get()?.transcribe(samples)
                    row.put("text", r?.text ?: JSONObject.NULL).put("compute_ms", r?.computeMs ?: JSONObject.NULL)
                        .put("total_ms", System.currentTimeMillis() - appeared)
                    if (!r?.text.isNullOrBlank()) post(f, r!!.text, chat, durMs, appeared)
                }.onFailure { row.put("error", it.toString()) }
            }
            write(row)
            // Our guess (recording length) misses a few of hers (Dec 11–14: 6 of ~150). The bridge knows WhatsApp's own
            // "sent by me" flag, so ask it about every note we judged not hers.
            if (!hers && Bridge.enabled && durMs > 0) launch(Dispatchers.IO) {
                val sha = runCatching { Bridge.sha256(f) }.getOrNull() ?: return@launch
                val r = Bridge.call("GET", "/note?sha256=$sha", readTimeoutMs = 90_000)
                val mine = r.ok && runCatching { JSONObject(r.body).optBoolean("from_me") }.getOrDefault(false)
                if (!mine) return@launch
                val text = runCatching { Engines.get()?.transcribe(OpusDecoder.decode16k(f))?.text }.getOrNull()
                WaLog.event("hers_by_bridge", "file" to f.name, "text" to text)
                if (!text.isNullOrBlank()) post(f, text, chat, durMs, appeared)
            }
        }
    }

    private fun write(row: JSONObject) = WaLog.write(row)

    /**
     * Posts the transcript: through the bridge server when it's configured (in the background, a reply quoting her
     * note); otherwise, or if the server can't match the note, through the accessibility service in that chat.
     */
    private fun post(f: File, text: String, chat: String?, durMs: Long, appeared: Long) {
        val settings = org.atypicalspeech.voice.core.Settings(this)
        if (chat != null && chat in settings.waBlocklist) { WaLog.event("tx_blocked", "file" to f.name, "chat" to chat); return }
        if (!settings.waSend) return
        if (!Bridge.enabled || !settings.waBridge) { if (chat != null) WaAccessibility.instance?.deliver(text, chat, f.name); return }
        scope.launch(Dispatchers.IO) {
            val sha = runCatching { Bridge.sha256(f) }.getOrDefault("")
            // 404 = the bridge hasn't got its copy of the note yet (sometimes it arrives late, resent by her phone):
            // ask again for ~3 min before falling back to typing it in the chat.
            var r = Bridge.send(sha, text, durMs, appeared)
            for (wait in listOf(20_000L, 60_000L)) {
                if (r.code != 404) break
                delay(wait)
                r = Bridge.send(sha, text, durMs, appeared)
            }
            WaLog.event(if (r.ok) "bridge_sent" else "bridge_failed", "file" to f.name, "code" to r.code, "resp" to r.body,
                "delay_ms" to System.currentTimeMillis() - appeared)
            if (r.ok) {
                if (!r.body.contains("\"already\":true")) WaAccessibility.instance?.speakSent(text)
            } else if (chat != null) {
                WaAccessibility.instance?.deliver(text, chat, f.name)  // fallback: post when she's in that chat
            }
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("wa", "תמלול וואטסאפ", NotificationManager.IMPORTANCE_MIN))
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "wa") else Notification.Builder(this)
        return b.setContentTitle(getString(org.atypicalspeech.voice.R.string.app_name)).setContentText("מתמלל הודעות קוליות")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).setOngoing(true).build()
    }

    override fun onDestroy() {
        observers.values.forEach { it.stopWatching() }
        (getSystemService(AUDIO_SERVICE) as AudioManager).unregisterAudioRecordingCallback(recCallback)
        scope.cancel()
        super.onDestroy()
    }
}
