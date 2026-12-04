package com.ksjd.testem

import com.ksjd.testem.hub.HubClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's clock 2 minutes fast: emHUB's Date header sets it right, one odd answer doesn't. */
class HubClockTest {
    @Test
    fun learnsTheDifferenceFromTheMedianOfAnswers() {
        val server = java.time.ZonedDateTime.of(2026, 12, 4, 7, 0, 0, 0, java.time.ZoneOffset.UTC)
        val header = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(server)
        val phone = server.toInstant().toEpochMilli() + 120_000L
        repeat(3) { HubClock.learn(header, phone - 100, phone + 100) }
        assertEquals(-119_500L, HubClock.offsetMs)
        // One answer a minute off moves nothing; a slow call (over 10 s) isn't counted.
        HubClock.learn(header, phone - 60_000L, phone - 60_000L)
        HubClock.learn(header, phone, phone + 20_000L)
        assertEquals(-119_500L, HubClock.offsetMs)
        // Without a stopwatch reading the age is by the corrected clock.
        assertTrue(kotlin.math.abs(HubClock.ageMs(HubClock.now() - 5_000L, null, null) - 5_000L) < 50L)
    }
}
