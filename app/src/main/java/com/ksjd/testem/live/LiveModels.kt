package com.ksjd.testem.live

/** One boarding point (a stop usually has one platform per direction). */
data class LivePlatform(
    val id: Int,
    val name: String,
    val number: String,
    val lat: Double,
    val lon: Double,
    val stopId: Int
)

/** A named stop grouping all of its platforms. */
data class LiveStop(
    val id: Int,
    val name: String,
    val platforms: List<LivePlatform>,
    val lat: Double,
    val lon: Double,
    /** Diacritic-free lowercase name used for searching. */
    val searchKey: String
)

data class LiveDeparture(
    val line: String,
    val lineId: Long,
    val destination: String,
    val platformNumber: String,
    val routeNumber: String,
    val tripNumber: Int,
    /** Scheduled departure, seconds after local midnight. */
    val plannedSecondOfDay: Int,
    /** Seconds until departure as predicted by the operator (includes delay when [isRealtime]). */
    val secondsUntil: Int,
    /** True when a tracked vehicle is paired with this departure. */
    val isRealtime: Boolean,
    val isCancelled: Boolean,
    /** Delay in seconds; null when the departure is not tracked live. */
    val delaySeconds: Int?,
    val fetchedAtMs: Long,
    /** Another carrier's bus from emhub's timetable (not in sadzv's live data). */
    val fromTimetable: Boolean = false,
    /** Carrier, shown for [fromTimetable] buses. */
    val operator: String = "",
    /** Timetable trip link (TimetableService.tripUrl) of a [fromTimetable] bus, and its service date. */
    val scheduleUrl: String = "",
    val serviceDate: String = "",
    /** 2.18.0: kind of transport from emHUB ("rail", "city", "bus") and its vehicle, for the pictogram. */
    val group: String = "",
    val vehicle: String = ""
) {
    val key: String get() = if (fromTimetable) "cp-$line-$plannedSecondOfDay-$destination" else "$lineId-$tripNumber-$plannedSecondOfDay"
}

data class LiveVehicle(
    val lat: Double,
    val lon: Double,
    val line: String,
    val lineId: Long,
    val routeNumber: String,
    val tripNumber: Int,
    val delaySeconds: Int?,
    /** When the bus last reported (sadzv sends Slovak local time marked as UTC). */
    val reportedAtMs: Long = 0L
)

data class TripStop(
    val name: String,
    val platformId: Int,
    val order: Int,
    /** Scheduled departure in epoch ms (already converted from local wall-clock). */
    val scheduledMs: Long,
    /** Actual departure in epoch ms, null if the bus has not left this stop yet. */
    val actualMs: Long?,
    /** Platform or track at this stop (timetable trips), "" when unknown. */
    val platform: String = "",
    /** Stop position, filled in only when a GPS position has to be placed on the route. */
    val lat: Double? = null,
    val lon: Double? = null,
    /** 2.17.2: from this stop on the bus goes on as this line (riders stay on). */
    val goesOnAs: String? = null,
    /** Timetable trips of city buses: SAD Zvolen's platform here, to take its live times (EM-0090); 0 when unknown. */
    val livePlatformId: Int = 0,
    /** EM-0148: timetable arrival in epoch ms when the bus waits here (arrives 06:53, leaves 07:00); 0: same as [scheduledMs]. */
    val arrivalMs: Long = 0L
) {
    val isPassed: Boolean get() = actualMs != null
    /** When the bus is due to reach this stop (it may then wait until [scheduledMs]). */
    val arriveMs: Long get() = if (arrivalMs in 1 until scheduledMs) arrivalMs else scheduledMs
}

data class TripDetail(
    val line: String,
    val destination: String,
    val stops: List<TripStop>,
    /** Latest known delay in seconds (from the vehicle feed or the last passed stop). */
    val delaySeconds: Int?,
    /** For timetable-only trips: the stops where the user's part of the journey starts and ends. */
    val boardingOrder: Int? = null,
    val alightOrder: Int? = null,
    /** sadzv had no stop list, so stops and times come from the timetable (live delay still from sadzv). */
    val fromTimetable: Boolean = false,
    /** Pooled rider reports (when the user opted in). */
    val community: com.ksjd.testem.hub.CommunityDelay? = null,
    /** 2.17.0: how full the bus is, from riders on it. */
    val crowd: com.ksjd.testem.hub.Crowd? = null,
    /** How late this trip usually is, from riders' reports on earlier days. */
    val history: com.ksjd.testem.hub.TripHistory? = null,
    /** Same bus, same key on every phone and on the web (see LiveRepository.communityKey). */
    val communityKey: String? = null,
    /** Where the current position comes from, best first: rider GPS, bus GPS, riders' taps, delay, timetable. */
    val positionSource: PositionSource = PositionSource.Timetable,
    /** The bus's own GPS position when it is fresh (to place it on the route). */
    val busPosition: Pair<Double, Double>? = null,
    /** 2.18.0: the timetable's vehicle for trips from emHUB ("rail", "tram", "trolleybus", "bus"); "" when not known. */
    val vehicle: String = "",
    /** 2.19.0: no connection since then (epoch ms): the stops and delay are what was known at that moment. 0: online. */
    val offlineSinceMs: Long = 0L,
    /** 2.19.0: built from the offline timetables (no data when following started): stops and times only. */
    val fromOfflinePack: Boolean = false,
    /** 2.19.0: a timetable trip of a S.A.D. Zvolen city bus: its sadzv line id and trip number, for its live delay. */
    val cityBus: Pair<Long, Int>? = null
) {
    /** 2.17.2: the delay at stop [i]: from earlier days that stop's own, else the one delay known for the bus. */
    fun delayAt(i: Int): Int? = if (positionSource == PositionSource.History && history != null) history.atStop(i) else delaySeconds

    /** EM-0096: a delay really measured replaces the guess from earlier days, at every stop. */
    fun withDelay(seconds: Int): TripDetail = copy(delaySeconds = seconds,
        positionSource = if (positionSource == PositionSource.History) PositionSource.Timetable else positionSource)
}

enum class PositionSource {
    /** History: the timetable shifted by how late this trip usually is (when the user chose that). */
    Timetable, History, BusDelay, Riders, BusGps, RiderGps,
    /** 2.19.0: this phone has no data; the delay came from a phone nearby in emHUB's signed packet. */
    Nearby;

    /** Someone knows exactly where the bus is: no need to ask riders to tap. */
    val isLive: Boolean get() = this == BusGps || this == RiderGps
}

/** Minimal description of a trip, enough to query its stop list. */
data class TripRef(
    val line: String,
    val lineId: Long,
    val routeNumber: String,
    val tripNumber: Int,
    val destination: String,
    /** Timetable trip link (TimetableService.tripUrl) for buses without live data; times come from the timetable only. */
    val scheduleUrl: String = "",
    /** ISO date of the departure from the boarding stop, needed to place timetable times. */
    val serviceDate: String = "",
    /** sadzv stop where the user boards and the planned departure (seconds after midnight):
     *  used to find the trip in the timetable when sadzv has no stop list for it. */
    val fromStopId: Int = 0,
    val plannedSecondOfDay: Int = -1,
    /** EM-0140: emHUB's station id of the stop where the rider gets on (a bus from a heard board), for the offline lookup. */
    val fromStation: String? = null,
    /** The same bus as the planner's timetable trip link (with the rider's stops), for when sadzv has no stop list. */
    val timetableUrl: String = ""
) {
    val isScheduleOnly: Boolean get() = scheduleUrl.isNotBlank()
}
