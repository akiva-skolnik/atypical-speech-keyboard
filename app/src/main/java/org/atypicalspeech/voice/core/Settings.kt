package org.atypicalspeech.voice.core

import android.content.Context

class Settings(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var threads: Int
        get() = p.getInt("threads", 4)
        set(v) = p.edit().putInt("threads", v).apply()
    /** Silence that ends a recording. Long (5 s), because she pauses and stutters; the stop button ends it sooner. */
    var silenceMs: Int
        get() = p.getInt("silence_ms", 5000)
        set(v) = p.edit().putInt("silence_ms", v).apply()
    var readBack: Boolean
        get() = p.getBoolean("read_back", true)
        set(v) = p.edit().putBoolean("read_back", v).apply()
    var saveRecordings: Boolean
        get() = p.getBoolean("save_recordings", true)
        set(v) = p.edit().putBoolean("save_recordings", v).apply()
    /** Post "📝 transcript" after her WhatsApp voice notes. */
    var waSend: Boolean
        get() = p.getBoolean("wa_send", true)
        set(v) = p.edit().putBoolean("wa_send", v).apply()
    /** Post transcripts through the bridge server (background reply, nothing moves on her screen). */
    var waBridge: Boolean
        get() = p.getBoolean("wa_bridge", true)
        set(v) = p.edit().putBoolean("wa_bridge", v).apply()
    /** Floating 🔊 in WhatsApp chats that reads incoming messages. */
    var waReadButton: Boolean
        get() = p.getBoolean("wa_read_button", false)
        set(v) = p.edit().putBoolean("wa_read_button", v).apply()
    /** Chat names (as WhatsApp shows them) that never get transcripts. */
    var waBlocklist: Set<String>
        get() = p.getStringSet("wa_blocklist", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("wa_blocklist", v).apply()
    /** After posting a transcript, read it aloud so she knows what appeared. */
    var waSpeakSent: Boolean
        get() = p.getBoolean("wa_speak_sent", true)
        set(v) = p.edit().putBoolean("wa_speak_sent", v).apply()
    /** Opens the hidden settings (3-second press on the top bar). Default: SETTINGS_PIN from apps/android/.env, else 1234. */
    var pin: String
        get() = p.getString("pin", null) ?: org.atypicalspeech.voice.BuildConfig.SETTINGS_PIN.ifEmpty { "1234" }
        set(v) = p.edit().putString("pin", v).apply()
    /** In search boxes, search as soon as her words are in (no ✓). */
    var autoSearch: Boolean
        get() = p.getBoolean("auto_search", true)
        set(v) = p.edit().putBoolean("auto_search", v).apply()
    /** Switch keyboards by app: ours in search/listening apps, her regular keyboard everywhere else (WhatsApp too). */
    var keyboardPerApp: Boolean
        get() = p.getBoolean("keyboard_per_app", true)
        set(v) = p.edit().putBoolean("keyboard_per_app", v).apply()
}
