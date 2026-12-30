package app.tracklap.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.tracklap.TrackMap
import app.tracklap.net.Api
import app.tracklap.net.num
import app.tracklap.net.objects
import java.io.File
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The pit wall's arithmetic, apart from drawing, so it can be tested. */
object Pit {
    /** A reading is old after this long: the phone has lost signal, or stopped. */
    const val STALE = 8000L

    /** Carry a reading on by at most this much, so a dot never runs far from where it was last seen. */
    private const val CARRY = 3000L

    /** Distance round the line at each point, from the first; the last entry is the whole lap. */
    fun distances(x: FloatArray, y: FloatArray): DoubleArray {
        val d = DoubleArray(x.size + 1)
        for (i in x.indices) {
            val j = (i + 1) % x.size
            d[i + 1] = d[i] + hypot((x[j] - x[i]).toDouble(), (y[j] - y[i]).toDouble())
        }
        return d
    }

    /** The point [f] of the way round a closed line (0 at the first point, which is the finish line). */
    fun at(x: FloatArray, y: FloatArray, d: DoubleArray, f: Double): Pair<Float, Float> {
        val s = f.mod(1.0) * d.last()
        var lo = 0
        var hi = x.size
        while (hi - lo > 1) { // the last point at or before s
            val m = (lo + hi) / 2
            if (d[m] <= s) lo = m else hi = m
        }
        val j = (lo + 1) % x.size
        val k = ((s - d[lo]) / (d[lo + 1] - d[lo]).coerceAtLeast(1e-9)).toFloat()
        return x[lo] + (x[j] - x[lo]) * k to y[lo] + (y[j] - y[lo]) * k
    }

    /** Where a kart is now: the last reading, [ms] old, carried on at its speed (m/s) for at most a few seconds. */
    fun along(along: Double, speed: Double, ms: Long, length: Double) =
        (along + speed * min(ms, CARRY) / 1000.0 / length.coerceAtLeast(1.0)).mod(1.0)

    /** This lap so far: the reading's lap clock plus the time since, held still once the reading is old. */
    fun running(running: Double, ms: Long) = running + min(ms, STALE) / 1000.0

    /** Speeds read in km/h. */
    fun kmh(speed: Double) = (speed * 3.6).toInt()

    /** Signed, to the hundredth: "−0.31" is quicker than the best, "+0.42" slower. */
    fun delta(s: Double) = (if (s < 0) "−" else "+") + "%.2f".format(Locale.US, kotlin.math.abs(s))
}

/** One driver on the pit wall: who, their colour (fixed for the session) and their latest reading. */
private class Car(val id: String, val name: String, val colour: Color, val live: JSONObject?, val got: Long, val best: Double?)

/**
 * The pit wall: every driver in the session live, about once a second. The track with a dot for each kart, and a timing row for each driver:
 * the lap clock running, speed, the gap to their best at this point of the lap, last and best laps.
 */
@Composable
fun PitWall(session: JSONObject) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val id = session.getString("id")
    val trackId = session.getString("trackId")
    var map by remember(trackId) { mutableStateOf<TrackMap?>(null) }
    LaunchedEffect(trackId) {
        map =
            withContext(Dispatchers.IO) {
                runCatching {
                        val f = File(ctx.cacheDir, "pit-$trackId.json")
                        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 3_600_000) f.writeText(api.trackMap(trackId))
                        TrackMap(f)
                    }
                    .getOrNull()
            }
    }
    var live by remember(id) { mutableStateOf(JSONObject()) }
    var got by remember(id) { mutableLongStateOf(0L) }
    var lost by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        while (isActive) {
            runCatching { api.liveTiming(id) }
                .onSuccess {
                    live = it
                    got = System.currentTimeMillis()
                    lost = false
                }
                .onFailure { lost = true }
            delay(1000)
        }
    }
    // a clock for the dots and lap clocks to move between readings
    val now by produceState(System.currentTimeMillis()) {
        while (isActive) withFrameMillis { value = System.currentTimeMillis() }
    }
    // colours follow the driver, in the order they joined, so a change of order never repaints anyone
    val riders = session.getJSONArray("riders").objects().sortedBy { it.optString("joinedAt") }
    val cars =
        riders.mapIndexed { i, r ->
            Car(
                r.optString("userId"),
                r.optString("name"),
                Ax.racer[i % Ax.racer.size],
                live.optJSONObject(r.optString("userId")),
                got,
                r.num("bestLap"),
            )
        }
    fun age(c: Car) = (c.live?.optLong("age") ?: 0L) + (now - c.got)
    val onTrack = cars.filter { it.live != null && age(it) < Pit.STALE }
    Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Panel(padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Overline("Pit wall", Ax.Amber)
                Spacer(Modifier.weight(1f))
                when {
                    lost -> Pill("RECONNECTING", Ax.Amber, dot = true)
                    onTrack.isNotEmpty() -> Pill("${onTrack.size} ON TRACK", Ax.Mint, dot = true)
                    else -> Pill("WAITING FOR DRIVERS", Ax.Fog)
                }
            }
            Spacer(Modifier.height(10.dp))
            val m = map
            if (m == null) Box(Modifier.fillMaxWidth().aspectRatio(4 / 3f), contentAlignment = Alignment.Center) { Text("Loading the track…", color = Ax.Fog) }
            else LiveMap(m, cars.mapNotNull { c -> c.live?.let { l -> Triple(c, l, age(c)) } })
            if (onTrack.isEmpty())
                Text(
                    "Drivers appear here as they cross the finish line with Axiom ready. Each phone sends its timing about once a second.",
                    color = Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
        }
        // practice order: quickest lap first, then who is driving
        cars
            .sortedWith(compareBy<Car>({ bestOf(it) == null }, { bestOf(it) ?: 0.0 }, { if (it.live != null) 0 else 1 }))
            .forEachIndexed { i, c -> TimingRow(i + 1, c, age(c)) }
    }
}

private fun bestOf(c: Car): Double? = listOfNotNull(c.best, c.live?.num("best")).minOrNull()

@Composable
private fun LiveMap(m: TrackMap, cars: List<Triple<Car, JSONObject, Long>>) {
    val d = remember(m) { Pit.distances(m.x, m.y) }
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(0f, 1f, infiniteRepeatable(tween(1400)), label = "p")
    Canvas(Modifier.fillMaxWidth().aspectRatio(4 / 3f)) {
        val pad = 14.dp.toPx()
        val x0 = m.x.min()
        val x1 = m.x.max()
        val y0 = m.y.min()
        val y1 = m.y.max()
        val k = min((size.width - 2 * pad) / (x1 - x0 + 10), (size.height - 2 * pad) / (y1 - y0 + 10))
        fun p(x: Float, y: Float) = Offset(size.width / 2 + (x - (x0 + x1) / 2) * k, size.height / 2 - (y - (y0 + y1) / 2) * k)
        val road = Path().apply { fillType = PathFillType.EvenOdd }
        for (side in listOf(1f, -1f)) {
            for (i in m.x.indices) {
                val (x, y) = m.edge(i, side * m.half[i])
                val o = p(x, y)
                if (i == 0) road.moveTo(o.x, o.y) else road.lineTo(o.x, o.y)
            }
            road.close()
        }
        drawPath(road, Color(0xFF2A303A), style = Fill)
        drawPath(road, Color(0x55AAB2BD), style = Stroke(1.dp.toPx()))
        val (a, b) = m.edge(0, m.half[0] + 2) to m.edge(0, -m.half[0] - 2)
        drawLine(Color.White, p(a.first, a.second), p(b.first, b.second), 3.dp.toPx(), StrokeCap.Round)
        for ((c, l, age) in cars) {
            if (l.isNull("along")) continue
            val stale = age >= Pit.STALE
            val f = if (stale) l.getDouble("along") else Pit.along(l.getDouble("along"), l.optDouble("speed", 0.0), age, m.length)
            val (x, y) = Pit.at(m.x, m.y, d, f)
            val o = p(x, y)
            val r = 7.dp.toPx()
            if (!stale) drawCircle(c.colour.copy(alpha = .35f * (1 - pulse)), r * (1 + 1.6f * pulse), o)
            drawCircle(Color(0xFF0B0D12), r + 2.dp.toPx(), o) // a ring of the surface, so touching dots stay apart
            drawCircle(if (stale) c.colour.copy(alpha = .35f) else c.colour, r, o)
        }
    }
}

@Composable
private fun TimingRow(pos: Int, c: Car, age: Long) {
    val l = c.live
    val stale = l == null || age >= Pit.STALE
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).glass(RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$pos", style = MaterialTheme.typography.titleMedium.merge(Tabular), color = if (pos == 1) Ax.Amber else Ax.Fog, modifier = Modifier.width(22.dp))
        Box(Modifier.size(10.dp).clip(CircleShape).background(c.colour))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(
                when {
                    l == null -> "Not on track yet"
                    stale -> "No signal · last seen ${age / 1000} s ago"
                    l.isNull("running") -> "Out lap · ${Pit.kmh(l.optDouble("speed", 0.0))} km/h"
                    else -> "Lap ${l.optInt("lap")} · ${Pit.kmh(l.optDouble("speed", 0.0))} km/h"
                },
                color = if (stale && l != null) Ax.Amber else Ax.Fog,
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Last ${lap(l?.num("last"))}", color = Ax.Fog, style = MaterialTheme.typography.bodySmall.merge(Tabular))
                Text("Best ${lap(bestOf(c))}", color = Ax.Mist, style = MaterialTheme.typography.bodySmall.merge(Tabular))
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            val running = l?.num("running")
            Text(
                if (running == null || stale) "–" else lap(Pit.running(running, age)).dropLast(1),
                style = MaterialTheme.typography.headlineSmall.merge(Tabular).copy(fontWeight = FontWeight.SemiBold),
                color = if (stale) Ax.Fog else Ax.Mist,
            )
            l?.num("delta")?.takeIf { !stale }?.let {
                Text(Pit.delta(it), color = if (it < 0) Ax.Mint else Ax.Rose, style = MaterialTheme.typography.titleSmall.merge(Tabular))
            }
        }
    }
}
