package org.atypicalspeech.voice.whatsapp

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import org.atypicalspeech.voice.core.Settings
import org.atypicalspeech.voice.core.Speaker
import java.util.Locale

/**
 * WhatsApp side of the app (M4):
 * 1. Knows which chat is open, and when, so a voice note can be tied to the chat she recorded it in.
 * 2. Posts "📝 <transcript>" into that chat right after her note, but only while that same chat is open, the text box is
 *    empty and she isn't recording. Otherwise the transcript waits (up to [PENDING_MAX_MS]) until she's back in that chat.
 * 3. Shows a small floating 🔊 inside chats that reads the last text message aloud, hers or not (tap again: the one before).
 * 4. Reads each transcript it posts aloud, so she knows what the new text under her note is.
 * Works from WhatsApp's view ids (checked on 2.26.47.82). If they change, nothing is sent and the log says why.
 */
class WaAccessibility : AccessibilityService() {
    companion object {
        const val WA = "com.whatsapp"
        private const val ID = "com.whatsapp:id/"
        private const val PENDING_MAX_MS = 6 * 60 * 60_000L
        private val BIDI = Regex("[\u200e\u200f\u202a-\u202e\u2066-\u2069]")
        fun clean(s: String?): String = BIDI.replace(s.orEmpty(), "").trim()
        @Volatile var instance: WaAccessibility? = null
            private set
    }

    private class Pending(val chat: String, val text: String, val file: String, val created: Long)


    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: Settings
    private var speaker: Speaker? = null
    /** (time, open chat or null) whenever it changes. */
    private val timeline = ArrayDeque<Pair<Long, String?>>()
    /** The WhatsApp chat open right now (null: not in a chat). */
    var currentChat: String? = null
        private set
    private val pending = ArrayList<Pending>()
    private var sending = false
    private var lastCheck = 0L
    private var button: TextView? = null
    private var readIndex = 0
    private var lastTap = 0L

    override fun onServiceConnected() {
        instance = this
        settings = Settings(this)
        speaker = Speaker(this)
        WaLog.init(this)
        WaLog.event("a11y_started")
        // Android restarts this service by itself (after an update, a crash, a reboot); the watcher it needs does not
        // come back on its own after an app update, so start it from here too (no-op if it's running).
        runCatching { VoiceNoteWatcher.start(this) }.onFailure { WaLog.event("watcher_start_failed", "error" to it.toString()) }
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        hideButton()
        speaker?.shutdown()
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString()
        // A new app in front: pick its keyboard (ours in search apps, her regular one elsewhere). Keyboards and the
        // system UI also send window events; they are not "the app".
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != null && pkg != packageName &&
            pkg != "com.android.systemui" && !pkg.contains("honeyboard") && !pkg.contains("inputmethod") &&
            rootInActiveWindow?.packageName?.toString() == pkg) {
            org.atypicalspeech.voice.core.KeyboardSwitcher.onForeground(this, pkg)
        }
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (pkg != WA) return
            val now = System.currentTimeMillis()
            if (now - lastCheck < 400) return  // chat lists change constantly
            lastCheck = now
        }
        refresh()
    }

    /** Re-reads which chat is open; shows/hides 🔊; delivers pending transcripts for this chat. */
    private fun refresh() {
        val root = rootInActiveWindow
        // Our own keyboard or a system popup over WhatsApp isn't the active window: keep the last state then.
        val rootPkg = root?.packageName?.toString() ?: return
        if (rootPkg == packageName || rootPkg == "com.android.systemui") return
        val chat = if (rootPkg == WA) find(root, "conversation_contact_name")?.text?.toString()?.trim() else null
        if (chat != currentChat) {
            currentChat = chat
            synchronized(timeline) {
                timeline.addLast(System.currentTimeMillis() to chat)
                while (timeline.size > 200) timeline.removeFirst()
            }
            readIndex = 0
            if (chat != null) showButton() else hideButton()
        }
        if (chat != null) tryDeliver(root, chat)
    }

    private fun entryEmpty(root: AccessibilityNodeInfo): Boolean {
        val entry = find(root, "entry") ?: return true
        val txt = entry.text?.toString()?.trim('\u200f', '\u200e', ' ').orEmpty()
        return txt.isEmpty() || (Build.VERSION.SDK_INT >= 26 && entry.isShowingHintText) ||
            txt == entry.hintText?.toString()?.trim('\u200f', '\u200e', ' ') || txt in setOf("הודעה", "Message", "Type a message")
    }

    /** The chat that was open at time [t] (null: not in a WhatsApp chat, or unknown). */
    fun chatAt(t: Long): String? = synchronized(timeline) { timeline.lastOrNull { it.first <= t }?.second }

    /** Reads a transcript the bridge posted, so she knows what appeared under her note. */
    fun speakSent(text: String) = main.post { if (settings.waSpeakSent) speaker?.speak(text) }

    /** Called by the watcher (any thread) when her note is transcribed. */
    fun deliver(text: String, chat: String, file: String) = main.post {
        if (chat in settings.waBlocklist) { WaLog.event("tx_blocked", "file" to file, "chat" to chat); return@post }
        pending.add(Pending(chat, text, file, System.currentTimeMillis()))
        WaLog.event("tx_queued", "file" to file, "chat" to chat, "open_chat" to currentChat,
            "active_pkg" to rootInActiveWindow?.packageName?.toString())
        refresh()
    }

    private fun tryDeliver(root: AccessibilityNodeInfo, chat: String) {
        val now = System.currentTimeMillis()
        pending.removeAll { p ->
            (now - p.created > PENDING_MAX_MS).also { if (it) WaLog.event("tx_expired", "file" to p.file, "chat" to p.chat) }
        }
        if (sending || !settings.waSend) return
        val p = pending.firstOrNull { clean(it.chat) == clean(chat) } ?: return
        if (VoiceNoteWatcher.othersRecording) { waitLog(p, "recording"); return }  // she's recording the next note
        val entry = find(root, "entry") ?: run { waitLog(p, "no_entry"); return }
        // WhatsApp's empty box reports its placeholder ("הודעה") as its text.
        if (!entryEmpty(root)) { waitLog(p, "typing"); return }  // she's typing something: wait
        sending = true
        val msg = "📝 ${p.text}"
        val ok = entry.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, msg)
        })
        if (!ok) { sending = false; pending.remove(p); WaLog.event("tx_set_failed", "file" to p.file); return }
        main.postDelayed({
            val r = rootInActiveWindow
            // Re-check the chat: if she left in the last half second, take the text back out.
            val stillThere = r != null && clean(find(r, "conversation_contact_name")?.text?.toString()) == clean(chat)
            val send = r?.let { find(it, "send") ?: findByDesc(it, listOf("שליחה", "Send")) }
            val clicked = stillThere && send != null && send.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!clicked) r?.let { find(it, "entry") }?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            })
            pending.remove(p)
            sending = false
            if (clicked && settings.waSpeakSent) speaker?.speak(p.text)
            WaLog.event(if (clicked) "tx_sent" else "tx_send_failed", "file" to p.file, "chat" to chat,
                "delay_ms" to System.currentTimeMillis() - p.created, "found_send" to (send != null), "still_there" to stillThere)
        }, 500)
    }

    private val waitLogged = HashSet<String>()

    /** Logs once per transcript and reason why it's still waiting. */
    private fun waitLog(p: Pending, reason: String) {
        if (waitLogged.add(p.file + reason)) WaLog.event("tx_wait", "file" to p.file, "reason" to reason)
    }

    // ---- 🔊 read incoming messages aloud ----

    private fun showButton() {
        if (button != null || !settings.waReadButton) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val size = (46 * resources.displayMetrics.density).toInt()
        val b = TextView(this).apply {
            text = "🔊"
            textSize = 18f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(230, 46, 160, 67)) }
            elevation = 8f
            setOnClickListener { readAloud() }
        }
        val lp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (8 * resources.displayMetrics.density).toInt()
            y = (resources.displayMetrics.heightPixels * 0.30).toInt()
        }
        runCatching { wm.addView(b, lp); button = b }.onFailure { WaLog.event("button_failed", "error" to it.toString()) }
    }

    private fun hideButton() {
        button?.let { runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } }
        button = null
        speaker?.stop()
    }

    private fun readAloud() {
        val root = rootInActiveWindow ?: return
        val incoming = messages(root)
        if (incoming.isEmpty()) { speaker?.speak("אין הודעה לקרוא"); return }
        val now = System.currentTimeMillis()
        // A second tap soon after goes one message back.
        readIndex = if (now - lastTap < 20_000) readIndex + 1 else 0
        lastTap = now
        if (readIndex >= incoming.size) readIndex = 0
        val text = incoming[incoming.size - 1 - readIndex]
        speaker?.speak(text)
        WaLog.event("read_aloud", "chat" to currentChat, "index" to readIndex, "chars" to text.length)
    }

    /** Text of the text messages on screen (hers and others', including posted transcripts), oldest first. */
    private fun messages(root: AccessibilityNodeInfo): List<String> =
        root.findAccessibilityNodeInfosByViewId(ID + "message_text").mapNotNull { m ->
            m.text?.toString()?.trim()?.trim('\u200f', '\u200e')?.removePrefix("📝")?.trim()?.takeIf { it.isNotEmpty() }
        }

    // ---- helpers ----

    private fun find(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? =
        root.findAccessibilityNodeInfosByViewId(ID + id).firstOrNull()

    private fun findByDesc(root: AccessibilityNodeInfo, descs: List<String>): AccessibilityNodeInfo? {
        for (d in descs) root.findAccessibilityNodeInfosByText(d).firstOrNull {
            it.isClickable && it.contentDescription?.toString()?.trim('\u200f', ' ') == d
        }?.let { return it }
        return null
    }
}
