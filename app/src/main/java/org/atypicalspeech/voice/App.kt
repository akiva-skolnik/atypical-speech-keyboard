package org.atypicalspeech.voice

import android.app.Application
import org.atypicalspeech.voice.core.Engines

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Engines.init(this)
        org.atypicalspeech.voice.whatsapp.WaLog.init(this)
        // After a force-stop (or an update that renamed a component), opening the app turns these back on.
        org.atypicalspeech.voice.whatsapp.A11yGuard.ensure(this)
        org.atypicalspeech.voice.core.KeyboardSwitcher.ensureEnabled(this)
    }
}
