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

    private fun ours(context: Context) =
        android.content.ComponentName(context.packageName, org.atypicalspeech.voice.ime.VoiceKeyboard::class.java.name)

    /** "pkg/.ime.X" and "pkg/full.name.X" are the same keyboard. */
    private fun same(entry: String, c: android.content.ComponentName) =
        android.content.ComponentName.unflattenFromString(entry) == c

    /**
     * Keeps our keyboard in the enabled list (with WRITE_SECURE_SETTINGS): replaces an entry of this app that no longer
     * exists (the keyboard class was renamed in an update) and, when per-app switching is on, re-adds ours if missing.
     */
    fun ensureEnabled(context: Context) {
        if (context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return
        val r = context.contentResolver
        val ours = ours(context)
        val pm = context.packageManager
        val raw = Sys.Secure.getString(r, Sys.Secure.ENABLED_INPUT_METHODS).orEmpty().split(':').filter { it.isNotBlank() }
        fun stale(e: String): Boolean {
            val c = android.content.ComponentName.unflattenFromString(e.substringBefore(';')) ?: return false
            return c.packageName == context.packageName && c != ours &&
                runCatching { pm.getServiceInfo(c, 0) }.isFailure
        }
        val hadStale = raw.any { stale(it) }
        val kept = raw.filterNot { stale(it) }
        val want = if (kept.none { same(it.substringBefore(';'), ours) } && (hadStale || Settings(context).keyboardPerApp))
            kept + ours.flattenToShortString() else kept
        if (want != raw) runCatching {
            Sys.Secure.putString(r, Sys.Secure.ENABLED_INPUT_METHODS, want.joinToString(":"))
            val def = Sys.Secure.getString(r, Sys.Secure.DEFAULT_INPUT_METHOD).orEmpty()
            if (stale(def)) Sys.Secure.putString(r, Sys.Secure.DEFAULT_INPUT_METHOD, ours.flattenToShortString())
            Log.i("AtypicalVoice", "keyboard list fixed: $want")
        }
    }

    fun onForeground(context: Context, pkg: String) {
        if (pkg == lastPkg) return
        lastPkg = pkg
        if (!Settings(context).keyboardPerApp) return
        if (context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return
        val r = context.contentResolver
        val ours = ours(context)
        val enabled = Sys.Secure.getString(r, Sys.Secure.ENABLED_INPUT_METHODS).orEmpty()
            .split(':').map { it.substringBefore(';') }.filter { it.isNotBlank() }
        if (enabled.none { same(it, ours) }) return  // our keyboard isn't enabled: leave everything alone
        val regular = enabled.firstOrNull { !same(it, ours) } ?: return
        val want = if (pkg in VOICE_APPS) ours.flattenToShortString() else regular
        val cur = Sys.Secure.getString(r, Sys.Secure.DEFAULT_INPUT_METHOD)
        if (cur != want) runCatching {
            Sys.Secure.putString(r, Sys.Secure.DEFAULT_INPUT_METHOD, want)
            Log.i("AtypicalVoice", "keyboard for $pkg -> $want")
        }
    }
}
