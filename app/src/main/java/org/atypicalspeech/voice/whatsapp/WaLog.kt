package org.atypicalspeech.voice.whatsapp

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** files/whatsapp/log.jsonl, shared by the watcher and the accessibility service. Never throws. */
object WaLog {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var file: File? = null

    fun init(context: Context) {
        if (file == null) file = File(context.getExternalFilesDir(null), "whatsapp/log.jsonl")
    }

    fun write(row: JSONObject) {
        row.put("time", System.currentTimeMillis())
        Log.i("AtypicalVoice", "wa: $row")
        val f = file ?: return
        // External storage can be briefly unavailable right after the process starts (seen on her phone): retry.
        scope.launch {
            for (attempt in 0 until 10) {
                try {
                    synchronized(this@WaLog) { f.parentFile?.mkdirs(); f.appendText(row.toString() + "\n") }
                    return@launch
                } catch (e: Exception) {
                    if (attempt == 9) Log.w("AtypicalVoice", "wa log write failed: $e") else delay(1000)
                }
            }
        }
    }

    fun event(name: String, vararg kv: Pair<String, Any?>) =
        write(JSONObject().put("event", name).apply { kv.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } })
}
