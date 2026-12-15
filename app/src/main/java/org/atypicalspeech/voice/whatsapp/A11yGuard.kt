package org.atypicalspeech.voice.whatsapp

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Keeps our WhatsApp accessibility service enabled. On her Samsung a force-stop (and some updates) silently removes it
 * from the enabled list. With WRITE_SECURE_SETTINGS, granted once over adb
 * (`adb shell pm grant org.atypicalspeech.voice android.permission.WRITE_SECURE_SETTINGS`), the app puts it back on every start
 * and boot. Without the grant this does nothing.
 */
object A11yGuard {
    private var observer: android.database.ContentObserver? = null

    /**
     * Re-checks whenever the enabled list changes (Samsung removes us a few seconds after a force-stop, so a check at
     * start alone misses it). Note: turning the service off in Android's settings won't stick while this runs; use the
     * app's own "send transcripts" switch instead.
     */
    fun watch(context: Context) {
        if (observer != null) return
        val app = context.applicationContext
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        observer = object : android.database.ContentObserver(h) {
            override fun onChange(selfChange: Boolean) { h.postDelayed({ ensure(app) }, 1500) }
        }
        app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer!!)
        h.postDelayed({ ensure(app) }, 8000)
    }

    fun ensure(context: Context) {
        if (context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return
        val me = android.content.ComponentName(context.packageName, WaAccessibility::class.java.name)
        val r = context.contentResolver
        runCatching {
            val cur = Settings.Secure.getString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').filter { it.isNotBlank() }
            // Entries of this app that point to a class that no longer exists (renamed in an update) are dropped.
            val kept = cur.filter { e ->
                val c = android.content.ComponentName.unflattenFromString(e)
                c == null || c.packageName != context.packageName || c == me
            }
            if (kept.none { android.content.ComponentName.unflattenFromString(it) == me } || kept != cur) {
                val list = kept.filter { android.content.ComponentName.unflattenFromString(it) != me } + me.flattenToShortString()
                Settings.Secure.putString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.joinToString(":"))
                Settings.Secure.putInt(r, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                WaLog.event("a11y_reenabled")
            }
        }.onFailure { WaLog.event("a11y_reenable_failed", "error" to it.toString()) }
    }
}
