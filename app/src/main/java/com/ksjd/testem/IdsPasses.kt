package com.ksjd.testem

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonParser

/**
 * Which IDS BBSK buses the rider's passes cover. A Sieťovka covers them all. A Časovka covers the zones IDS BBSK's
 * Appendix 7 permits between its start and end zone ("where a passenger may be while the ticket is valid"); the e-shop
 * doesn't show those two zones after buying, so the rider sets them once (Account), unless the ticket's name has them.
 * A planner bus is covered when every zone permitted for its own ride (emHUB's zoneRoute) is among the pass's.
 */
object IdsPasses {
    private fun prefs(context: Context) = context.getSharedPreferences("ids_passes", Context.MODE_PRIVATE)

    fun isNetwork(t: IdsTicket) = t.name.contains("Sieťovk", ignoreCase = true)
    fun isZonal(t: IdsTicket) = t.name.contains("Časovk", ignoreCase = true)
    private fun key(t: IdsTicket) = "pair-${t.identifierNumber}-${t.validFromMs}"

    /** The Časovka's start and end zone: from its name ("… 650 - 250 …") or as the rider set them. */
    fun zones(context: Context, t: IdsTicket): Pair<Int, Int>? =
        Regex("""\b(\d{3})\s*[-–]\s*(\d{3})\b""").find(t.name)?.destructured?.let { (a, b) -> a.toInt() to b.toInt() }
            ?: prefs(context).getString(key(t), null)?.split('-')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }?.let { it[0] to it[1] }

    fun setZones(context: Context, t: IdsTicket, a: Int, b: Int) = prefs(context).edit().putString(key(t), "$a-$b").apply()

    private fun permitted(context: Context, a: Int, b: Int): Set<Int>? =
        prefs(context).getString("zones-$a-$b", null)?.let { runCatching { JsonParser.parseString(it).asJsonArray.map { z -> z.asInt }.toSet() }.getOrNull() }

    /** The permitted zones of each Časovka with known zones, asked from emHUB once and kept (call off the main thread). */
    fun refresh(context: Context, tickets: List<IdsTicket>) {
        tickets.filter { isZonal(it) }.mapNotNull { zones(context, it) }.filter { (a, b) -> permitted(context, a, b) == null }.forEach { (a, b) ->
            runCatching { com.ksjd.testem.hub.HubClient.idsZones(a, b) }.getOrNull()?.let { zones ->
                prefs(context).edit().putString("zones-$a-$b", JsonArray().apply { zones.forEach(::add) }.toString()).apply()
            }
        }
    }

    /**
     * Whether a planner bus rides on the valid passes in [tickets]. A Časovka whose zones aren't known yet counts as
     * covering everything: a warning it might not deserve is worse than none (EM-0146).
     */
    fun covers(context: Context, tickets: List<IdsTicket>, now: Long = System.currentTimeMillis()): (TimetableSegment) -> Boolean {
        val valid = tickets.filter { it.valid && it.validToMs > now }
        if (valid.isEmpty()) return { false }
        if (valid.any { isNetwork(it) }) return { true }
        val zonal = valid.filter { isZonal(it) }.map { t -> zones(context, t)?.let { (a, b) -> permitted(context, a, b) } }
        if (zonal.isEmpty() || zonal.any { it == null }) return { true }
        val sets = zonal.filterNotNull()
        return { s -> s.zoneRoute?.let { route -> sets.any { it.containsAll(route) } } ?: true }
    }
}
