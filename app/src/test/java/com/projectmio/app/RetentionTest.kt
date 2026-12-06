package com.projectmio.app

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime

class RetentionTest {
    private val zone = ZoneId.of("America/New_York")
    private fun at(day: Int, hour: Int = 20, min: Int = 0) = ZonedDateTime.of(2026, 12, day, hour, min, 0, 0, zone).toInstant().toEpochMilli()

    @Test fun firstOpenStartsTheClockAndSameDayOpensDontCountAsReturns() {
        var s = Retention.record(RetentionState(), at(1, 9), zone)
        s = Retention.record(s, at(1, 21), zone)
        assertEquals(Retention.epochDay(at(1), zone), s.firstDay)
        assertEquals(1, s.days.size); assertEquals(2, s.opens); assertEquals(2, s.sessions) // 12h apart = two sessions, one active day
        assertEquals(Retention.Status.PENDING, Retention.dayN(s, 1, at(1, 22), zone).status)
    }

    @Test fun dayOneAndDaySevenAreExactCalendarDaysInLocalTime() {
        var s = Retention.record(RetentionState(), at(1, 23, 50), zone)       // 11:50 PM day 0
        s = Retention.record(s, at(2, 0, 10), zone)                           // 12:10 AM next calendar day = day 1
        assertEquals(Retention.Status.RETURNED, Retention.dayN(s, 1, at(2, 1), zone).status)
        assertEquals(Retention.Status.PENDING, Retention.dayN(s, 7, at(2, 1), zone).status)
        assertEquals(6, Retention.dayN(s, 7, at(2, 1), zone).daysLeft)
        assertEquals(Retention.Status.TODAY, Retention.dayN(s, 7, at(8, 12), zone).status)
        assertEquals("a day-6 open is not a day-7 return", Retention.Status.MISSED, Retention.dayN(Retention.record(s, at(7), zone), 7, at(9), zone).status)
        val back = Retention.record(s, at(8, 7), zone)
        assertEquals(Retention.Status.RETURNED, Retention.dayN(back, 7, at(9), zone).status)
        assertEquals(3, back.days.size)
    }

    @Test fun missedDayOneStaysMissedEvenIfHeComesBackLater() {
        var s = Retention.record(RetentionState(), at(1), zone)
        s = Retention.record(s, at(3), zone)
        assertEquals(Retention.Status.MISSED, Retention.dayN(s, 1, at(3), zone).status)
        assertEquals(Retention.Status.UNKNOWN, Retention.dayN(RetentionState(), 1, at(3), zone).status)
    }

    @Test fun sessionsNeedAThirtyMinuteGapAndDaysAreCapped() {
        var s = Retention.record(RetentionState(), at(1, 10, 0), zone)
        s = Retention.record(s, at(1, 10, 20), zone); assertEquals(1, s.sessions)
        s = Retention.record(s, at(1, 11, 0), zone); assertEquals(2, s.sessions)
        var big = RetentionState(); val base = at(1)
        for (d in 0 until 200) big = Retention.record(big, base + d * 86_400_000L, zone)
        assertEquals(Retention.MAX_DAYS, big.days.size)
        assertEquals("first open is never forgotten by the cap", Retention.epochDay(base, zone), big.firstDay)
    }

    @Test fun summaryAndDetailAreCountsOnly() {
        var s = Retention.record(RetentionState(), at(1), zone); s = Retention.record(s, at(2), zone)
        val sum = Retention.summary(s, at(3), zone)
        assertEquals("Day 1: came back ✓ · Day 7: in 5 days", sum)
        val d = Retention.detail(s, at(3), zone, "abcdef12-3456-7890-abcd-ef1234567890")
        assertTrue(d, d.contains("Active days: 2") && d.contains("Last opened: 1 day ago") && d.contains("Install: abcdef12") && !d.contains("3456-7890"))
        assertEquals("No opens recorded yet", Retention.summary(RetentionState(), at(3), zone))
    }

    @Test fun storePersistsAcrossRestartsAndSurvivesACorruptFile() {
        val f = File(Files.createTempDirectory("mio-ret").toFile(), "retention.json")
        var now = at(1)
        val a = RetentionStore(f, { now }, zone); a.recordOpen(); now = at(2); a.recordOpen()
        val b = RetentionStore(f, { now }, zone)
        assertEquals(a.state(), b.state()); assertEquals(2, b.state().days.size)
        f.writeText("{not json"); assertEquals(RetentionState(), RetentionStore(f, { now }, zone).state())
        assertEquals("a bad file just restarts the counters", 1, RetentionStore(f, { now }, zone).also { it.recordOpen() }.state().opens)
    }
}
