package com.ksjd.testem.hub

import android.content.Context
import android.os.SystemClock

/**
 * The time by emHUB's clock, for everything measured against the timetable (delays, countdowns, reports).
 *
 * A phone's clock can be minutes off, and drifts while it has no signal (then Android sets it right the moment the signal
 * is back). Against the timetable a phone 2 minutes fast saw every bus 2 minutes late.
 *
 * The right time is kept on the phone's stopwatch (elapsedRealtime, which a clock change doesn't move): "at stopwatch X
 * it was T", so it stays right offline however the phone's clock is set meanwhile. It comes from, best first:
 * 1. emHUB: every answer carries its time (the Date header);
 * 2. GPS: a satellite fix carries the satellites' time (no data, nobody around);
 * 3. a nearby phone that has 1 or 2 (P2P), only while this phone has neither since it started.
 * After a restart, until one of them answers: the phone's clock plus the last known difference.
 */
object HubClock {
    private const val PREFS = "hub_clock"
    /** A new difference counts once it is this far from the last one (the header has whole seconds). */
    private const val CHANGE_MS = 1_500L
    /** Further than this is not a clock but a broken answer. */
    private const val MAX_OFFSET_MS = 7L * 86_400_000L

    /** Where the time came from: higher is better. */
    const val NONE = 0
    const val PEER = 1
    const val GPS = 2
    const val HUB = 3

    /** "At stopwatch [elapsedMs] it was [atMs]" by emHUB's clock, from [source]; this start of the phone only. */
    private data class Anchor(val atMs: Long, val elapsedMs: Long, val source: Int)

    @Volatile private var anchor: Anchor? = null
    /** Phone clock + this = emHUB's clock, as last known (also from before a restart). */
    @Volatile var offsetMs = 0L
        private set
    private var prefs: android.content.SharedPreferences? = null
    private val samples = HashMap<Int, ArrayDeque<Long>>()

    /** This start of the phone (stopwatch readings are only comparable within one), -1 when unknown. */
    var bootCount = -1
        private set

    /** For tests: what the stopwatch reads. */
    internal var elapsed: () -> Long = { SystemClock.elapsedRealtime() }

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        offsetMs = prefs?.getLong("offset", 0L) ?: 0L
        bootCount = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT) }.getOrDefault(-1)
        // The anchor holds within the same start of the phone (the app process may have been killed meanwhile).
        val p = prefs ?: return
        if (bootCount >= 0 && p.getInt("boot", -2) == bootCount && anchor == null) {
            anchor = Anchor(p.getLong("at", 0L), p.getLong("elapsed", 0L), p.getInt("source", NONE)).takeIf { it.source > NONE }
        }
    }

    /** Now by emHUB's clock (the phone's clock until the first answer). */
    fun now(): Long = anchor?.let { it.atMs + (elapsed() - it.elapsedMs) } ?: (System.currentTimeMillis() + offsetMs)

    /** Where the time comes from now (to say it to nearby phones only when it is first-hand). */
    val source: Int get() = anchor?.source ?: NONE

    /**
     * A reading: at stopwatch [elapsedMs] it was [atMs] by [source]'s clock. Taken as the median of that source's last 5
     * (one slow answer doesn't move it); a worse source only while nothing better is known since the phone started.
     */
    fun sample(atMs: Long, elapsedMs: Long, source: Int) {
        val phoneThen = System.currentTimeMillis() - (elapsed() - elapsedMs)
        val difference = atMs - phoneThen
        if (kotlin.math.abs(difference) > MAX_OFFSET_MS) return
        if (source < (anchor?.source ?: NONE)) return
        val median = synchronized(samples) {
            val list = samples.getOrPut(source) { ArrayDeque() }
            list.addLast(atMs - elapsedMs)
            while (list.size > 5) list.removeFirst()
            list.sorted()[list.size / 2]
        }
        val current = anchor
        val next = Anchor(median + elapsedMs, elapsedMs, source)
        // The same source again: only a real change counts (the stopwatch keeps it right meanwhile).
        if (current != null && current.source == source && kotlin.math.abs((next.atMs - next.elapsedMs) - (current.atMs - current.elapsedMs)) < CHANGE_MS) return
        anchor = next
        offsetMs = next.atMs - phoneThen
        prefs?.edit()?.putLong("offset", offsetMs)?.putInt("boot", bootCount)?.putLong("at", next.atMs)
            ?.putLong("elapsed", next.elapsedMs)?.putInt("source", source)?.apply()
    }

    /** An emHUB answer's Date header, the request sent at stopwatch [sentAt] and answered at [gotAt]. */
    fun learn(dateHeader: String?, sentAt: Long, gotAt: Long) {
        val server = dateHeader?.let { runCatching { java.time.ZonedDateTime.parse(it, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull() }
            ?.toInstant()?.toEpochMilli() ?: return
        if (gotAt - sentAt > 10_000L) return
        // The header is cut to the second: its middle is half a second on; the answer was made half way through the call.
        sample(server + 500L, (sentAt + gotAt) / 2, HUB)
    }

    /** A GPS fix: satellite time [timeMs] at stopwatch [elapsedNanos] (Location.time / elapsedRealtimeNanos). */
    fun gps(timeMs: Long, elapsedNanos: Long) {
        if (timeMs > 0L && elapsedNanos > 0L) sample(timeMs, elapsedNanos / 1_000_000L, GPS)
    }

    /** The interceptor every emHUB call goes through. */
    val interceptor = okhttp3.Interceptor { chain ->
        val sentAt = elapsed()
        chain.proceed(chain.request()).also { learn(it.header("Date"), sentAt, elapsed()) }
    }

    /**
     * P2P: the time this phone tells nearby phones ("PRT1 <ms>"), only first-hand (from emHUB or GPS), else null.
     * ponytail: not signed (a phone nearby could lie about it); taken only by phones with no emHUB or GPS time since they
     * started, and a lie is bounded by the signed packets' times (see [peer]).
     */
    fun forPeers(): ByteArray? = if (source >= GPS) "PRT1 ${now()}".toByteArray() else null

    /**
     * A nearby phone's time ([forPeers]), read between stopwatch [sentAt] and [gotAt]; [notBefore]: the newest time emHUB
     * signed in a packet heard (it can't be earlier now), 0 when none.
     */
    fun peer(bytes: ByteArray?, sentAt: Long, gotAt: Long, notBefore: Long = 0L) {
        val text = bytes?.toString(Charsets.UTF_8) ?: return
        if (!text.startsWith("PRT1 ") || gotAt - sentAt > 10_000L) return
        val at = text.removePrefix("PRT1 ").trim().toLongOrNull() ?: return
        if (notBefore > 0L && (at < notBefore || at - notBefore > 30 * 60_000L)) return
        sample(at, (sentAt + gotAt) / 2, PEER)
    }

    /** What a report needs to know its age later: the stopwatch then, and on which start of the phone. */
    fun stamp(observedAt: Long): Pair<Long, Int> = (elapsed() - (now() - observedAt)) to bootCount

    /**
     * How long ago a report was seen: by the stopwatch when the phone hasn't restarted since, else by the clock
     * (then [observedAt] and now are both this phone's clock with today's difference; a restart is rare in a ride).
     */
    fun ageMs(observedAt: Long, elapsedAt: Long?, boot: Int?): Long =
        (if (elapsedAt != null && elapsedAt > 0L && boot != null && boot == bootCount && bootCount >= 0) elapsed() - elapsedAt
        else now() - observedAt).coerceAtLeast(0L)

    /** For tests. */
    internal fun reset() { anchor = null; offsetMs = 0L; synchronized(samples) { samples.clear() } }
}
