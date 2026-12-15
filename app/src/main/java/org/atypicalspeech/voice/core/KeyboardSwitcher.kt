package org.atypicalspeech.voice.core

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings as Sys
import android.util.Log

/**
 * Picks the keyboard by app: our voice keyboard in search/listening apps ([VOICE_APPS]), her regular keyboard
 * everywhere else (she likes it, and WhatsApp / settings / passwords need letters). Called by the accessibility
 * service when the foreground app changes. Needs WRITE_SECURE_SETTINGS (granted once over adb), else does nothing.
 */
object KeyboardSwitcher {
    val VOICE_APPS = setOf(
        "com.google.android.youtube", "com.google.android.apps.youtube.music", "com.google.android.apps.youtube.kids",
        "com.google.android.googlequicksearchbox", "com.google.android.apps.maps", "com.android.chrome",
        "com.sec.android.app.music", "com.spotify.music",
    )
    private var lastPkg: String? = null

    fun onForeground(context: Context, pkg: String) {
        if (pkg == lastPkg) return
        lastPkg = pkg
        if (!Settings(context).keyboardPerApp) return
        if (context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return
        val r = context.contentResolver
        val ours = "${context.packageName}/.ime.VoiceKeyboard"
        val enabled = Sys.Secure.getString(r, Sys.Secure.ENABLED_INPUT_METHODS).orEmpty()
            .split(':').map { it.substringBefore(';') }.filter { it.isNotBlank() }
        if (ours !in enabled) return  // our keyboard isn't enabled: leave everything alone
        val regular = enabled.firstOrNull { it != ours } ?: return
        val want = if (pkg in VOICE_APPS) ours else regular
        val cur = Sys.Secure.getString(r, Sys.Secure.DEFAULT_INPUT_METHOD)
        if (cur != want) runCatching {
            Sys.Secure.putString(r, Sys.Secure.DEFAULT_INPUT_METHOD, want)
            Log.i("AtypicalVoice", "keyboard for $pkg -> $want")
        }
    }
}
