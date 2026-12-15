package org.atypicalspeech.voice.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.atypicalspeech.voice.core.Engines
import org.atypicalspeech.voice.core.LevelBar
import org.atypicalspeech.voice.core.RecordingStore
import org.atypicalspeech.voice.core.Recorder
import org.atypicalspeech.voice.core.Settings
import org.atypicalspeech.voice.core.Speaker
import org.atypicalspeech.voice.core.Wav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Setup + test screen: model status, a mic test, and the M0 speed/accuracy benchmark. */
class MainActivity : Activity(), CoroutineScope by MainScope() {
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var mic: Button
    private lateinit var level: LevelBar
    private lateinit var settings: Settings
    private lateinit var speaker: Speaker
    private var recorder: Recorder? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        speaker = Speaker(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 60, 40, 40) }
        fun text(size: Float) = TextView(this).apply { textSize = size; setPadding(0, 12, 0, 12) }.also { col.addView(it) }
        fun button(label: String, onClick: () -> Unit) =
            Button(this).apply { text = label; setOnClickListener { onClick() } }.also { col.addView(it) }

        status = text(14f)
        mic = Button(this).apply {
            text = "🎤"
            textSize = 64f
            setOnClickListener { onMic() }
        }
        level = LevelBar(this)
        col.addView(level, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 30))
        col.addView(mic, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 520))
        result = text(22f).apply { gravity = Gravity.CENTER }
        CheckBox(this).apply {
            text = "להקריא את התוצאה"
            isChecked = settings.readBack
            setOnCheckedChangeListener { _, c -> settings.readBack = c }
        }.also { col.addView(it) }
        button("1. הפעלת המקלדת (פעם אחת)") { startActivity(Intent(SysSettings.ACTION_INPUT_METHOD_SETTINGS)) }
        button("2. החלפת מקלדת (הקולית / הרגילה)") { (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() }
        text(16f).apply { text = "\nוואטסאפ" }
        button("3. הפעלת התמלול בוואטסאפ (נגישות → " + getString(org.atypicalspeech.voice.R.string.a11y_name) + ")") { startActivity(Intent(SysSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
        CheckBox(this).apply {
            text = "לשלוח תמלול אחרי כל הודעה קולית שלה"
            isChecked = settings.waSend
            setOnCheckedChangeListener { _, c -> settings.waSend = c }
        }.also { col.addView(it) }
        CheckBox(this).apply {
            text = "לשלוח ברקע כתגובה להודעה (מכשיר מקושר בטלפון)"
            isChecked = settings.waBridge
            setOnCheckedChangeListener { _, c -> settings.waBridge = c }
        }.also { col.addView(it) }
        CheckBox(this).apply {
            text = "להקריא לה את התמלול שנשלח"
            isChecked = settings.waSpeakSent
            setOnCheckedChangeListener { _, c -> settings.waSpeakSent = c }
        }.also { col.addView(it) }
        CheckBox(this).apply {
            text = "כפתור 🔊 בצ'אט שמקריא הודעות"
            isChecked = settings.waReadButton
            setOnCheckedChangeListener { _, c -> settings.waReadButton = c }
        }.also { col.addView(it) }
        // Linking the on-phone bridge to her WhatsApp (a code, since a QR can't be scanned on the same phone).
        val linkStatus = text(15f)
        fun refreshLink() = launch {
            val r = withContext(Dispatchers.IO) { org.atypicalspeech.voice.whatsapp.Bridge.call("GET", "/health") }
            val j = runCatching { JSONObject(r.body) }.getOrNull()
            linkStatus.text = when {
                j == null -> "קישור לוואטסאפ: לא פועל (${r.code})"
                j.optBoolean("linked") -> "קישור לוואטסאפ: מקושר ✓"
                else -> "קישור לוואטסאפ: לא מקושר"
            }
        }
        refreshLink()
        text(14f).apply { text = "מספר הטלפון שלה (בינלאומי, למשל 9725XXXXXXXX):" }
        val phoneBox = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_PHONE }.also { col.addView(it) }
        val codeView = text(34f).apply { gravity = Gravity.CENTER }
        button("קבלת קוד קישור") {
            // WhatsApp needs the international form without "+": 052-1234567 / +972 52… → 972521234567.
            var phone = phoneBox.text.toString().filter { it.isDigit() }
            if (phone.startsWith("00")) phone = phone.drop(2)
            if (phone.startsWith("0")) phone = "972" + phone.drop(1)
            if (phone.length < 9) { Toast.makeText(this, "מספר לא תקין", Toast.LENGTH_SHORT).show(); return@button }
            codeView.text = "…"
            launch {
                val r = withContext(Dispatchers.IO) { org.atypicalspeech.voice.whatsapp.Bridge.call("POST", "/admin/pair-code?phone=$phone") }
                val code = runCatching { JSONObject(r.body).getString("code") }.getOrNull()
                codeView.text = if (code != null) "$code\n(עבור +$phone)\n\nבוואטסאפ: ⋮ ← מכשירים מקושרים ← קישור מכשיר ← \"קישור עם מספר טלפון\", ולהקליד את הקוד"
                else "שגיאה: ${r.body}"
                codeView.textSize = if (code != null) 22f else 14f
            }
        }
        button("רענון מצב") { refreshLink() }
        button("ניתוק מוואטסאפ") {
            launch { withContext(Dispatchers.IO) { org.atypicalspeech.voice.whatsapp.Bridge.call("POST", "/admin/logout") }; refreshLink() }
        }
        text(14f).apply { text = "צ'אטים בלי תמלול (שם הצ'אט כמו בוואטסאפ, שורה לכל צ'אט):" }
        val block = EditText(this).apply {
            setText(settings.waBlocklist.sorted().joinToString("\n"))
            minLines = 2
        }.also { col.addView(it) }
        CheckBox(this).apply {
            text = "מקלדת לפי אפליקציה (הקולית ביוטיוב/חיפוש/מפות, הרגילה בשאר)"
            isChecked = settings.keyboardPerApp
            setOnCheckedChangeListener { _, c -> settings.keyboardPerApp = c }
        }.also { col.addView(it) }
        CheckBox(this).apply {
            text = "בחיפוש: לחפש מיד (בלי ✓)"
            isChecked = settings.autoSearch
            setOnCheckedChangeListener { _, c -> settings.autoSearch = c }
        }.also { col.addView(it) }
        text(14f).apply { text = "קוד להגדרות (לחיצה של 3 שניות על הפס העליון במסך הראשי):" }
        val pinBox = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(settings.pin)
        }.also { col.addView(it) }
        button("שמירת הקוד") {
            val v = pinBox.text.toString().trim()
            if (v.length >= 4) { settings.pin = v; Toast.makeText(this, "נשמר", Toast.LENGTH_SHORT).show() }
            else Toast.makeText(this, "לפחות 4 ספרות", Toast.LENGTH_SHORT).show()
        }
        button("שמירת הרשימה") {
            settings.waBlocklist = block.text.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            Toast.makeText(this, "נשמר", Toast.LENGTH_SHORT).show()
        }
        setContentView(ScrollView(this).apply { addView(col) })

        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        loadModel(reload = false)
        org.atypicalspeech.voice.whatsapp.VoiceNoteWatcher.start(this)  // WhatsApp voice-note watcher
    }

    private fun loadModel(reload: Boolean) {
        status.text = "טוען מודל… (${Engines.modelDir()})"
        mic.isEnabled = false
        launch {
            val e = withContext(Dispatchers.Default) { if (reload) Engines.reload() else Engines.get() }
            status.text = if (e != null) "מודל: ${e.description}, נטען ב-${e.loadMs} ms"
            else "אין מודל: ${Engines.lastError}\nadb push <model dir>/. ${Engines.modelDir()}"
            status.setTextColor(if (e != null) Color.DKGRAY else Color.RED)
            mic.isEnabled = true
            // adb shell am start -n org.atypicalspeech.voice/.ui.MainActivity --ez bench true
            if (e != null && intent.getBooleanExtra("bench", false)) { intent.removeExtra("bench"); runBenchmark() }
            // adb shell am start -n org.atypicalspeech.voice/.ui.MainActivity --es speak_test "<text>"  (speaks it twice: network, then cache)
            intent.getStringExtra("speak_test")?.let { t ->
                intent.removeExtra("speak_test")
                result.text = t
                speaker.speak(t)
                kotlinx.coroutines.delay(9000)
                speaker.speak(t)
            }
        }
    }

    private fun onMic() {
        recorder?.let { it.stop(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return
        }
        if (Engines.loaded == null) { loadModel(reload = false); return }
        val rec = Recorder(silenceMs = settings.silenceMs).also { recorder = it }
        mic.setBackgroundColor(Color.rgb(255, 120, 120))
        result.text = "מקשיבה…"
        launch {
            val samples = withContext(Dispatchers.Default) { rec.record { level.setRms(it) } }
            recorder = null
            level.reset()
            mic.setBackgroundColor(Color.LTGRAY)
            if (samples.isEmpty()) { result.text = "(לא נשמע דיבור)"; return@launch }
            result.text = "…"
            val t0 = System.currentTimeMillis()
            val r = withContext(Dispatchers.Default) { Engines.get()!!.transcribe(samples) }
            val wall = System.currentTimeMillis() - t0
            result.text = r.text.ifEmpty { "(ריק)" } + "\n\n" +
                "%.1f s audio · %d ms compute · RTF %.2f".format(r.audioSec, r.computeMs, r.computeMs / 1000f / r.audioSec)
            if (settings.readBack) speaker.speak(r.text)
            if (settings.saveRecordings) withContext(Dispatchers.IO) { RecordingStore(this@MainActivity).save(samples, r, "test") }
            status.text = status.text.toString().lineSequence().first() + "\nlast: ${wall} ms after stop"
        }
    }

    /**
     * files/bench/voice_eval.json ([{audio, ref, wav}]) + the WAVs in files/bench/wav/, pushed with adb
     * (see README). Writes files/bench/result.json; score it on the laptop with tools/score_phone_bench.py.
     */
    private fun runBenchmark() {
        val dir = File(getExternalFilesDir(null), "bench")
        val index = File(dir, "voice_eval.json")
        if (!index.exists()) { result.text = "חסר $index"; return }
        mic.isEnabled = false
        launch {
            val summary = withContext(Dispatchers.Default) {
                val engine = Engines.get() ?: return@withContext "no model"
                val clips = JSONArray(index.readText())
                val rows = JSONArray()
                val ms = ArrayList<Long>()
                var audio = 0f
                engine.transcribe(Wav.read(File(dir, "wav/" + clips.getJSONObject(0).getString("wav"))).first) // warm-up
                for (i in 0 until clips.length()) {
                    val c = clips.getJSONObject(i)
                    val (x, sr) = Wav.read(File(dir, "wav/" + c.getString("wav")))
                    val r = engine.transcribe(x, sr)
                    ms.add(r.computeMs)
                    audio += r.audioSec
                    rows.put(JSONObject().put("audio", c.getString("audio")).put("hyp", r.text)
                        .put("ms", r.computeMs).put("dur", r.audioSec.toDouble()))
                    withContext(Dispatchers.Main) { result.text = "${i + 1}/${clips.length()}" }
                }
                ms.sort()
                val total = ms.sum()
                val res = JSONObject().put("engine", engine.description).put("load_ms", engine.loadMs)
                    .put("rtf", total / 1000.0 / audio).put("rows", rows)
                File(dir, "result.json").writeText(res.toString(1))
                "%d clips, %.0f s audio\nRTF %.3f · median %d ms · p95 %d ms · load %d ms\n(${engine.description})".format(
                    ms.size, audio, total / 1000.0 / audio, ms[ms.size / 2], ms[(ms.size * 95) / 100], engine.loadMs)
            }
            result.text = summary
            mic.isEnabled = true
        }
    }

    override fun onDestroy() {
        speaker.shutdown()
        cancel()
        super.onDestroy()
    }
}
