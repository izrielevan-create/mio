package com.projectmio.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * v0.9.2 local retention counters (no analytics service, nothing leaves the phone). The go/kill gates for the companion app are D7 >= 11% / < 6%
 * across players; this is the per-phone half: did THIS install come back on day 1 and day 7. Days are local calendar days.
 * A tester can read the one-line summary in Settings and send it to us by hand if they want to.
 */
data class RetentionState(
    /** epoch day of the first open on this install, -1 = never opened */
    val firstDay: Long = -1,
    /** epoch days the app was opened (capped to the newest [Retention.MAX_DAYS]) */
    val days: List<Long> = emptyList(),
    val opens: Int = 0,
    /** opens separated by at least [Retention.SESSION_GAP_MS] */
    val sessions: Int = 0,
    val lastOpenAt: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("first", firstDay).put("days", JSONArray(days)).put("opens", opens).put("sessions", sessions).put("last", lastOpenAt)
    companion object {
        fun from(o: JSONObject) = RetentionState(o.optLong("first", -1), o.optJSONArray("days")?.let { a -> (0 until a.length()).map { a.getLong(it) } }.orEmpty(),
            o.optInt("opens"), o.optInt("sessions"), o.optLong("last"))
    }
}

object Retention {
    const val SESSION_GAP_MS = 30 * 60_000L
    const val MAX_DAYS = 120

    fun epochDay(at: Long, zone: ZoneId): Long = Instant.ofEpochMilli(at).atZone(zone).toLocalDate().toEpochDay()

    /** One app open. Pure; unit-tested. */
    fun record(s: RetentionState, now: Long, zone: ZoneId = ZoneId.systemDefault()): RetentionState {
        val today = epochDay(now, zone)
        val newSession = s.lastOpenAt == 0L || now - s.lastOpenAt >= SESSION_GAP_MS
        return s.copy(
            firstDay = if (s.firstDay < 0) today else s.firstDay,
            days = (if (today in s.days) s.days else (s.days + today).sorted()).takeLast(MAX_DAYS),
            opens = s.opens + 1, sessions = s.sessions + if (newSession) 1 else 0, lastOpenAt = now,
        )
    }

    enum class Status { RETURNED, TODAY, PENDING, MISSED, UNKNOWN }
    data class DayN(val n: Int, val status: Status, val daysLeft: Int = 0)

    /** Did he open the app exactly [n] days after the first open? */
    fun dayN(s: RetentionState, n: Int, now: Long, zone: ZoneId = ZoneId.systemDefault()): DayN {
        if (s.firstDay < 0) return DayN(n, Status.UNKNOWN)
        val target = s.firstDay + n; val today = epochDay(now, zone)
        return when {
            target in s.days -> DayN(n, Status.RETURNED)
            today < target -> DayN(n, Status.PENDING, (target - today).toInt())
            today == target -> DayN(n, Status.TODAY)
            else -> DayN(n, Status.MISSED)
        }
    }

    private fun label(d: DayN) = when (d.status) {
        Status.RETURNED -> "came back ✓"; Status.TODAY -> "today (open the app to count it)"; Status.PENDING -> "in ${d.daysLeft} day${if (d.daysLeft == 1) "" else "s"}"
        Status.MISSED -> "missed"; Status.UNKNOWN -> "not started"
    }

    /** Short row text for Settings. Pure; unit-tested. */
    fun summary(s: RetentionState, now: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        if (s.firstDay < 0) "No opens recorded yet"
        else "Day 1: ${label(dayN(s, 1, now, zone))} · Day 7: ${label(dayN(s, 7, now, zone))}"

    /** The copy-and-send version: counts only, no content. Pure; unit-tested. */
    fun detail(s: RetentionState, now: Long, zone: ZoneId = ZoneId.systemDefault(), install: String = ""): String {
        if (s.firstDay < 0) return "No opens recorded yet."
        val today = epochDay(now, zone); val age = (today - s.firstDay).toInt()
        val last = ((today - (s.days.lastOrNull() ?: today))).toInt()
        return buildString {
            append("Retention (this phone only, nothing is sent anywhere)\n")
            append("First opened: ${LocalDate.ofEpochDay(s.firstDay)} (day $age)\n")
            append("Day 1: ${label(dayN(s, 1, now, zone))}\nDay 7: ${label(dayN(s, 7, now, zone))}\n")
            append("Active days: ${s.days.size} · Opens: ${s.opens} · Sessions: ${s.sessions}\n")
            append("Last opened: ${if (last == 0) "today" else "$last day${if (last == 1) "" else "s"} ago"}")
            if (install.isNotBlank()) append("\nInstall: ${install.take(8)}")
        }
    }
}

/** One small JSON file on the phone, like bond_journal.json. */
class RetentionStore(private val file: File, private val clock: () -> Long = { System.currentTimeMillis() }, private val zone: ZoneId = ZoneId.systemDefault()) {
    companion object {
        @Volatile private var shared: RetentionStore? = null
        fun get(filesDir: File): RetentionStore = shared ?: synchronized(this) { shared ?: RetentionStore(File(filesDir, "retention.json")).also { shared = it } }
    }
    @Volatile private var st: RetentionState = load()
    fun state(): RetentionState = st

    @Synchronized fun recordOpen(): RetentionState { st = Retention.record(st, clock(), zone); save(); return st }
    fun summary() = Retention.summary(st, clock(), zone)
    fun detail(install: String = "") = Retention.detail(st, clock(), zone, install)

    private fun load(): RetentionState = try { if (file.isFile) RetentionState.from(JSONObject(file.readText())) else RetentionState() } catch (_: Exception) { RetentionState() }
    private fun save() { try { file.writeText(st.toJson().toString()) } catch (_: Exception) { /* a counter must never crash the app */ } }
}
