package org.atypicalspeech.voice.whatsapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the WhatsApp voice-note watcher after the phone reboots. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            A11yGuard.ensure(context)
            VoiceNoteWatcher.start(context)
        }
    }
}
