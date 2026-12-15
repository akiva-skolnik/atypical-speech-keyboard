package org.atypicalspeech.voice

import android.app.Application
import org.atypicalspeech.voice.core.Engines

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Engines.init(this)
        org.atypicalspeech.voice.whatsapp.WaLog.init(this)
        org.atypicalspeech.voice.whatsapp.A11yGuard.ensure(this)  // after a force-stop, opening the app turns it back on
    }
}
