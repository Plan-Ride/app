package com.ksjd.testem.hub

import android.content.Context
import android.os.SystemClock

/**
 * The time by emHUB's clock, for everything measured against the timetable (delays, countdowns, reports).
 *
 * A phone's clock can be minutes off, and drifts while it has no signal (then Android sets it right the moment the signal
 * is back). Against the timetable a phone 2 minutes fast saw every bus 2 minutes late. Every emHUB answer carries its
 * time (the Date header): the difference is kept (also offline, saved) and added to the phone's clock.
 * Reports kept without data measure their age with the phone's stopwatch, which a clock change doesn't move.
 */
object HubClock {
    private const val PREFS = "hub_clock"
    /** A new difference counts once it is this far from the last one (the header has whole seconds). */
    private const val CHANGE_MS = 1_500L
    /** Further than this is not a clock but a broken answer. */
    private const val MAX_OFFSET_MS = 7L * 86_400_000L

    @Volatile var offsetMs = 0L
        private set
    private var prefs: android.content.SharedPreferences? = null
    private val samples = ArrayDeque<Long>()

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        offsetMs = prefs?.getLong("offset", 0L) ?: 0L
        bootCount = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT) }.getOrDefault(-1)
    }

    /** Now by emHUB's clock (the phone's clock until the first answer). */
    fun now(): Long = System.currentTimeMillis() + offsetMs

    /** This start of the phone (stopwatch readings are only comparable within one), -1 when unknown. */
    var bootCount = -1
        private set

    /**
     * An emHUB answer's Date header, the request sent at [sentAt] and answered at [gotAt] (phone clock): the difference
     * is the median of the last 5, so one slow answer doesn't move it.
     */
    fun learn(dateHeader: String?, sentAt: Long, gotAt: Long) {
        val server = dateHeader?.let { runCatching { java.time.ZonedDateTime.parse(it, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull() }
            ?.toInstant()?.toEpochMilli() ?: return
        // The header is cut to the second: its middle is half a second on; the answer was made half way through the call.
        val sample = server + 500L - (sentAt + gotAt) / 2
        if (kotlin.math.abs(sample) > MAX_OFFSET_MS || gotAt - sentAt > 10_000L) return
        val median = synchronized(samples) {
            samples.addLast(sample)
            while (samples.size > 5) samples.removeFirst()
            samples.sorted()[samples.size / 2]
        }
        if (kotlin.math.abs(median - offsetMs) >= CHANGE_MS) {
            offsetMs = median
            prefs?.edit()?.putLong("offset", median)?.apply()
        }
    }

    /** The interceptor every emHUB call goes through. */
    val interceptor = okhttp3.Interceptor { chain ->
        val sentAt = System.currentTimeMillis()
        chain.proceed(chain.request()).also { learn(it.header("Date"), sentAt, System.currentTimeMillis()) }
    }

    /** What a report needs to know its age later: the stopwatch then, and on which start of the phone. */
    fun stamp(observedAt: Long): Pair<Long, Int> = (SystemClock.elapsedRealtime() - (now() - observedAt)) to bootCount

    /**
     * How long ago a report was seen: by the stopwatch when the phone hasn't restarted since, else by the clock
     * (then [observedAt] and now are both this phone's clock with today's difference; a restart is rare in a ride).
     */
    fun ageMs(observedAt: Long, elapsedAt: Long?, boot: Int?): Long =
        (if (elapsedAt != null && elapsedAt > 0L && boot != null && boot == bootCount && bootCount >= 0) SystemClock.elapsedRealtime() - elapsedAt
        else now() - observedAt).coerceAtLeast(0L)
}
