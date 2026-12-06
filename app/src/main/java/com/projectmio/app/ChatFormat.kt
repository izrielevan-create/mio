package com.projectmio.app

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** v0.7.3 SMS / Work mode transcript helpers. Pure; unit-tested. */
object ChatFormat {
    /** Show at most this many exchanges at once; "Show earlier" adds another page. */
    const val PAGE = 150
    /** A time label goes under her reply when this long has passed since the last label. */
    const val GAP_MS = 10 * 60_000L

    fun dayKey(t: Long, tz: TimeZone = TimeZone.getDefault()): Int {
        val c = Calendar.getInstance(tz); c.timeInMillis = t
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    }
    /** "Today", "Yesterday", or e.g. "Mon, Nov 30". */
    fun dayLabel(t: Long, now: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val d = dayKey(t, tz); val today = dayKey(now, tz); val yest = dayKey(now - 86_400_000L, tz)
        return when (d) {
            today -> "Today"
            yest -> "Yesterday"
            else -> SimpleDateFormat("EEE, MMM d", Locale.US).apply { timeZone = tz }.format(t)
        }
    }
    fun timeLabel(t: Long, tz: TimeZone = TimeZone.getDefault()): String = SimpleDateFormat("h:mm a", Locale.US).apply { timeZone = tz }.format(t)

    sealed class Row {
        data class Day(val label: String) : Row()
        data class Msg(val e: Exchange, val showTime: Boolean) : Row()
        data class Earlier(val hidden: Int) : Row()
    }
    /** Rows for the last [shown] exchanges: day separators, messages, and a time label after quiet gaps. */
    fun rows(all: List<Exchange>, shown: Int, now: Long, tz: TimeZone = TimeZone.getDefault()): List<Row> {
        val from = (all.size - shown).coerceAtLeast(0)
        val out = ArrayList<Row>()
        if (from > 0) out += Row.Earlier(from)
        var lastDay = -1; var lastTime = Long.MIN_VALUE / 2
        for (e in all.subList(from, all.size)) {
            val t = if (e.at > 0) e.at else now
            val d = dayKey(t, tz)
            if (d != lastDay) { out += Row.Day(dayLabel(t, now, tz)); lastDay = d; lastTime = Long.MIN_VALUE / 2 }
            val show = t - lastTime >= GAP_MS
            if (show) lastTime = t
            out += Row.Msg(e, show)
        }
        return out
    }
}
