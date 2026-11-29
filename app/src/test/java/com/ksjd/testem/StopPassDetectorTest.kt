package com.ksjd.testem

import com.ksjd.testem.live.CatchEstimate
import com.ksjd.testem.live.StopPass
import com.ksjd.testem.live.StopPassDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StopPassDetectorTest {
    @Test
    fun passingWithoutStopping_interpolatesTheMoment() {
        val d = StopPassDetector()
        assertNull(d.onFix(0.8f, moving = true, atMs = 0))
        assertEquals(StopPass(1, 5_000L, stopped = false), d.onFix(1.2f, moving = true, atMs = 10_000))
    }

    @Test
    fun stoppedPastTheStop_leavesWhenItMovesAgain() {
        val d = StopPassDetector()
        d.onFix(0.9f, true, 0)
        assertNull(d.onFix(1.01f, false, 10_000))
        assertNull(d.onFix(1.01f, false, 40_000))
        assertEquals(StopPass(1, 45_000L, stopped = true), d.onFix(1.2f, true, 50_000))
    }

    @Test
    fun noFixForMinutes_thenFarOn_reportsNothingForThatStretch() {
        // R 842: stood at Žiar, then no usable fix for 17 min, then out of the station: "departed" +17 min was made up.
        val d = StopPassDetector()
        d.onFix(0.9f, true, 0)
        assertNull(d.onFix(1.01f, false, 10_000, atStop = true))
        assertNull(d.onFix(1.8f, true, 1_030_000))
        // driving on normally afterwards, the next stop is measured again
        assertEquals(StopPass(2, 1_040_000L, stopped = false), d.onFix(2.2f, true, 1_050_000))
    }

    @Test
    fun standingThroughAGap_stillLeavesWhenItMoves() {
        val d = StopPassDetector()
        d.onFix(0.9f, true, 0)
        assertNull(d.onFix(1.01f, false, 10_000, atStop = true))
        assertNull(d.onFix(1.02f, false, 400_000, atStop = true))
        assertEquals(StopPass(1, 405_000L, stopped = true), d.onFix(1.3f, true, 410_000))
    }

    @Test
    fun movingWithinTheArea_thenStandingAgain_isNotLeaving() {
        // EM-0091: stops at the station point, pulls into its bay (still in the area), stands 7 min, leaves.
        val d = StopPassDetector()
        d.onFix(0.9f, true, 0)
        assertNull(d.onFix(1.01f, false, 10_000, atStop = true))
        assertNull(d.onFix(1.03f, true, 15_000, atStop = true))
        assertNull(d.onFix(1.04f, false, 20_000, atStop = true))
        assertNull(d.onFix(1.04f, false, 440_000, atStop = true))
        assertNull(d.onFix(1.08f, true, 450_000, atStop = true))
        assertEquals(StopPass(1, 445_000L, stopped = true), d.onFix(1.3f, true, 460_000))
    }

    @Test
    fun stoppedBeforeTheStop_countsWhenItDrivesPast() {
        val d = StopPassDetector()
        d.onFix(0.9f, true, 0)
        assertNull(d.onFix(0.99f, false, 10_000, atStop = true))
        assertNull(d.onFix(0.99f, false, 40_000, atStop = true))
        val (stop, at, stopped) = d.onFix(1.2f, true, 50_000)!!
        assertEquals(1, stop)
        assertEquals(40_476.0, at.toDouble(), 50.0)
        assertEquals(true, stopped)
    }

    @Test
    fun locationRecheck_isThreeQuartersOfTheWalk_every1to3Minutes() {
        // 120 m is a 120 s walk -> 90 s; 460 m (345 s) is capped at 3 min.
        assertEquals(90_000L, CatchEstimate.nextCheckMs(120))
        assertEquals(180_000L, CatchEstimate.nextCheckMs(460))
        assertEquals(CatchEstimate.MIN_RECHECK_MS, CatchEstimate.nextCheckMs(10))
        assertEquals(CatchEstimate.MAX_RECHECK_MS, CatchEstimate.nextCheckMs(20_000))
    }
}
