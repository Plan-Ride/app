package com.ksjd.testem.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.outlined.Share
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ksjd.testem.R
import com.ksjd.testem.live.FollowView
import com.ksjd.testem.live.TrackedTrip
import com.ksjd.testem.live.TripTracking
import com.ksjd.testem.ui.Format
import kotlin.math.ceil

/**
 * A background that is alive while a bus is followed: the theme's colour, a neighbouring hue and a deeper shade
 * drift into each other and the light slowly sweeps across (about ten seconds each way). Only the drawing changes,
 * nothing recomposes; with animations turned off in Android it stays still.
 *
 * It also shows the bus without reading it: each minute late warms the colour and slows the drift down, each minute
 * early cools it and speeds it up (an early bus is the one you miss), up to 8 minutes; on time it is the theme's own
 * colour. [near] (0 at your stop, 1 where you get off) gathers the light around the bus and brightens it as you
 * get close.
 */
@Composable
private fun Modifier.livingGradient(base: Color, delayMinutes: Int = 0, near: Float = -1f): Modifier {
    val tone by animateFloatAsState(delayMinutes.coerceIn(-MOOD_MINUTES, MOOD_MINUTES) / MOOD_MINUTES.toFloat(), tween(1500), label = "tone")
    val light by animateFloatAsState(near.coerceIn(0f, 1f), tween(1400, easing = FastOutSlowInEasing), label = "light")
    // Speed changes with the delay, so the phase is advanced by hand (an infinite transition has one fixed duration).
    val phase = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val speed by androidx.compose.runtime.rememberUpdatedState(if (tone < 0f) 1f - tone else 1f - 0.3f * tone)
    val context = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // Animations turned off in Android: it stays still.
        if (android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) return@LaunchedEffect
        var last = 0L
        while (true) androidx.compose.runtime.withFrameNanos { now ->
            if (last != 0L) phase.floatValue = (phase.floatValue + (now - last) / 1e9f * speed / 10f) % 2f
            last = now
        }
    }
    val mood = moodColor(base, tone)
    val neighbour = hueShift(mood, 26f)
    val deep = lerp(mood, Color.Black, 0.28f)
    return this.drawBehind {
        val w = size.width
        val h = size.height
        val t = FastOutSlowInEasing.transform(phase.floatValue.let { if (it > 1f) 2f - it else it })
        drawRect(
            Brush.linearGradient(
                listOf(lerp(mood, neighbour, t), lerp(deep, mood, t), lerp(neighbour, deep, t)),
                start = androidx.compose.ui.geometry.Offset(w * 0.6f * t, 0f),
                end = androidx.compose.ui.geometry.Offset(w, h * (1f - 0.6f * t))
            )
        )
        if (near >= 0f) {
            val at = androidx.compose.ui.geometry.Offset(w * (0.08f + 0.84f * light), h * 0.78f)
            drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.05f + 0.17f * light), Color.Transparent), at, w * 0.7f))
        }
    }
}

private const val MOOD_MINUTES = 8

/** [base] turned toward amber when late ([tone] > 0, also a little deeper) or toward teal when early (< 0). */
private fun moodColor(base: Color, tone: Float): Color {
    if (tone == 0f) return base
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(base.toArgb(), hsv)
    // Nearly all the way there at 8 minutes, so it shows on any theme (a blue one is already close to blue: teal).
    val target = if (tone > 0f) 35f else 175f
    val turn = ((target - hsv[0] + 540f) % 360f) - 180f // shortest way round
    hsv[0] = (hsv[0] + turn * 0.85f * kotlin.math.abs(tone) + 360f) % 360f
    hsv[1] = hsv[1].coerceAtLeast(0.35f * kotlin.math.abs(tone)) // a grey theme still shows it
    val turned = Color(android.graphics.Color.HSVToColor(hsv))
    return if (tone > 0f) lerp(turned, Color.Black, 0.18f * tone) else turned
}

/** The same colour with its hue turned by `degrees` (lightness and saturation kept). */
private fun hueShift(c: Color, degrees: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(c.toArgb(), hsv)
    hsv[0] = (hsv[0] + degrees + 360f) % 360f
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * The followed bus on the home screen, like its live notification: countdown, delay, and the bus
 * gliding along the line between your stops. Tap: its stops; ×: stop following.
 */
@Composable
fun FollowCard(trip: TrackedTrip, view: FollowView?, now: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val haptic = rememberHaptic()
    val scheme = MaterialTheme.colorScheme
    val on = scheme.onPrimary
    val p = view?.progress
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color.Transparent,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).clickable { haptic(Haptics.TAP); TripTracking.requestShow() }
    ) {
        Column(
            Modifier
                .livingGradient(
                    scheme.primary,
                    delayMinutes = view?.detail?.delaySeconds?.let { Math.round(it / 60.0).toInt() } ?: 0,
                    near = view?.let { followSummary(context, it, now) }?.let { it.position / it.hops } ?: -1f
                )
                .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveBadge(view?.live == true, on)
                Spacer(Modifier.weight(1f))
                // 2.17.0: send someone a link with your arrival, live; nobody needs the app to open it.
                if (p != null && com.ksjd.testem.hub.HubClient.isConfigured) {
                    val scope = rememberCoroutineScope()
                    val sharing by TripTracking.eta.collectAsState()
                    IconButton(onClick = {
                        haptic(Haptics.TAP)
                        scope.launch {
                            val link = TripTracking.eta.value ?: runCatching {
                                com.ksjd.testem.hub.HubClient.createEta(trip.nextLegs.lastOrNull()?.toStop ?: trip.toStop ?: p.alightStopName ?: view.detail.destination)
                            }.getOrNull()
                            if (link == null) {
                                android.widget.Toast.makeText(context, R.string.eta_failed, android.widget.Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            TripTracking.eta.value = link
                            TripTracking.catchModeChanged(context) // sends the arrival right away
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(android.content.Intent.EXTRA_TEXT, context.getString(R.string.eta_share_text, link.url))
                            context.startActivity(android.content.Intent.createChooser(send, context.getString(R.string.eta_share)))
                        }
                    }) {
                        Icon(Icons.Outlined.Share, stringResource(if (sharing != null) R.string.eta_sharing else R.string.eta_share), tint = on)
                    }
                }
                // EM-0133: before the bus is followed live (planned, or still loading): the journey as a link to send.
                if (p == null) {
                    IconButton(onClick = {
                        haptic(Haptics.TAP)
                        com.ksjd.testem.live.ShareTrip.share(context, trip, trip.nextLegs.lastOrNull()?.toStop ?: trip.toStop ?: trip.ref.destination)
                    }) {
                        Icon(Icons.Outlined.Share, stringResource(R.string.share_trip), tint = on)
                    }
                }
                IconButton(onClick = { haptic(Haptics.CONFIRM); TripTracking.stop(context) }) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.track_stop), tint = on)
                }
            }
            Column(Modifier.padding(end = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(on).padding(horizontal = 10.dp, vertical = 3.dp)) {
                        Text(trip.ref.line, color = scheme.primary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("→ " + (view?.detail?.destination ?: trip.ref.destination), color = on, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(14.dp))
                val plannedAt by com.ksjd.testem.live.FollowLater.planned.collectAsState()
                val leaves = com.ksjd.testem.live.FollowLater.departureMs(trip)
                if (p == null && plannedAt != null && leaves != null) {
                    fun clock(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(com.ksjd.testem.SK_ZONE).let { "%d:%02d".format(it.hour, it.minute) }
                    Text(stringResource(R.string.follow_planned_card, clock(leaves)), color = on, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.follow_planned_card_live, clock(plannedAt!!)), color = on.copy(alpha = 0.9f), style = MaterialTheme.typography.bodyMedium)
                    // EM-0075: without exact alarms the live notification may come up to an hour late (MIUI): ask here.
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && !com.ksjd.testem.rides.RideScheduler.canScheduleExact(context)) {
                        Spacer(Modifier.height(10.dp))
                        Text(stringResource(R.string.follow_exact_needed), color = on, style = MaterialTheme.typography.bodyMedium)
                        androidx.compose.material3.OutlinedButton(
                            onClick = { runCatching { context.startActivity(com.ksjd.testem.live.FollowLater.exactAlarmSettings(context)) } },
                            border = androidx.compose.foundation.BorderStroke(1.dp, on),
                            modifier = Modifier.padding(top = 6.dp)
                        ) { Text(stringResource(R.string.follow_exact_allow), color = on) }
                    }
                } else if (p == null) {
                    Text(stringResource(if (lineKind(trip.ref.line) == "rail") R.string.track_loading_train else R.string.track_loading), color = on.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyLarge)
                } else {
                    val summary = followSummary(context, view, now)
                    val large = remember { com.ksjd.testem.CredentialsManager(context).getLargeFollow() }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(summary.countdown, color = on, style = if (large) MaterialTheme.typography.displayLarge else MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(10.dp))
                        // 2.20: TalkBack says the next stop when it changes.
                        Text(
                            summary.caption,
                            color = on.copy(alpha = 0.9f), style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyMedium,
                            maxLines = if (large) 3 else 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                    if (summary.platform.isNotBlank()) PlatformRow(view, summary.platform, on, large)
                    Spacer(Modifier.height(8.dp))
                    DelayPill(summary, on)
                    // 2.19.0: no data: say what the card is going on (when it was last known, or a phone nearby).
                    if (view.detail.offlineSinceMs > 0 || view.detail.fromOfflinePack) {
                        val since = view.detail.offlineSinceMs
                        Text(
                            when {
                                view.detail.positionSource == com.ksjd.testem.live.PositionSource.RiderGps -> stringResource(R.string.p2p_offline_own_gps)
                                view.detail.positionSource == com.ksjd.testem.live.PositionSource.Nearby -> stringResource(R.string.p2p_heard)
                                view.detail.fromOfflinePack -> stringResource(R.string.p2p_offline_timetable)
                                else -> stringResource(R.string.p2p_offline, ((now - since) / 60_000L).toInt().coerceAtLeast(0))
                            },
                            color = on.copy(alpha = 0.9f), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    RouteTrack(view, on, summary)
                    Spacer(Modifier.height(6.dp))
                    Row {
                        Text(summary.from, color = on.copy(alpha = 0.9f), style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(12.dp))
                        Text(summary.to, color = on.copy(alpha = 0.9f), style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    view.catchLine?.let {
                        Spacer(Modifier.height(10.dp))
                        // EM-0072: on foot or driven to the stop today: one tap, no trip to the settings.
                        val prefs = remember { com.ksjd.testem.CredentialsManager(context) }
                        var byCar by remember { mutableStateOf(prefs.getCatchByCar()) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(it, color = on, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                haptic(Haptics.TAP)
                                byCar = !byCar
                                prefs.saveCatchByCar(byCar)
                                TripTracking.catchModeChanged(context)
                            }) {
                                Icon(
                                    if (byCar) Icons.Outlined.DirectionsCar else Icons.AutoMirrored.Outlined.DirectionsWalk,
                                    stringResource(if (byCar) R.string.catch_mode_car else R.string.catch_mode_walk), tint = on
                                )
                            }
                        }
                    }
                }
                if (view != null && p != null) CrowdRow(view, on)
                if (trip.nextLegs.isNotEmpty()) JourneyLegs(trip, on)
                if (!com.ksjd.testem.Demo.on) BatteryPrompt(on)
            }
        }
    }
}

/**
 * 2.20: the platform the bus leaves from, big, and a walk there (Google Maps or the browser) at a bus station.
 */
@Composable
private fun PlatformRow(view: FollowView, platform: String, on: Color, large: Boolean) {
    val context = LocalContext.current
    val stop = view.progress.boardingIndex?.let { view.detail.stops.getOrNull(it) }
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(on).padding(horizontal = 14.dp, vertical = 6.dp)) {
            Text(stringResource(R.string.board_platform, platform), color = MaterialTheme.colorScheme.primary,
                style = if (large) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        val lat = stop?.lat
        val lon = stop?.lon
        if (lat != null && lon != null) {
            Spacer(Modifier.width(8.dp))
            androidx.compose.material3.TextButton(onClick = {
                runCatching {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lon&travelmode=walking")))
                }
            }) {
                Icon(Icons.AutoMirrored.Outlined.DirectionsWalk, null, tint = on)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.follow_walk_there), color = on)
            }
        }
    }
}

/**
 * EM-0078: some phones (Samsung) put an app to sleep in the background, following included, unless its battery use is
 * unrestricted. While following, offer its settings page once Android says it's still restricted; "Not now" hides it.
 */
@Composable
private fun BatteryPrompt(on: androidx.compose.ui.graphics.Color) {
    val context = LocalContext.current
    val prefs = remember { com.ksjd.testem.CredentialsManager(context) }
    val power = remember { context.getSystemService(android.os.PowerManager::class.java) }
    var hidden by remember { mutableStateOf(prefs.getBatteryPromptHidden()) }
    // Checked again when the rider comes back from the settings.
    val resumed = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value
    val restricted = remember(resumed) { power?.isIgnoringBatteryOptimizations(context.packageName) == false }
    if (hidden || !restricted) return
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.follow_battery_needed), color = on, style = MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
        androidx.compose.material3.OutlinedButton(
            onClick = {
                runCatching {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + context.packageName)))
                }
            },
            border = androidx.compose.foundation.BorderStroke(1.dp, on)
        ) { Text(stringResource(R.string.follow_battery_open), color = on) }
        Spacer(Modifier.width(8.dp))
        androidx.compose.material3.TextButton(onClick = { hidden = true; prefs.saveBatteryPromptHidden(true) }) {
            Text(stringResource(R.string.follow_battery_later), color = on)
        }
    }
}

/**
 * 2.17.0: how full the bus is, from riders on it; on the bus past your stop, one tap says it (again whenever it changes).
 */
@Composable
private fun CrowdRow(view: FollowView, on: Color) {
    val crowd = view.detail.crowd
    if (crowd == null && !view.canReportCrowd) return
    val context = LocalContext.current
    val haptic = rememberHaptic()
    val names = listOf(R.string.crowd_1, R.string.crowd_2, R.string.crowd_3)
    Spacer(Modifier.height(12.dp))
    crowd?.let {
        Text(stringResource(R.string.crowd_now, stringResource(names[(it.level - 1).coerceIn(0, 2)]), it.minutesAgo),
            color = on, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
    if (!view.canReportCrowd) return
    Text(stringResource(if (view.crowdSent) R.string.crowd_thanks else R.string.crowd_title), color = on.copy(alpha = 0.9f),
        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        names.forEachIndexed { i, name ->
            val chosen = crowd?.level == i + 1
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(if (chosen) on else Color.Transparent)
                    .border(1.dp, on.copy(alpha = 0.7f), RoundedCornerShape(50))
                    .clickable { haptic(Haptics.CONFIRM); TripTracking.reportCrowd(context, i + 1) }
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(stringResource(name), color = if (chosen) MaterialTheme.colorScheme.primary else on, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/**
 * EM-0067: a whole journey followed shows all of it: where to get off this bus and when, then each next bus (line,
 * when it leaves, from where to where), so nobody has to search for the journey again.
 */
@Composable
private fun JourneyLegs(trip: TrackedTrip, on: Color) {
    fun clock(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(com.ksjd.testem.SK_ZONE).let { "%d:%02d".format(it.hour, it.minute) }
    Spacer(Modifier.height(12.dp))
    Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (trip.toStop != null && trip.arrivesAtMs > 0) {
            Text(stringResource(R.string.journey_get_off, trip.toStop, clock(trip.arrivesAtMs)), color = on,
                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
        }
        trip.nextLegs.forEach { leg ->
            val times = listOfNotNull(
                leg.departsAtMs.takeIf { it > 0 }?.let { clock(it) + " " + leg.fromStop.orEmpty() },
                leg.toStop?.let { it + if (leg.arrivesAtMs > 0) " " + clock(leg.arrivesAtMs) else "" }
            ).joinToString(" → ")
            Text(stringResource(R.string.journey_next_leg, leg.ref.line, times), color = on.copy(alpha = 0.9f),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** What the live card says; the home card and the widget both show it, so they always match (EM-0025). */
data class FollowSummary(
    val countdown: String,
    /** "until it leaves <stop>" / "to <next stop>" */
    val caption: String,
    val delay: String?,
    val veryLate: Boolean,
    /** Stops the bus still has to go to reach yours (0 once it's there). */
    val stopsAway: Int,
    /** Your part of the line: hops between your stop and where you get off, and the bus's place on it. */
    val hops: Int,
    val position: Float,
    val from: String,
    val to: String,
    /** EM-0119: "rail", "tram", "bus"…, for the pictogram on the track and "The train is 2 stops away". */
    val kind: String = "bus",
    /** 2.20: the platform where the rider gets on, before boarding ("" when unknown or on board). */
    val platform: String = ""
) {
    fun stopsAwayText(context: android.content.Context): String = context.resources.getQuantityString(when (kind) {
        "rail" -> R.plurals.follow_stops_away_train
        "tram" -> R.plurals.follow_stops_away_tram
        else -> R.plurals.follow_stops_away
    }, stopsAway, stopsAway)
}

fun followSummary(context: android.content.Context, view: FollowView, now: Long): FollowSummary {
    val p = view.progress
    val target = p.countdownMs
    val minutes = ceil((target - now) / 60_000.0).toInt()
    val delay = view.detail.delaySeconds?.let { Math.round(it / 60.0).toInt() }
    // EM-0107: nothing live known: how late the bus usually is, said as "Usually ~4 min late" (when the rider wants it),
    // never as "+4 min late". The times and the countdown stay the timetable's.
    val usual = view.detail.delaySeconds == null && view.detail.positionSource == com.ksjd.testem.live.PositionSource.Timetable &&
        com.ksjd.testem.CredentialsManager(context).getPredictShift()
    val usually = view.detail.history?.takeIf { usual }?.let { Format.history(context, it, it.now(view.detail)).substringBefore(" (") }
    val last = (view.detail.stops.size - 1).coerceAtLeast(1)
    val start = (p.boardingIndex ?: 0).coerceIn(0, last - 1)
    val end = (p.alightIndex ?: last).coerceIn(start + 1, last)
    return FollowSummary(
        countdown = when {
            minutes <= 0 -> context.getString(R.string.countdown_now)
            minutes > 90 -> Format.clock(target)
            else -> context.getString(R.string.countdown_minutes, minutes)
        },
        caption = if (p.onBoard && p.leavesAtMs != null && p.currentStopName != null) context.getString(R.string.follow_until_leaves, p.currentStopName)
            else if (p.onBoard) context.getString(R.string.follow_until_next, p.nextStopName ?: p.lastStopName)
            else context.getString(R.string.follow_until_departure, p.boardingStopName),
        delay = delay?.let { m ->
            when {
                m >= 1 -> context.getString(R.string.delay_late, m)
                m <= -1 -> context.getString(R.string.delay_early, -m)
                else -> context.getString(R.string.delay_on_time)
            }
        } ?: usually,
        veryLate = (delay ?: 0) >= 3,
        stopsAway = ceil(start - p.position).toInt().coerceAtLeast(0),
        hops = end - start,
        position = (p.position - start).coerceIn(0f, (end - start).toFloat()),
        from = p.boardingStopName,
        to = p.alightStopName ?: p.lastStopName,
        kind = lineKind(view.trip.ref.line, vehicle = view.detail.vehicle),
        platform = if (p.onBoard) "" else p.boardingIndex?.let { view.detail.stops.getOrNull(it)?.platform }.orEmpty().trim()
    )
}

/** A pulsing dot and "Live", or a still dot and "Timetable". */
@Composable
private fun LiveBadge(live: Boolean, on: Color) {
    val pulse = rememberInfiniteTransition(label = "live")
    val scale by pulse.animateFloat(1f, if (live) 2.2f else 1f, infiniteRepeatable(tween(1100), RepeatMode.Restart), label = "scale")
    val alpha by pulse.animateFloat(0.6f, if (live) 0f else 0.6f, infiniteRepeatable(tween(1100), RepeatMode.Restart), label = "alpha")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(18.dp)) {
            Box(Modifier.size(8.dp).scale(scale).clip(CircleShape).background(on.copy(alpha = alpha)))
            Box(Modifier.size(8.dp).clip(CircleShape).background(on))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(if (live) R.string.follow_live else R.string.follow_timetable).uppercase(),
            color = on, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun DelayPill(summary: FollowSummary, on: Color) {
    val text = summary.delay ?: return
    Box(Modifier.clip(RoundedCornerShape(50)).background(on.copy(alpha = if (summary.veryLate) 0.32f else 0.18f)).padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text(text, color = on, style = MaterialTheme.typography.labelLarge)
    }
}

/**
 * Your part of the line, from your stop to where you get off: a dot per stop and the bus moving smoothly
 * between updates. Before it reaches your stop it waits, faded, at the start, with how many stops away it is.
 */
@Composable
private fun RouteTrack(view: FollowView, on: Color, summary: FollowSummary) {
    val p = view.progress
    val last = (view.detail.stops.size - 1).coerceAtLeast(1)
    val start = (p.boardingIndex ?: 0).coerceIn(0, last - 1)
    val end = (p.alightIndex ?: last).coerceIn(start + 1, last)
    val hops = end - start
    val target = (p.position - start).coerceIn(0f, hops.toFloat())
    val position by animateFloatAsState(target, tween(1400, easing = FastOutSlowInEasing), label = "bus")
    val away = kotlin.math.ceil(start - p.position).toInt()
    if (away > 0) {
        Text(summary.copy(stopsAway = away).stopsAwayText(androidx.compose.ui.platform.LocalContext.current),
            color = on.copy(alpha = 0.9f), style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
    }
    val halo = rememberInfiniteTransition(label = "halo")
    val ring by halo.animateFloat(1f, if (view.live) 1.6f else 1f, infiniteRepeatable(tween(1400), RepeatMode.Restart), label = "ring")
    val ringAlpha by halo.animateFloat(if (view.live) 0.45f else 0f, 0f, infiniteRepeatable(tween(1400), RepeatMode.Restart), label = "ringAlpha")
    BoxWithConstraints(Modifier.fillMaxWidth().height(34.dp), contentAlignment = Alignment.CenterStart) {
        val marker = 30.dp
        val trackWidth = maxWidth - marker
        Canvas(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = marker / 2)) {
            val y = size.height / 2
            val x = { i: Float -> i / hops * size.width }
            drawLine(on.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), 5.dp.toPx(), StrokeCap.Round)
            drawLine(on.copy(alpha = 0.85f), Offset(0f, y), Offset(x(position), y), 5.dp.toPx(), StrokeCap.Round)  // ridden
            if (hops <= 40) for (i in 0..hops) drawCircle(on.copy(alpha = 0.6f), 2.dp.toPx(), Offset(x(i.toFloat()), y))
            listOf(0f, hops.toFloat()).forEach {
                drawCircle(on, 6.dp.toPx(), Offset(x(it), y))
                drawCircle(Color.Black.copy(alpha = 0.15f), 3.dp.toPx(), Offset(x(it), y))
            }
        }
        Box(Modifier.offset(x = trackWidth * (position / hops)).size(marker).then(if (away > 0) Modifier.alpha(0.6f) else Modifier),
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(marker).scale(ring).clip(CircleShape).background(on.copy(alpha = ringAlpha)))
            Box(Modifier.size(marker).clip(CircleShape).background(on), contentAlignment = Alignment.Center) {
                Icon(kindIcon(summary.kind), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            }
        }
    }
}
