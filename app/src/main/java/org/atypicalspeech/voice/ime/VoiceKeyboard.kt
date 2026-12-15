package org.atypicalspeech.voice.ime

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.atypicalspeech.voice.core.Engines
import org.atypicalspeech.voice.core.LevelBar
import org.atypicalspeech.voice.core.RecordingStore
import org.atypicalspeech.voice.core.Recorder
import org.atypicalspeech.voice.core.Settings
import org.atypicalspeech.voice.core.Speaker
import org.atypicalspeech.voice.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Voice keyboard for someone who can't read or type. Few, big, colored buttons; every state looks different.
 *
 *  READY       one big green 🎤. Hold it and talk (release = done), or tap once to start and tap again to stop.
 *  RECORDING   big red ⏹ + timer + level bar.
 *  WORKING     grey ⏳.
 *  RESULT      the text in big letters, 🔊 to hear it again, then: big red ✗ (delete it) | small 🎤 (add more) |
 *              big green ✓ (send / search).
 *
 * Switching to another keyboard is done from the app (or Android's keyboard icon), not here, so she can't lose it.
 */
class VoiceKeyboard : InputMethodService(), CoroutineScope by MainScope() {
    private enum class State { READY, LOADING, RECORDING, WORKING, RESULT }

    private lateinit var settings: Settings
    private lateinit var speaker: Speaker
    private lateinit var resultRow: LinearLayout
    private lateinit var resultText: TextView
    private lateinit var level: LevelBar
    private lateinit var mic: Button
    private lateinit var decision: LinearLayout
    private lateinit var yes: Button
    private var state = State.READY
    private var recorder: Recorder? = null
    private var pressStart = 0L
    private var stopWhenStarted = false
    private var timerJob: Job? = null
    private var lastInserted = ""
    private var lastText = ""
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70) }

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        speaker = Speaker(this)
        launch(Dispatchers.Default) { Engines.get() }  // warm the model as soon as the keyboard exists
    }

    private fun rounded(color: Int) = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(color) }

    private fun bigButton(label: String, color: Int, size: Float = 44f) = Button(this).apply {
        text = label
        textSize = size
        setTextColor(Color.WHITE)
        isAllCaps = false
        background = rounded(color)
    }

    private fun margins(lp: LinearLayout.LayoutParams) = lp.apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(240, 240, 244))
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        // Result row: text in big letters (tap it to hear it again) + 🔊
        resultRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        resultText = TextView(this).apply {
            textSize = 26f
            setTextColor(Color.BLACK)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 3
            setPadding(dp(12), dp(4), dp(12), dp(4))
            textDirection = View.TEXT_DIRECTION_RTL
            setOnClickListener { speaker.speak(lastText) }
        }
        resultRow.addView(resultText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val replay = bigButton("🔊", Color.rgb(90, 130, 210), 26f).apply { setOnClickListener { speaker.speak(lastText) } }
        resultRow.addView(replay, margins(LinearLayout.LayoutParams(dp(72), dp(64))))
        root.addView(resultRow)

        level = LevelBar(this)
        root.addView(level, margins(LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(14))))

        // Mic: hold to talk, or tap to start / tap to stop.
        mic = bigButton("🎤", Color.rgb(46, 160, 90), 56f)
        mic.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> onPress()
                MotionEvent.ACTION_UP -> onRelease()
            }
            true
        }
        root.addView(mic, margins(LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(150))))

        // After a result: ✗ | 🎤 | ✓  (✓ is the mic's place, so the next thing to do is where her finger is)
        decision = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val no = bigButton("✗", Color.rgb(215, 60, 60), 56f).apply { setOnClickListener { reject() } }
        val more = bigButton("🎤", Color.rgb(46, 160, 90), 30f).apply {
            setOnClickListener { state = State.READY; render(); onPress(); onRelease() }
        }
        yes = bigButton("✓", Color.rgb(46, 160, 90), 56f).apply { setOnClickListener { accept() } }
        decision.addView(no, margins(LinearLayout.LayoutParams(0, dp(150), 2f)))
        decision.addView(more, margins(LinearLayout.LayoutParams(0, dp(150), 1f)))
        decision.addView(yes, margins(LinearLayout.LayoutParams(0, dp(150), 2f)))
        root.addView(decision)

        render()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!restarting && state == State.RESULT) { state = State.READY; lastInserted = ""; lastText = "" }
        Log.i("AtypicalVoice", "editor pkg=${info?.packageName} mime=${info?.contentMimeTypes?.joinToString()}")
        render()
    }

    private fun isSearchField(): Boolean {
        val info = currentInputEditorInfo ?: return false
        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        return action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO ||
            info.packageName in org.atypicalspeech.voice.core.KeyboardSwitcher.VOICE_APPS
    }

    private fun yesLabel(): String {
        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        return if (action == EditorInfo.IME_ACTION_SEARCH) "🔍" else "✓"
    }

    private fun render() {
        if (!::mic.isInitialized) return
        val result = state == State.RESULT
        resultRow.visibility = if (lastText.isNotEmpty() && (result || state == State.READY)) View.VISIBLE else View.GONE
        resultText.text = lastText
        decision.visibility = if (result) View.VISIBLE else View.GONE
        mic.visibility = if (result) View.GONE else View.VISIBLE
        level.visibility = if (state == State.RECORDING) View.VISIBLE else View.INVISIBLE
        yes.text = yesLabel()
        when (state) {
            State.READY -> { mic.text = "🎤"; mic.background = rounded(Color.rgb(46, 160, 90)) }
            State.LOADING, State.WORKING -> { mic.text = "⏳"; mic.background = rounded(Color.rgb(170, 170, 178)) }
            State.RECORDING -> mic.background = rounded(Color.rgb(215, 60, 60))  // text = ⏹ + timer
            State.RESULT -> {}
        }
    }

    private fun onPress() {
        when (state) {
            State.RECORDING -> { recorder?.stop(); return }  // second tap = stop
            State.READY -> {}
            else -> return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return
        }
        pressStart = System.currentTimeMillis()
        stopWhenStarted = false
        record()
    }

    private fun onRelease() {
        if (pressStart == 0L) return
        val held = System.currentTimeMillis() - pressStart > 600
        pressStart = 0L
        val rec = recorder
        if (held) {  // hold-to-talk: releasing ends it
            if (rec != null) rec.stop() else stopWhenStarted = true
        } else {     // quick tap: keep recording until silence or the next tap
            rec?.holding = false
        }
    }

    private fun record() {
        Speaker.stopAll()  // never talk over her
        val source = "keyboard:" + (currentInputEditorInfo?.packageName ?: "?")
        // Which WhatsApp chat she is dictating into (from the accessibility service), for the labeling app.
        val chat = if (source == "keyboard:com.whatsapp") org.atypicalspeech.voice.whatsapp.WaAccessibility.instance?.currentChat else null
        launch {
            if (Engines.loaded == null) {
                state = State.LOADING; render()
                withContext(Dispatchers.Default) { Engines.get() }
                if (Engines.loaded == null) { state = State.READY; render(); fail(); return@launch }
            }
            val rec = Recorder(silenceMs = settings.silenceMs, maxMs = 60_000, noSpeechMs = 10_000).apply {
                holding = pressStart != 0L  // still pressed: hold mode until released
            }
            recorder = rec
            if (stopWhenStarted) rec.stop()
            state = State.RECORDING; render()
            buzz(40); tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            val t0 = System.currentTimeMillis()
            timerJob = launch {
                while (isActive) {
                    val s = (System.currentTimeMillis() - t0) / 1000
                    mic.text = "⏹  %d:%02d".format(s / 60, s % 60)
                    delay(250)
                }
            }
            val samples = withContext(Dispatchers.Default) { rec.record { level.setRms(it) } }
            timerJob?.cancel()
            recorder = null
            level.reset()
            buzz(25)
            state = State.WORKING; render()
            val r = if (samples.isEmpty()) null else withContext(Dispatchers.Default) { Engines.get()?.transcribe(samples) }
            Log.i("AtypicalVoice", "recording ${rec.stats} samples=${samples.size} text='${r?.text}' computeMs=${r?.computeMs}")
            if (r == null || r.text.isBlank()) {
                if (settings.saveRecordings && samples.isNotEmpty() && r != null)  // keep failures too: they show what goes wrong
                    withContext(Dispatchers.IO) { RecordingStore(this@VoiceKeyboard).save(samples, r, "$source:empty", chat) }
                state = if (lastText.isNotEmpty()) State.RESULT else State.READY; render()
                fail(if (samples.isEmpty()) "לא שמעתי. נסי שוב" else "לא הבנתי. נסי שוב")
                return@launch
            }
            val ic = currentInputConnection
            if (ic != null) {
                val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
                val text = (if (before.isNotEmpty() && !before.endsWith(" ") && !before.endsWith("\n")) " " else "") + r.text
                ic.commitText(text, 1)
                lastInserted = if (state == State.WORKING && lastText.isNotEmpty()) lastInserted + text else text
            }
            lastText = if (lastText.isNotEmpty()) "$lastText ${r.text}" else r.text
            state = State.RESULT; render()
            if (settings.readBack) speaker.speak(r.text)
            // In a search box (YouTube, YT Music, Google, Maps…) search right away: she shouldn't have to find ✓.
            if (settings.autoSearch && isSearchField()) launch {
                delay(700)
                if (state == State.RESULT) accept()
            }
            if (settings.saveRecordings) withContext(Dispatchers.IO) { RecordingStore(this@VoiceKeyboard).save(samples, r, source, chat) }
        }
    }

    /** ✗: remove what was just dictated. */
    private fun reject() {
        val ic = currentInputConnection
        if (ic != null && lastInserted.isNotEmpty() &&
            ic.getTextBeforeCursor(lastInserted.length, 0)?.toString() == lastInserted) {
            ic.deleteSurroundingText(lastInserted.length, 0)
        }
        clearResult()
        buzz(30)
    }

    /** ✓: send / search / enter. */
    private fun accept() {
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noAction = (info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        if (!noAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            currentInputConnection?.performEditorAction(action)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)  // in WhatsApp this sends only if "Enter is send" is on
        }
        clearResult()
        buzz(30)
    }

    private fun clearResult() {
        lastInserted = ""
        lastText = ""
        state = State.READY
        render()
    }

    /** Something didn't work: short error sound + buzz, and say what to do (she can't read a message). */
    private fun fail(say: String = "משהו לא עבד. נסי שוב") {
        tone.startTone(ToneGenerator.TONE_PROP_NACK, 200)
        buzz(200)
        launch { delay(350); speaker.speak(say) }
    }

    private fun buzz(ms: Long) {
        val v = getSystemService(VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        recorder?.stop()
        speaker.shutdown()
        cancel()
        super.onDestroy()
    }
}
