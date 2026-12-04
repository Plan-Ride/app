package com.ksjd.testem

import com.ksjd.testem.hub.HubClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's clock 2 minutes fast: emHUB, GPS or a nearby phone sets it right, and the stopwatch keeps it right. */
class HubClockTest {
    private var watch = 1_000_000L
    private fun near(expected: Long, actual: Long, ms: Long = 100L) = assertTrue("$expected vs $actual", kotlin.math.abs(expected - actual) < ms)

    @Test
    fun keepsEmHubsTimeOnTheStopwatch() {
        HubClock.reset()
        HubClock.elapsed = { watch }
        val wrongBy = 120_000L
        val right = { System.currentTimeMillis() - wrongBy }
        // Three answers: the time is emHUB's (to the half second of the header), not the phone's.
        repeat(3) {
            val server = right()
            HubClock.learn(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.Instant.ofEpochMilli(server - server % 1000).atZone(java.time.ZoneOffset.UTC)), watch - 100, watch + 100)
        }
        near(right(), HubClock.now(), 1_000L)
        assertEquals(HubClock.HUB, HubClock.source)
        // An answer that took over 10 s isn't counted; a GPS or a nearby phone can't replace emHUB's time.
        HubClock.learn("Fri, 04 Dec 2026 07:00:00 GMT", watch, watch + 20_000L)
        HubClock.gps(right() + 600_000L, watch * 1_000_000L)
        HubClock.peer("PRT1 ${right() + 600_000L}".toByteArray(), watch, watch)
        near(right(), HubClock.now(), 1_000L)
        // 10 minutes on by the stopwatch: 10 minutes on, whatever the phone's clock does meanwhile.
        val before = HubClock.now()
        watch += 600_000L
        assertEquals(before + 600_000L, HubClock.now())
        // It tells nearby phones (first-hand).
        assertTrue(HubClock.forPeers()!!.decodeToString().startsWith("PRT1 "))
    }

    @Test
    fun withoutData_gpsThenANearbyPhone() {
        HubClock.reset()
        HubClock.elapsed = { watch }
        // Nothing known: a nearby phone's time counts, but isn't passed on (second-hand).
        val right = System.currentTimeMillis() - 90_000L
        HubClock.peer("PRT1 $right".toByteArray(), watch - 50, watch + 50)
        assertEquals(HubClock.PEER, HubClock.source)
        near(right, HubClock.now())
        assertNull(HubClock.forPeers())
        // A packet emHUB signed 40 min later than what that phone says: its time is refused.
        HubClock.reset()
        HubClock.peer("PRT1 $right".toByteArray(), watch, watch, notBefore = right + 40 * 60_000L)
        assertEquals(HubClock.NONE, HubClock.source)
        // GPS beats a nearby phone, and is passed on.
        HubClock.peer("PRT1 ${right + 300_000L}".toByteArray(), watch, watch)
        HubClock.gps(right, watch * 1_000_000L)
        assertEquals(HubClock.GPS, HubClock.source)
        near(right, HubClock.now())
        assertTrue(HubClock.forPeers() != null)
        // A kept report from an unknown start of the phone: its age by the corrected clock.
        near(5_000L, HubClock.ageMs(HubClock.now() - 5_000L, watch - 5_000L, null))
    }
}
