package org.atypicalspeech.voice.core

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The small game around talking: a ⭐ each time someone says "I understood" (👍), a daily goal, a streak of days, and a
 * new sticker every [PER_STICKER] stars. Only rewards, never penalties.
 */
class Game(context: Context) {
    companion object {
        const val GOAL = 3
        const val PER_STICKER = 5
        val STICKERS = listOf("🐶", "🦄", "🌈", "🍦", "🎈", "🦋", "🐬", "🌻", "🍓", "🐼", "🚀", "🎵", "👑", "💎", "🐢",
            "🍕", "🎀", "🐱", "🌟", "🏆", "🐝", "🍩", "🎨", "🐙", "🦊", "🍉", "🎠", "⚽", "🐧", "🌙")
        private fun day(offset: Int = 0): String = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            .format(Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, offset) }.time)
    }

    class Reward(val goalReached: Boolean, val sticker: String?)

    private val p = context.getSharedPreferences("game", Context.MODE_PRIVATE)

    val total: Int get() = p.getInt("total", 0)
    val today: Int get() = if (p.getString("today_day", "") == day()) p.getInt("today", 0) else 0
    /** Days in a row with at least one ⭐ (still counts until the end of today). */
    val streak: Int get() = p.getString("last_day", "").let { if (it == day() || it == day(-1)) p.getInt("streak", 0) else 0 }
    val stickers: List<String> get() = STICKERS.take(minOf(total / PER_STICKER, STICKERS.size))

    fun addStar(): Reward {
        val d = day()
        val before = today
        val last = p.getString("last_day", "")
        val streak = when (last) { d -> p.getInt("streak", 0); day(-1) -> p.getInt("streak", 0) + 1; else -> 1 }
        val total = total + 1
        p.edit().putInt("total", total).putString("today_day", d).putInt("today", before + 1)
            .putString("last_day", d).putInt("streak", streak).putLong("last_star", Date().time).apply()
        val sticker = if (total % PER_STICKER == 0) STICKERS.getOrNull(total / PER_STICKER - 1) else null
        return Reward(goalReached = before + 1 == GOAL, sticker = sticker)
    }
}
