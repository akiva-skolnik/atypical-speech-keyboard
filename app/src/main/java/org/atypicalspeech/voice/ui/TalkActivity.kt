package org.atypicalspeech.voice.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.atypicalspeech.voice.core.AsrResult
import org.atypicalspeech.voice.core.Engines
import org.atypicalspeech.voice.core.Game
import org.atypicalspeech.voice.core.LevelBar
import org.atypicalspeech.voice.core.Recorder
import org.atypicalspeech.voice.core.RecordingStore
import org.atypicalspeech.voice.core.Settings
import org.atypicalspeech.voice.core.Speaker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * Her main screen: talk face to face with someone who doesn't know her.
 * Hold (or tap) the big 🎤 → her words appear huge for the other person and are read aloud → they tap 👍 "הבנתי" and she
 * gets a ⭐ (confetti, daily goal, streak, a sticker every 5 stars). ✗ just says "let's try again": no penalties.
 * Almost no text for her: colours, emoji and sounds. Settings hide behind a 3-second press on the top bar + PIN.
 */
class TalkActivity : Activity(), CoroutineScope by MainScope() {
    private enum class State { READY, LOADING, RECORDING, WORKING, SHOW }

    private lateinit var settings: Settings
    private lateinit var game: Game
    private lateinit var speaker: Speaker
    private val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)

    private lateinit var root: FrameLayout
    private lateinit var stars: TextView
    private lateinit var goal: TextView
    private lateinit var streak: TextView
    private lateinit var shelf: TextView
    private lateinit var mic: TextView
    private lateinit var level: LevelBar
    private lateinit var card: LinearLayout
    private lateinit var text: TextView
    private lateinit var actions: LinearLayout

    private var state = State.READY
    private var recorder: Recorder? = null
    private var pressStart = 0L
    private var stopWhenStarted = false
    private var timerJob: Job? = null
    private var idlePulse: ObjectAnimator? = null
    private var spin: ObjectAnimator? = null
    /** The last result, saved once we know whether it was understood (👍 / ✗ / next recording). */
    private var lastSamples: FloatArray? = null
    private var lastResult: AsrResult? = null
    private var flipped = false

    private val green = Color.rgb(46, 170, 90)
    private val red = Color.rgb(226, 72, 72)
    private val bg = Color.rgb(255, 248, 236)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        game = Game(this)
        speaker = Speaker(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        build()
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        org.atypicalspeech.voice.whatsapp.VoiceNoteWatcher.start(this)
        launch { withContext(Dispatchers.Default) { Engines.get() } }  // load the model in the background
        render()
        // adb only (UI check without speaking): am start -n org.atypicalspeech.voice/.ui.TalkActivity --es demo_text "<text>"
        intent.getStringExtra("demo_text")?.let { t ->
            lastResult = AsrResult(t, 0f, 0)
            state = State.SHOW; render()
            showText(t)
        }
    }

    // ---------------------------------------------------------------- layout

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun pill(color: Int, radius: Int = 40) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    private fun label(size: Float, color: Int = Color.rgb(60, 50, 40)) = TextView(this).apply {
        textSize = size; setTextColor(color); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
    }

    private fun build() {
        root = FrameLayout(this).apply { setBackgroundColor(bg) }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(20))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // Top bar: today's stars + goal dots, streak. Holding it for 3 s opens the (PIN-protected) settings.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pill(Color.WHITE, 24)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            elevation = dp(2).toFloat()
        }
        stars = label(26f)
        goal = label(20f, Color.rgb(240, 170, 0)).apply { setPadding(dp(10), 0, dp(10), 0) }
        streak = label(22f)
        bar.addView(stars)
        bar.addView(goal)
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(streak)
        hiddenSettings(bar)
        col.addView(bar, LinearLayout.LayoutParams(-1, -2))

        shelf = label(26f).apply { setPadding(0, dp(8), 0, 0) }
        col.addView(shelf, LinearLayout.LayoutParams(-1, -2))

        // The result card (her words, huge, for the other person).
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = pill(Color.WHITE, 28)
            elevation = dp(4).toFloat()
            setPadding(dp(18), dp(18), dp(18), dp(18))
            visibility = View.GONE
        }
        text = TextView(this).apply {
            setTextColor(Color.rgb(20, 20, 20))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        card.addView(text, LinearLayout.LayoutParams(-1, 0, 1f))
        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        tools.addView(smallButton("🔊") { lastResult?.let { speaker.speak(it.text) } })
        tools.addView(smallButton("🔄") { flip() })
        card.addView(tools, LinearLayout.LayoutParams(-1, -2))
        col.addView(card, LinearLayout.LayoutParams(-1, 0, 1.2f).apply { topMargin = dp(12) })

        // 👍 / ✗ for the listener (with words: they can read).
        actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        actions.addView(bigButton("👍 הבנתי", green) { understood(true) }, LinearLayout.LayoutParams(0, dp(96), 1.4f).apply { marginEnd = dp(10) })
        actions.addView(bigButton("✗", Color.rgb(170, 170, 170)) { understood(false) }, LinearLayout.LayoutParams(0, dp(96), 0.6f))
        col.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        // The big microphone.
        val micBox = FrameLayout(this)
        mic = label(90f, Color.WHITE).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(green) }
            elevation = dp(8).toFloat()
            setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> onPress()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onRelease()
                }
                true
            }
        }
        val size = (resources.displayMetrics.widthPixels * 0.62).toInt()
        micBox.addView(mic, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        col.addView(micBox, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(12) })
        level = LevelBar(this)
        col.addView(level, LinearLayout.LayoutParams(-1, dp(14)).apply { topMargin = dp(10) })

        setContentView(root)
    }

    private fun bigButton(t: String, color: Int, onClick: () -> Unit) = label(30f, Color.WHITE).apply {
        text = t; background = pill(color, 26); elevation = dp(3).toFloat(); setOnClickListener { onClick() }
    }

    private fun smallButton(t: String, onClick: () -> Unit) = label(30f).apply {
        text = t; setPadding(dp(22), dp(6), dp(22), dp(6)); setOnClickListener { onClick() }
    }

    // ---------------------------------------------------------------- state

    private fun render() {
        stars.text = "⭐ ${game.today}"
        goal.text = (1..Game.GOAL).joinToString(" ") { if (it <= game.today) "●" else "○" }
        streak.text = if (game.streak > 0) "🔥 ${game.streak}" else ""
        shelf.text = game.stickers.joinToString(" ")
        shelf.visibility = if (game.stickers.isEmpty()) View.GONE else View.VISIBLE

        val showing = state == State.SHOW
        card.visibility = if (showing) View.VISIBLE else View.GONE
        actions.visibility = if (showing) View.VISIBLE else View.GONE
        (mic.layoutParams as FrameLayout.LayoutParams).let {
            val size = (resources.displayMetrics.widthPixels * if (showing) 0.34 else 0.62).toInt()
            it.width = size; it.height = size; mic.layoutParams = it
        }
        mic.textSize = if (showing) 48f else 90f
        val color = when (state) { State.RECORDING -> red; State.WORKING, State.LOADING -> Color.rgb(250, 180, 40); else -> green }
        (mic.background as GradientDrawable).setColor(color)
        if (state != State.RECORDING) mic.text = when (state) { State.WORKING, State.LOADING -> "⏳"; else -> "🎤" }
        level.visibility = if (state == State.RECORDING) View.VISIBLE else View.INVISIBLE

        idlePulse?.cancel(); idlePulse = null
        spin?.cancel(); spin = null; mic.rotation = 0f
        mic.scaleX = 1f; mic.scaleY = 1f
        when (state) {
            State.READY -> idlePulse = pulse(mic, 1.05f, 1400)   // gently invites her to press
            State.RECORDING -> idlePulse = pulse(mic, 1.08f, 500)
            State.WORKING, State.LOADING -> {}
            State.SHOW -> {}
        }
    }

    private fun pulse(v: View, to: Float, ms: Long) = ObjectAnimator.ofPropertyValuesHolder(v,
        android.animation.PropertyValuesHolder.ofFloat("scaleX", 1f, to),
        android.animation.PropertyValuesHolder.ofFloat("scaleY", 1f, to)).apply {
        duration = ms; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE; start()
    }

    // ---------------------------------------------------------------- talking

    private fun onPress() {
        when (state) {
            State.RECORDING -> { recorder?.stop(); return }   // second tap = stop
            State.READY, State.SHOW -> {}
            else -> return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        if (state == State.SHOW) saveLast(null)  // talking again without 👍/✗
        pressStart = System.currentTimeMillis()
        stopWhenStarted = false
        record()
    }

    private fun onRelease() {
        if (pressStart == 0L) return
        val held = System.currentTimeMillis() - pressStart > 600
        pressStart = 0L
        val rec = recorder
        if (held) { if (rec != null) rec.stop() else stopWhenStarted = true }   // hold-to-talk: releasing ends it
        else rec?.holding = false                                              // tap: until silence or next tap
    }

    private fun record() {
        Speaker.stopAll()
        launch {
            if (Engines.loaded == null) {
                state = State.LOADING; render()
                withContext(Dispatchers.Default) { Engines.get() }
                if (Engines.loaded == null) { state = State.READY; render(); sorry("משהו לא עובד"); return@launch }
            }
            val rec = Recorder(silenceMs = settings.silenceMs, maxMs = 60_000, noSpeechMs = 10_000).apply {
                holding = pressStart != 0L
            }
            recorder = rec
            if (stopWhenStarted) rec.stop()
            state = State.RECORDING; render()
            buzz(40); tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            val t0 = System.currentTimeMillis()
            timerJob = launch {
                while (isActive) {
                    val s = (System.currentTimeMillis() - t0) / 1000
                    mic.text = if (s < 3) "⏹" else "⏹\n%d".format(s)
                    delay(250)
                }
            }
            val samples = withContext(Dispatchers.Default) { rec.record { level.setRms(it) } }
            timerJob?.cancel()
            recorder = null
            level.reset()
            buzz(25)
            state = State.WORKING; render()
            spin = ObjectAnimator.ofFloat(mic, "rotation", 0f, 360f).apply {
                duration = 1200; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator(); start()
            }
            val r = if (samples.isEmpty()) null else withContext(Dispatchers.Default) { Engines.get()?.transcribe(samples) }
            if (r == null || r.text.isBlank()) {
                if (settings.saveRecordings && r != null)
                    withContext(Dispatchers.IO) { RecordingStore(this@TalkActivity).save(samples, r, "talk:empty") }
                state = State.READY; render()
                sorry(if (samples.isEmpty()) "לא שמעתי. נסי שוב" else "לא הבנתי. נסי שוב")
                return@launch
            }
            lastSamples = samples
            lastResult = r
            showText(r.text)
            setFlipped(false)
            state = State.SHOW; render()
            card.alpha = 0f; card.animate().alpha(1f).setDuration(250).start()
            speaker.speak(r.text)  // the other person hears it too
        }
    }

    /** 👍 (understood) or ✗ from the listener. */
    private fun understood(ok: Boolean) {
        if (state != State.SHOW) return
        saveLast(ok)
        state = State.READY
        if (ok) {
            val reward = game.addStar()
            render()
            celebrate(reward)
        } else {
            render()
            buzz(30)
            speaker.speak("ננסה שוב")
        }
    }

    /** Saves the last recording with whether it was understood (true / false / null = unknown), for labeling later. */
    private fun saveLast(understood: Boolean?) {
        val s = lastSamples ?: return
        val r = lastResult ?: return
        lastSamples = null; lastResult = null
        if (!settings.saveRecordings) return
        launch(Dispatchers.IO) {
            RecordingStore(this@TalkActivity).save(s, r, "talk", extra = mapOf("understood" to understood))
        }
    }

    /** Shows [t] as large as it fits in the card (short requests get huge letters). */
    private fun showText(t: String) {
        text.text = t
        text.post {
            val w = text.width - text.paddingLeft - text.paddingRight
            val h = text.height - text.paddingTop - text.paddingBottom
            if (w <= 0 || h <= 0) return@post
            var sp = 96f
            while (sp > 22f) {
                text.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                val layout = android.text.StaticLayout.Builder.obtain(t, 0, t.length, text.paint, w).build()
                if (layout.height <= h) break
                sp -= 4f
            }
        }
    }

    private fun flip() = setFlipped(!flipped)

    /** Turns the text upside down for someone sitting across from her. */
    private fun setFlipped(f: Boolean) {
        flipped = f
        text.animate().rotation(if (f) 180f else 0f).setDuration(300).start()
    }

    private fun sorry(say: String) {
        buzz(200)
        launch { delay(300); speaker.speak(say) }
    }

    // ---------------------------------------------------------------- rewards

    private fun celebrate(reward: Game.Reward) {
        tone.startTone(ToneGenerator.TONE_PROP_ACK, 200)
        buzz(60)
        confetti(if (reward.goalReached) 40 else 22)
        val big = label(140f).apply { text = if (reward.goalReached) "🏆" else "⭐"; scaleX = 0f; scaleY = 0f }
        root.addView(big, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        big.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator()).setDuration(450).withEndAction {
            big.animate().alpha(0f).translationY(-resources.displayMetrics.heightPixels * 0.35f).setStartDelay(500)
                .setDuration(500).withEndAction { root.removeView(big) }.start()
        }.start()
        stars.animate().scaleX(1.5f).scaleY(1.5f).setStartDelay(900).setDuration(200).withEndAction {
            stars.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
        }.start()
        speaker.speak(when {
            reward.goalReached -> "וואו! כל הכבוד! הגעת ליעד של היום!"
            else -> listOf("כל הכבוד!", "יופי! הבינו אותך!", "מעולה!", "איזה יופי!").random()
        })
        reward.sticker?.let { s ->
            launch {
                delay(1800)
                val gift = label(150f).apply { text = "🎁"; alpha = 0f }
                root.addView(gift, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                gift.animate().alpha(1f).setDuration(300).withEndAction {
                    gift.animate().rotationBy(20f).setDuration(120).withEndAction {
                        gift.text = s
                        gift.animate().scaleX(1.4f).scaleY(1.4f).setDuration(300).setInterpolator(OvershootInterpolator())
                            .withEndAction {
                                gift.animate().alpha(0f).translationY(-resources.displayMetrics.heightPixels * 0.4f)
                                    .setStartDelay(900).setDuration(500).withEndAction { root.removeView(gift); render() }.start()
                            }.start()
                    }.start()
                }.start()
                delay(400)
                speaker.speak("קיבלת מדבקה חדשה!")
            }
        }
    }

    private fun confetti(n: Int) {
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val bits = listOf("⭐", "🎉", "✨", "💛", "🎊", "💚", "💜")
        repeat(n) {
            val v = label(Random.nextInt(22, 40).toFloat()).apply { text = bits.random() }
            root.addView(v, FrameLayout.LayoutParams(-2, -2))
            v.x = w / 2f; v.y = h * 0.55f
            v.animate().x(Random.nextInt(0, w).toFloat()).y(Random.nextInt(-100, (h * 0.5).toInt()).toFloat())
                .rotation(Random.nextInt(-360, 360).toFloat()).alpha(0f).setDuration(Random.nextLong(900, 1600))
                .withEndAction { root.removeView(v) }.start()
        }
    }

    // ---------------------------------------------------------------- hidden settings

    /** Holding the top bar for 3 s asks for the PIN, then opens the old setup screen. */
    private fun hiddenSettings(v: View) {
        val open = Runnable { askPin() }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> v.postDelayed(open, 3000)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.removeCallbacks(open)
            }
            true
        }
    }

    private fun askPin() {
        buzz(30)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            gravity = Gravity.CENTER; textSize = 28f
        }
        AlertDialog.Builder(this).setTitle("קוד").setView(input)
            .setPositiveButton("OK") { _, _ ->
                if (input.text.toString() == settings.pin) startActivity(Intent(this, MainActivity::class.java))
            }
            .setNegativeButton("✗", null).show()
    }

    private fun buzz(ms: Long) {
        (getSystemService(VIBRATOR_SERVICE) as Vibrator).vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        super.onPause()
        recorder?.stop()
        speaker.stop()
    }

    override fun onDestroy() {
        saveLast(null)
        speaker.shutdown()
        tone.release()
        cancel()
        super.onDestroy()
    }
}
