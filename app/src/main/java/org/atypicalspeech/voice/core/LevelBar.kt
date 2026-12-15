package org.atypicalspeech.voice.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.log10

/** Microphone level meter: a bar that grows with loudness (log scale), green while she speaks. */
class LevelBar(context: Context) : View(context) {
    private var level = 0f
    private val bg = Paint().apply { color = Color.rgb(220, 220, 225) }
    private val fg = Paint().apply { color = Color.rgb(60, 180, 90) }

    /** [rms] in 0..1 (from Recorder.onLevel); safe to call from any thread. */
    fun setRms(rms: Float) {
        // -60 dB .. -10 dB -> 0..1
        val db = 20 * log10(rms.coerceAtLeast(1e-4f))
        level = ((db + 60f) / 50f).coerceIn(0f, 1f)
        postInvalidate()
    }

    fun reset() = setRms(0f)

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        val w = width * level
        val start = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - w else 0f
        canvas.drawRect(start, 0f, start + w, height.toFloat(), fg)
    }
}
