package com.ksjd.testem

import com.ksjd.testem.live.RoutePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutePositionTest {
    // Four stops going north, ~1.1 km apart (0.01° latitude), in Zvolen.
    private val coords = listOf(48.570 to 19.125, 48.580 to 19.125, 48.590 to 19.125, 48.600 to 19.125)
    private val t0 = 1_800_000_000_000L
    private val sched = listOf(0L, 3L, 6L, 9L).map { t0 + it * 60_000L }

    @Test
    fun pointBetweenStops_givesFractionalIndex() {
        val (index, meters) = RoutePosition.snap(48.5825, 19.1252, coords, RoutePosition.BUS_GPS_MAX_M)!!
        assertEquals(1.25f, index, 0.03f)
        assertTrue(meters < 30)
    }

    @Test
    fun pointFarFromRoute_isRejected() {
        // The feed sometimes pairs a position with the wrong trip: 16.9 km away in testing.
        assertNull(RoutePosition.snap(48.73, 19.15, coords, RoutePosition.BUS_GPS_MAX_M))
        // A rider walking 150 m beside the road is not on the bus.
        assertNull(RoutePosition.snap(48.5825, 19.1272, coords, RoutePosition.RIDER_GPS_MAX_M))
    }

    @Test
    fun missingStopCoordinates_areSkipped() {
        val gaps = listOf(coords[0], null, coords[2], coords[3])
        val (index, _) = RoutePosition.snap(48.595, 19.125, gaps, RoutePosition.BUS_GPS_MAX_M)!!
        assertEquals(2.5f, index, 0.03f)
    }

    @Test
    fun routeComingBack_prefersTheExpectedDirection() {
        // Out and back along the same street: stop 1 and stop 3 are the same place.
        val loop = listOf(48.570 to 19.125, 48.580 to 19.125, 48.590 to 19.125, 48.580 to 19.125, 48.570 to 19.125)
        val out = RoutePosition.snap(48.575, 19.125, loop, 300.0, expectedIndex = 0.4f)!!.first
        val back = RoutePosition.snap(48.575, 19.125, loop, 300.0, expectedIndex = 3.6f)!!.first
        assertEquals(0.5f, out, 0.05f)
        assertEquals(3.5f, back, 0.05f)
    }

    @Test
    fun longHopAllowsBendingRoad() {
        // 11 km between two intercity stops; the road runs 500 m beside the straight line.
        val hop = listOf(48.70 to 19.12, 48.60 to 19.12)
        assertEquals(0.5f, RoutePosition.snap(48.65, 19.1268, hop, RoutePosition.RIDER_GPS_MAX_M)!!.first, 0.05f)
        // A short town hop (1 km) keeps the tight limit.
        assertEquals(null, RoutePosition.snap(48.655, 19.1268, listOf(48.65 to 19.12, 48.66 to 19.12), RoutePosition.RIDER_GPS_MAX_M))
    }

    @Test
    fun delayFromPosition() {
        // Halfway between stop 1 (t0+3 min) and 2 (t0+6 min) = t0+4:30; seen at t0+6 min -> 90 s late.
        assertEquals(90, RoutePosition.delayAt(1.5f, sched, t0 + 6 * 60_000L))
        // Timetable times are departures: at stop 2 a minute before its time the bus waits, on time.
        assertEquals(0, RoutePosition.delayAt(2f, sched, t0 + 5 * 60_000L))
        // Halfway to stop 2 at t0+2 min: it left stop 1 (t0+3) a minute early.
        assertEquals(-60, RoutePosition.delayAt(1.5f, sched, t0 + 2 * 60_000L))
        // Still at the first stop early: waiting, not early.
        assertEquals(0, RoutePosition.delayAt(0.05f, sched, t0 - 60_000L))
    }

    @Test
    fun longHop_beyondItsEnd_isOffTheRoute() {
        // EM-0063: a 15 km hop allows 1.5 km beside it, not 1.5 km past its last stop.
        val hop = listOf(48.50 to 19.12, 48.635 to 19.12)
        assertNull(RoutePosition.snap(48.648, 19.12, hop, RoutePosition.RIDER_GPS_MAX_M))
        assertEquals(1f, RoutePosition.snap(48.6355, 19.12, hop, RoutePosition.RIDER_GPS_MAX_M)!!.first, 0.01f)
    }

    @Test
    fun earlyBusStandingBetweenStops_staysEarly() {
        // EM-0130: stops at 0, 120 and 240 s; the bus left stop 1 early and stands 70 % of the way to stop 2, 60 s before
        // stop 1's time: 144 s early there. Against stop 1's time (a bus waiting at a stop) it read only 60 s early.
        val times = listOf(0L, 120_000L, 240_000L)
        assertEquals(-144, RoutePosition.delayBetween(1.7f, times, 60_000L))
        assertEquals(-60, RoutePosition.delayAt(1.7f, times, 60_000L))
        // Late between stops: both say the same.
        assertEquals(36, RoutePosition.delayBetween(1.7f, times, 240_000L))
    }

    @Test
    fun busWaitingAtAStop_isMeasuredAgainstItsArrival() {
        // EM-0148: 60101 leaves Zvolen, nákl.st. at 06:50 (0 s), reaches Kozáčeka Centrum at 06:53 (180 s) and leaves 07:00 (600 s).
        val dep = listOf(0L, 600_000L)
        val arr = listOf(0L, 180_000L)
        // Half way at 06:51:30: on time (against 07:00 it was 3.5 min early, the hub showed -5 min).
        assertEquals(0, RoutePosition.delayBetween(0.5f, dep, 90_000L, arr))
        assertEquals(-210, RoutePosition.delayBetween(0.5f, dep, 90_000L))
        // Standing at Kozáčeka at 06:55, waiting for 07:00: on time.
        assertEquals(0, RoutePosition.delayAt(1f, dep, 300_000L, arr))
        // An arrival later than the departure (bad data) is ignored.
        assertEquals(-210, RoutePosition.delayBetween(0.5f, dep, 90_000L, listOf(0L, 700_000L)))
    }

    @Test
    fun roadTrace_keepsABendingStreetOnTheRoute() {
        // EM-0126: two stops 1.1 km apart on one street, the road bowing 200 m to the side: off the straight line, on the trace.
        val hop = listOf(48.73 to 19.14, 48.74 to 19.14)
        val road = listOf(listOf(48.7325 to 19.1427, 48.735 to 19.1427, 48.7375 to 19.1427))
        assertNull(RoutePosition.snap(48.735, 19.1427, hop, RoutePosition.RIDER_GPS_MAX_M))
        val (index, meters) = RoutePosition.snap(48.735, 19.1427, hop, RoutePosition.RIDER_GPS_MAX_M, roads = road)!!
        assertEquals(0.5f, index, 0.03f)
        assertEquals(0.0, meters, 1.0)
    }

    @Test
    fun em0150_aBusWaitingPastTheStopsPointIsAtThatStop() {
        // Kozáčeka leaves 07:00 (300 s), Rákoš 07:02; the bus waits 17 % of the hop on, at 06:54.
        val dep = listOf(0L, 300_000L, 420_000L)
        // By the index alone it had left 6 minutes early.
        assertTrue(RoutePosition.delayAt(1.17f, dep, 240_000L) < -50)
        // In the stop's area where the timetable has it wait (arrives 06:53): on time while it waits, late once 07:00 has gone.
        val arr = listOf(0L, 180_000L, 420_000L)
        assertEquals(240_000L, RoutePosition.referenceAtStop(1, dep, 240_000L, arr))
        assertEquals(300_000L, RoutePosition.referenceAtStop(1, dep, 330_000L, arr))
        // EM-0151: no wait in the timetable (Tesco): there before its time is early.
        assertEquals(300_000L, RoutePosition.referenceAtStop(1, dep, 240_000L))
        assertEquals(-60, ((240_000L - RoutePosition.referenceAtStop(1, dep, 240_000L)) / 1000L).toInt())
    }
}
