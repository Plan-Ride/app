package com.ksjd.testem.hub

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.ksjd.testem.BuildConfig
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Delay for one intercity bus, pooled from riders who opted in. */
data class CommunityDelay(
    val delaySeconds: Int,
    val reporters: Int,
    val updatedAtMs: Long,
    val lastStopName: String?,
    /** "gps" when fresh reports come from riders' phones on the bus, else "riders" (taps). */
    val source: String = "riders"
) {
    val isFreshGps: Boolean get() = source == "gps" && System.currentTimeMillis() - updatedAtMs < 3 * 60_000L
}

/** A service notice written in emHUB (a detour, a strike): titles and texts in Slovak and English, the lines and stops it's about. */
data class ServiceNotice(val id: Int, val warning: Boolean, val titleSk: String, val titleEn: String, val bodySk: String, val bodyEn: String,
                         val lines: List<String>, val stops: List<String>)

/** 2.17.0: how full a bus is from a rider on it: 1 seats free, 2 standing, 3 full; [minutesAgo] since the report. */
data class Crowd(val level: Int, val minutesAgo: Int)

/** How late this trip usually is: its last [runs] on the same kind of day ([dayType]). */
data class TripHistory(
    val delaySeconds: Int,
    val runs: Int,
    /** Runs at least 2 min late. */
    val lateRuns: Int,
    /** "workday", "saturday" or "sunday". */
    val dayType: String,
    /** 2.17.2: how late it usually is at each stop (index = stop number); null from an older emHUB. */
    val byStop: List<Int>? = null,
    /** 2.20 (emHUB 2.14): today is rainy and these are the rainy runs. */
    val rain: Boolean = false
) {
    /** How late it usually is at stop [i]: that stop's own, else the whole trip's. */
    fun atStop(i: Int): Int = byStop?.takeIf { it.isNotEmpty() }?.let { it[i.coerceIn(0, it.lastIndex)] } ?: delaySeconds

    /** Where the bus is by the timetable at [nowMs]: between two stops, the average of what they usually are. */
    fun now(detail: com.ksjd.testem.live.TripDetail, nowMs: Long = System.currentTimeMillis()): Int {
        val k = detail.stops.indexOfLast { it.scheduledMs <= nowMs }
        return when {
            k < 0 -> atStop(0)
            k >= detail.stops.lastIndex -> atStop(detail.stops.lastIndex)
            else -> (atStop(k) + atStop(k + 1)) / 2
        }
    }
}

data class BugReport(
    val category: String,
    val title: String,
    val description: String,
    val name: String,
    val email: String,
    val device: String,
    val logs: String,
    /** "bug" or "feature" (a suggestion; emhub lists them separately). */
    val kind: String = "bug",
    /** Base64 JPEGs, at most 3 (emhub rejects anything else). */
    val images: List<String> = emptyList(),
    /** "android", or "wearos" for a report started on the watch (its logs came through the phone). */
    val platform: String = "android",
    val appVersion: String = BuildConfig.VERSION_NAME,
    /** The app's language ("sk", "en"): emHUB writes to the reporter in it. */
    val language: String = java.util.Locale.getDefault().language,
    /** One MP4 or MOV, at most 50 MB (emHUB blanks where it was filmed); streamed, never held in memory. */
    val video: java.io.File? = null
)

/** emHUB answered, with an error (unlike a missing connection, which is a plain IOException). */
class HubHttpException(message: String) : IOException(message)

/** emhub: timetables (planner, other carriers, stop lists), bug reports and community bus delays. */
object HubClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS) // a report with photos on slow mobile data
        .addNetworkInterceptor(HubClock.interceptor) // emHUB's time in every answer: the phone's clock may be off
        .build()
    private val JSON = "application/json; charset=utf-8".toMediaType()
    /** Share sockets stay open for a whole ride: no read timeout, our own pings keep the connection alive. */
    private val wsClient by lazy { client.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(25, TimeUnit.SECONDS).build() }

    val isConfigured: Boolean get() = BuildConfig.HUB_APP_KEY.isNotBlank()

    /** Returns the bug code, e.g. "EM-0042". */
    suspend fun submitBug(report: BugReport): String = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("kind", report.kind)
            addProperty("category", report.category)
            addProperty("title", report.title)
            addProperty("description", report.description)
            addProperty("name", report.name)
            addProperty("email", report.email)
            addProperty("platform", report.platform)
            addProperty("appVersion", report.appVersion)
            addProperty("versionCode", BuildConfig.VERSION_CODE)
            addProperty("language", report.language)
            addProperty("device", report.device)
            addProperty("logs", report.logs)
            addProperty("consent", true)
            add("images", JsonArray().apply { report.images.forEach(::add) })
        }
        val video = report.video
        if (video == null || com.ksjd.testem.Demo.on) return@withContext post("bugs", body).get("code").asString
        // The JSON as usual, its last field the video in base64 written straight from the file: a 50 MB video would
        // otherwise sit in memory three times over (bytes, base64, JSON). Content-Length is known: emHUB needs it.
        val head = body.toString().dropLast(1).toByteArray(Charsets.UTF_8) + ",\"video\":\"".toByteArray()
        val tail = "\"}".toByteArray()
        val encoded = (video.length() + 2) / 3 * 4
        val streamed = object : okhttp3.RequestBody() {
            override fun contentType() = JSON
            override fun contentLength() = head.size + encoded + tail.size
            override fun writeTo(sink: okio.BufferedSink) {
                sink.write(head)
                // Base64OutputStream closes what it wraps: the sink must stay open for the tail.
                val keepOpen = object : java.io.FilterOutputStream(sink.outputStream()) { override fun close() = flush() }
                android.util.Base64OutputStream(keepOpen, android.util.Base64.NO_WRAP).use { out -> video.inputStream().use { it.copyTo(out, 64 * 1024) } }
                sink.write(tail)
            }
        }
        val request = Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/bugs").post(streamed)
            .header("X-App-Key", BuildConfig.HUB_APP_KEY).header("X-App-Version", "android ${BuildConfig.VERSION_NAME}").build()
        // Up to 67 MB on mobile data: minutes, not the usual minute.
        client.newBuilder().writeTimeout(10, TimeUnit.MINUTES).readTimeout(2, TimeUnit.MINUTES).build().newCall(request).execute().use { response ->
            val json = runCatching { JsonParser.parseString(response.body?.string().orEmpty()).asJsonObject }.getOrNull() ?: JsonObject()
            if (!response.isSuccessful) throw IOException(json.get("error")?.asString ?: "HTTP ${response.code}")
            json.get("code").asString
        }
    }

    suspend fun reportPosition(
        tripKey: String,
        line: String,
        stopIndex: Int,
        stopName: String,
        scheduledMs: Long,
        reporter: String,
        kind: String = "position",
        /** When it happened ([HubClock]): a report sent later, or kept while there was no data, keeps its moment. */
        observedAt: Long = HubClock.now()
    ): CommunityDelay? = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("tripKey", tripKey)
            addProperty("line", line)
            addProperty("stopIndex", stopIndex)
            addProperty("stopName", stopName)
            addProperty("scheduledMs", scheduledMs)
            addProperty("reporter", reporter)
            addProperty("platform", "android")
            // "arrival": the bus reached the rider's stop (early counts as on time, it waits);
            // "position": a tap; "gps": the rider's phone on the bus (only the stop is sent).
            addProperty("kind", kind)
            stamp(observedAt)
        }
        val answer = try {
            sendReport(body)
        } catch (e: HubHttpException) {
            throw e // emHUB refused it: sending it again won't help
        } catch (e: IOException) {
            keep("community/reports", body) // no data: kept, sent with its moment when there is
            throw e
        }
        sendKept()
        parseDelay(answer)
    }

    // ---- reports kept while there is no data (R 842: 17 min without data, then the delay was measured on arrival)

    private var keptFile: java.io.File? = null
    private val keptLock = kotlinx.coroutines.sync.Mutex()
    private const val KEPT_MAX = 2_000
    private const val KEPT_MAX_AGE_MS = 12 * 3_600_000L

    /** At the app's start: where kept reports live, and the ones from last time sent if there is data now. */
    fun init(context: android.content.Context) {
        HubClock.init(context)
        keptFile = java.io.File(context.filesDir, "kept-reports.jsonl")
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)
        scope.launch { runCatching { sendKept() } }
        // Data back (also after the ride, following ended): what was measured without it goes to emHUB.
        runCatching {
            context.getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
                object : android.net.ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: android.net.Network) {
                        scope.launch { runCatching { sendKept() } }
                    }
                })
        }
    }

    /** When a report was seen, for its age when it is sent: the time, and the phone's stopwatch then (a clock change doesn't move it). */
    private fun JsonObject.stamp(observedAt: Long) {
        val (elapsed, boot) = HubClock.stamp(observedAt)
        addProperty("observedAt", observedAt)
        addProperty("_elapsed", elapsed)
        addProperty("_boot", boot)
    }

    /**
     * emHUB measures the delay at the report's moment by its own clock: it gets the report's age, never the phone's time.
     * The age is by the phone's stopwatch: a phone that drifted without signal gets its clock set right when the signal is
     * back, just before kept reports go, and by the clock they were minutes off.
     */
    private fun sendReport(body: JsonObject): JsonObject {
        val sent = body.deepCopy()
        val path = sent.remove("_path")?.asString ?: "community/reports"
        val at = sent.remove("observedAt")?.asLong ?: HubClock.now()
        val elapsed = sent.remove("_elapsed")?.asLong
        val boot = sent.remove("_boot")?.asInt
        sent.addProperty("ageMs", HubClock.ageMs(at, elapsed, boot))
        return post(path, sent)
    }

    private suspend fun keep(path: String, body: JsonObject) = keptLock.withLock {
        val file = keptFile ?: return@withLock
        runCatching {
            file.appendText(body.deepCopy().apply { addProperty("_path", path) }.toString() + "\n")
            val lines = file.readLines()
            if (lines.size > KEPT_MAX) file.writeText(lines.takeLast(KEPT_MAX).joinToString("\n", postfix = "\n"))
        }
    }

    /** The kept reports, oldest first, until one can't go (still no data); too old ones and refused ones are dropped. */
    private suspend fun sendKept() {
        val file = keptFile ?: return
        if (!keptLock.tryLock()) return // another call is sending them
        try {
            val lines = runCatching { file.readLines() }.getOrDefault(emptyList()).filter { it.isNotBlank() }
            if (lines.isEmpty()) return
            var sent = 0
            for (line in lines) {
                val body = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull()
                val at = body?.get("observedAt")?.asLong ?: 0L
                if (body != null && HubClock.ageMs(at, body.get("_elapsed")?.asLong, body.get("_boot")?.asInt) <= KEPT_MAX_AGE_MS) {
                    try {
                        sendReport(body)
                    } catch (e: HubHttpException) {
                        // refused: dropped
                    } catch (e: IOException) {
                        break
                    }
                }
                sent++
            }
            runCatching { file.writeText(lines.drop(sent).joinToString("") { it + "\n" }) }
            if (sent > 0) Log.i("HubClient", "sent $sent kept report(s), ${lines.size - sent} still kept")
        } finally {
            keptLock.unlock()
        }
    }

    /** Live pooled delay and the trip's history, either may be null. */
    suspend fun communityDelay(tripKey: String): Triple<CommunityDelay?, TripHistory?, Crowd?> = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.HUB_URL}/api/v1/community/delay".toHttpUrl().newBuilder()
            .addQueryParameter("trip", tripKey).build()
        val root = execute(Request.Builder().url(url).get())
        val h = root.get("history")?.takeIf { it.isJsonObject }?.asJsonObject
        Triple(parseDelay(root), h?.let {
            TripHistory(it.get("delaySeconds").asInt, it.get("runs").asInt, it.get("lateRuns").asInt, it.get("dayType").asString,
                it.getAsJsonArray("byStop")?.map { d -> d.asInt }, it.get("rain")?.takeIf { r -> r.isJsonPrimitive }?.asBoolean ?: false)
        }, crowd(root))
    }

    private fun crowd(root: JsonObject): Crowd? = root.get("crowd")?.takeIf { it.isJsonObject }?.asJsonObject?.let {
        Crowd(it.get("level").asInt, it.get("minutesAgo").asInt)
    }

    /** 2.17.0: how full the bus is, from a rider on it; returns what others see now. */
    suspend fun reportCrowd(tripKey: String, reporter: String, level: Int, observedAt: Long = HubClock.now()): Crowd? = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("tripKey", tripKey); addProperty("reporter", reporter); addProperty("level", level)
            addProperty("_path", "community/crowd"); stamp(observedAt)
        }
        val answer = try {
            sendReport(body)
        } catch (e: HubHttpException) {
            throw e
        } catch (e: IOException) {
            // no data: kept like the delays, sent with its moment later; the rider sees their own tap meanwhile
            keep("community/crowd", body)
            return@withContext Crowd(level, 0)
        }
        sendKept()
        crowd(answer)
    }

    /** GET /api/v1/timetable/[path] (stops, departures, trip, plan); blocking, call off the main thread. */
    fun timetable(path: String, params: Map<String, String>): JsonObject {
        val url = "${BuildConfig.HUB_URL}/api/v1/timetable/$path".toHttpUrl().newBuilder().apply {
            (com.ksjd.testem.TransportModes.params(path) + params).forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        return execute(Request.Builder().url(url).get())
    }

    /**
     * 2.19.0: emHUB's signed packets for [lat], [lon], to broadcast to phones without data: the live buses around, and
     * the nearest stop's departures with its notices (null when no stop is near).
     */
    suspend fun p2pPack(lat: Double, lon: Double): Pair<ByteArray, ByteArray?> = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.HUB_URL}/api/v1/p2p/pack".toHttpUrl().newBuilder()
            .addQueryParameter("lat", "%.3f".format(java.util.Locale.ROOT, lat)).addQueryParameter("lon", "%.3f".format(java.util.Locale.ROOT, lon)).build()
        val answer = execute(Request.Builder().url(url).get())
        fun bytes(key: String) = answer.get(key)?.takeUnless { it.isJsonNull }?.asString
            ?.let { okio.ByteString.Companion.run { it.decodeBase64() }?.toByteArray() }
        bytes("wire")!! to bytes("board")
    }

    /** 2.19.0: emHUB's signed boards for stops a phone without data asked for (their codes only), to broadcast as answers. */
    suspend fun p2pBoards(codes: List<Int>, lat: Double, lon: Double): List<ByteArray> = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.HUB_URL}/api/v1/p2p/boards".toHttpUrl().newBuilder()
            .addQueryParameter("codes", codes.take(3).joinToString(",") { "%06x".format(it) })
            .addQueryParameter("lat", "%.3f".format(java.util.Locale.ROOT, lat)).addQueryParameter("lon", "%.3f".format(java.util.Locale.ROOT, lon)).build()
        execute(Request.Builder().url(url).get()).getAsJsonArray("boards")
            ?.mapNotNull { okio.ByteString.Companion.run { it.asString.decodeBase64() }?.toByteArray() }.orEmpty()
    }

    /** 2.18.0: opens the connection to emHUB ahead of the first search; on mobile data that is most of the wait. */
    fun warm() {
        runCatching { client.newCall(Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/health").head().build()).execute().close() }
    }

    /** 2.17.0: a large timetable answer (an offline region) streamed straight into [target]. */
    fun timetableToFile(path: String, params: Map<String, String>, target: java.io.File) {
        val url = "${BuildConfig.HUB_URL}/api/v1/timetable/$path".toHttpUrl().newBuilder().apply {
            (com.ksjd.testem.TransportModes.params(path) + params).forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        client.newCall(Request.Builder().url(url).header("X-App-Key", BuildConfig.HUB_APP_KEY)
            .header("X-App-Version", "android ${BuildConfig.VERSION_NAME}").get().build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            target.outputStream().use { out -> response.body!!.byteStream().copyTo(out) }
        }
    }

    // ------------------------------------------------------------ one-time share codes (hub: Shares)

    data class ShareCode(val id: String, val code: String, val token: String, val expiresAtMs: Long)
    data class ShareState(val status: String, val name: String, val position: SharedPosition? = null)
    /** Where the other side of a share last was (epoch ms). */
    data class SharedPosition(val lat: Double, val lon: Double, val accuracy: Int, val atMs: Long)

    private fun position(json: JsonObject): SharedPosition? = json.get("position")?.takeIf { it.isJsonObject }?.asJsonObject?.let {
        SharedPosition(it.get("lat").asDouble, it.get("lon").asDouble, it.get("accuracy")?.asInt ?: 0, it.get("at").asLong * 1000)
    }

    private fun positionBody(token: String, lat: Double, lon: Double, accuracy: Int) = JsonObject().apply {
        addProperty("token", token); addProperty("lat", lat); addProperty("lon", lon); addProperty("accuracy", accuracy)
    }

    /** The sharer's position to the one it was shared with; returns theirs, if they send it. */
    suspend fun sendSharePosition(id: String, token: String, lat: Double, lon: Double, accuracy: Int): SharedPosition? = withContext(Dispatchers.IO) {
        position(post("shares/$id/position", positionBody(token, lat, lon, accuracy)))
    }

    /** The other way: the one who entered the code sends theirs (their choice); returns the sharer's. */
    suspend fun sendClaimPosition(claimId: String, token: String, lat: Double, lon: Double, accuracy: Int): SharedPosition? = withContext(Dispatchers.IO) {
        position(post("shares/claim/$claimId/position", positionBody(token, lat, lon, accuracy)))
    }
    data class ShareClaim(val claimId: String, val token: String, val label: String)

    /** A 6-digit code for [trip] (ShareTrip's payload); [label] is what the other side sees before accepting is answered. */
    suspend fun createShare(trip: String, label: String): ShareCode = withContext(Dispatchers.IO) {
        val json = post("shares", JsonObject().apply { addProperty("trip", trip); addProperty("label", label) })
        ShareCode(json.get("id").asString, json.get("code").asString, json.get("token").asString, json.get("expiresAt").asLong * 1000)
    }

    /** The sharer asks: "waiting", "asked" (someone entered the code: [ShareState.name]), "accepted", "declined", "expired", "cancelled". */
    suspend fun shareState(id: String, token: String): ShareState = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.HUB_URL}/api/v1/shares/$id".toHttpUrl().newBuilder().addQueryParameter("token", token).build()
        val json = execute(Request.Builder().url(url).get())
        ShareState(json.get("status").asString, json.get("name")?.asString.orEmpty(), position(json))
    }

    /** [action]: "accept", "decline" or "cancel". */
    suspend fun answerShare(id: String, token: String, action: String) = withContext(Dispatchers.IO) {
        post("shares/$id/$action", JsonObject().apply { addProperty("token", token) })
    }

    suspend fun claimShare(code: String, name: String): ShareClaim = withContext(Dispatchers.IO) {
        val json = post("shares/claim", JsonObject().apply { addProperty("code", code); addProperty("name", name) })
        ShareClaim(json.get("claimId").asString, json.get("token").asString, json.get("label")?.asString.orEmpty())
    }

    /** The one who entered the code asks: the status, and the bus once the sharer accepted. */
    suspend fun claimState(claimId: String, token: String): Pair<String, String?> = claimDetails(claimId, token).let { it.first to it.second }

    /** Status, the bus (once accepted) and the sharer's last position. */
    suspend fun claimDetails(claimId: String, token: String): Triple<String, String?, SharedPosition?> = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.HUB_URL}/api/v1/shares/claim/$claimId".toHttpUrl().newBuilder().addQueryParameter("token", token).build()
        val json = execute(Request.Builder().url(url).get())
        Triple(json.get("status").asString, json.get("trip")?.takeIf { it.isJsonPrimitive }?.asString, position(json))
    }

    /**
     * One side of a share over a WebSocket (emhub's /shares/live): status news and the other side's positions come as
     * they happen; [send] our position. Reconnects by itself (2 s, 4 s … up to 30 s) until [close].
     */
    class ShareSocket(
        private val side: String,
        private val id: String,
        private val token: String,
        private val onStatus: (status: String, name: String, trip: String?) -> Unit,
        private val onPosition: (SharedPosition) -> Unit
    ) {
        @Volatile private var socket: okhttp3.WebSocket? = null
        @Volatile private var closed = false
        private var backoffMs = 2_000L

        fun open(): ShareSocket {
            val base = BuildConfig.HUB_URL.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
            val url = "$base/api/v1/shares/live?side=$side&id=$id&token=$token"
            socket = wsClient.newWebSocket(Request.Builder().url(url).build(), object : okhttp3.WebSocketListener() {
                override fun onOpen(webSocket: okhttp3.WebSocket, response: okhttp3.Response) { backoffMs = 2_000L }
                override fun onMessage(webSocket: okhttp3.WebSocket, text: String) {
                    val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
                    when (json.get("type")?.asString) {
                        "status" -> onStatus(json.get("status").asString, json.get("name")?.asString.orEmpty(),
                            json.get("trip")?.takeIf { it.isJsonPrimitive }?.asString)
                        "position" -> position(json)?.let(onPosition)
                    }
                }
                override fun onFailure(webSocket: okhttp3.WebSocket, t: Throwable, response: okhttp3.Response?) = retry()
                override fun onClosed(webSocket: okhttp3.WebSocket, code: Int, reason: String) = retry()
            })
            return this
        }

        private fun retry() {
            if (closed) return
            val wait = backoffMs
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            java.util.Timer().schedule(object : java.util.TimerTask() { override fun run() { if (!closed) open() } }, wait)
        }

        fun send(lat: Double, lon: Double, accuracy: Int) {
            socket?.send(JsonObject().apply {
                addProperty("type", "position"); addProperty("lat", lat); addProperty("lon", lon); addProperty("accuracy", accuracy)
            }.toString())
        }

        fun close() {
            closed = true
            socket?.close(1000, null)
        }
    }

    private fun parseDelay(root: JsonObject): CommunityDelay? {
        val d = root.get("delay")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        return CommunityDelay(
            delaySeconds = d.get("delaySeconds").asInt,
            reporters = d.get("reporters").asInt,
            updatedAtMs = d.get("updatedAt").asLong,
            lastStopName = d.get("lastStopName")?.takeIf { it.isJsonPrimitive }?.asString,
            source = d.get("source")?.takeIf { it.isJsonPrimitive }?.asString ?: "riders"
        )
    }

    /** The service notices showing now (emHUB's Notices page). */
    /** 2.18.0: the carriers' price lists as emHUB keeps them (see Fares), as the JSON it sends. */
    suspend fun fares(): String = withContext(Dispatchers.IO) {
        execute(Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/fares").get()).toString()
    }

    /** IDS BBSK: the zones permitted between two zones (a Časovka's); blocking, call off the main thread. */
    fun idsZones(a: Int, b: Int): List<Int> =
        execute(Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/fares/zones?a=$a&b=$b").get()).getAsJsonArray("zones").map { it.asInt }

    /** IDS BBSK's zones with their names, for picking a Časovka's (as on the e-shop). */
    suspend fun idsZoneNames(): List<Pair<Int, String>> = withContext(Dispatchers.IO) {
        execute(Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/fares/zones").get()).getAsJsonArray("zones")
            .map { it.asJsonArray.let { z -> z[0].asInt to z[1].asString } }
    }

    suspend fun notices(): List<ServiceNotice> = withContext(Dispatchers.IO) {
        val root = execute(Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/notices").get())
        root.getAsJsonArray("notices")?.map { it.asJsonObject }?.map { n ->
            fun str(k: String) = n.get(k)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            ServiceNotice(n.get("id").asInt, str("level") == "warning", str("title_sk"), str("title_en"), str("body_sk"), str("body_en"),
                n.getAsJsonArray("lines")?.map { it.asString }.orEmpty(), n.getAsJsonArray("stops")?.map { it.asString }.orEmpty())
        }.orEmpty()
    }

    /** 2.17.0: a missing connection or stop, or a problem at a stop, for an admin to approve (see SubmitDialog). */
    suspend fun submit(body: JsonObject): JsonObject = withContext(Dispatchers.IO) { post("submissions", body) }

    /** 2.17.0: a live arrival anyone can open in a browser ([url]); [token] lets only this phone update it. */
    data class EtaLink(val id: String, val token: String, val url: String)

    suspend fun createEta(stop: String): EtaLink = withContext(Dispatchers.IO) {
        post("eta", JsonObject().apply { addProperty("label", ""); addProperty("stop", stop) })
            .let { EtaLink(it.get("id").asString, it.get("token").asString, it.get("url").asString) }
    }

    suspend fun updateEta(link: EtaLink, arrivalMs: Long, delaySeconds: Int, line: String) = withContext(Dispatchers.IO) {
        runCatching {
            post("eta/${link.id}", JsonObject().apply {
                addProperty("token", link.token); addProperty("arrivalMs", arrivalMs); addProperty("delaySeconds", delaySeconds); addProperty("line", line)
            })
        }.isSuccess
    }

    suspend fun endEta(link: EtaLink) = withContext(Dispatchers.IO) {
        runCatching { post("eta/${link.id}/end", JsonObject().apply { addProperty("token", link.token) }) }
    }

    /** The demo build uploaded in emHUB's dashboard, for an open day phone to update itself (Demo.update). */
    fun demoApk(target: java.io.File) {
        client.newCall(Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/demo/apk").header("X-App-Key", BuildConfig.HUB_APP_KEY)
            .header("X-App-Version", "android ${BuildConfig.VERSION_NAME}").get().build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            target.outputStream().use { out -> response.body!!.byteStream().copyTo(out) }
        }
    }

    /** The open day demo phones' live line to emHUB (Demo.connect): the one thing they really send, past the demo's block. */
    fun demoSocket(device: String, listener: okhttp3.WebSocketListener): okhttp3.WebSocket {
        val base = BuildConfig.HUB_URL.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
        return wsClient.newWebSocket(Request.Builder().url("$base/api/v1/demo/live?id=$device")
            .header("X-App-Key", BuildConfig.HUB_APP_KEY).header("X-App-Version", "android ${BuildConfig.VERSION_NAME}").build(), listener)
    }

    private fun post(path: String, body: JsonObject): JsonObject =
        // The open day phone writes nothing to emHUB (reports, riders' delays, shares): a made-up answer that every caller reads.
        if (com.ksjd.testem.Demo.on) JsonObject().apply {
            addProperty("code", "EM-DEMO"); addProperty("id", "demo"); addProperty("token", "demo"); addProperty("claimId", "demo")
            addProperty("label", ""); addProperty("url", BuildConfig.HUB_URL); addProperty("expiresAt", System.currentTimeMillis() / 1000 + 600)
        } else execute(Request.Builder().url("${BuildConfig.HUB_URL}/api/v1/$path").post(body.toString().toRequestBody(JSON)))

    private fun execute(builder: Request.Builder): JsonObject {
        val request = builder.header("X-App-Key", BuildConfig.HUB_APP_KEY).header("X-App-Version", "android ${BuildConfig.VERSION_NAME}").build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: JsonObject()
            if (!response.isSuccessful) {
                throw HubHttpException(json.get("error")?.asString ?: "HTTP ${response.code}")
            }
            return json
        }
    }
}
