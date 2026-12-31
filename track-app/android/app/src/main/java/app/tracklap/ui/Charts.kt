package app.tracklap.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tracklap.TrackMap
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Slow to fast: cool sky, mint, warm amber, hot ember. */
val SpeedRamp = listOf(Color(0xFF60A5FA), Color(0xFF34D399), Color(0xFFFFB547), Color(0xFFFF5F2E))

/** Like a race line: hard braking red, lifting orange, coasting yellow, part throttle lime, full throttle green. */
val PedalRamp = listOf(Color(0xFFEF4444), Color(0xFFF97316), Color(0xFFFACC15), Color(0xFFA3E635), Color(0xFF22C55E))

/**
 * Brake and throttle as one number for [PedalRamp]: 0 is full braking, .5 coasting, 1 full throttle. From the engine's estimates
 * (which allow for drag, so full throttle at top speed still shows green), smoothed over [window] samples (0.7 s).
 */
fun pedals(throttle: FloatArray, brake: FloatArray, window: Int = 7): FloatArray {
    val n = throttle.size
    // the estimate is a share of the kart's top drive, so a driver flat out on a kart that is already quick reads about 0.6: green from there
    val v = FloatArray(n) { if (brake[it] > .05f) .5f - .5f * (brake[it] * 1.4f).coerceAtMost(1f) else .5f + .5f * (throttle[it] / .6f).coerceAtMost(1f) }
    return FloatArray(n) { i ->
        var s = 0f
        var k = 0
        for (j in (i - window / 2).coerceAtLeast(0)..(i + window / 2).coerceAtMost(n - 1)) {
            s += v[j]
            k++
        }
        s / k
    }
}

fun ramp(t: Float, colours: List<Color> = SpeedRamp): Color {
    val x = t.coerceIn(0f, 1f) * (colours.size - 1)
    val i = x.toInt().coerceAtMost(colours.size - 2)
    return lerp(colours[i], colours[i + 1], x - i)
}

/** Draws [p] in, once, the first time it is shown. */
@Composable
fun drawIn(key: Any?, ms: Int = 1400): Float {
    val a = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { a.animateTo(1f, tween(ms, easing = FastOutSlowInEasing)) }
    return a.value
}

/**
 * The track as a ribbon, with a driven line coloured by [value] (speed, by default), numbered turns, the finish line, and a dot at
 * [marker] (an index into the line).
 */
@Composable
fun TrackCanvas(
    map: TrackMap,
    modifier: Modifier = Modifier,
    lineX: FloatArray? = null,
    lineY: FloatArray? = null,
    value: FloatArray? = null,
    vmin: Float = 0f,
    vmax: Float = 1f,
    turns: List<Triple<Int, Double, Boolean>> = emptyList(), // number, distance from the finish (m), turns left
    marker: Int? = null,
    key: Any? = lineX,
    colours: List<Color> = SpeedRamp,
) {
    val p = drawIn(key)
    val text = rememberTextMeasurer()
    val label = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Ax.Mist)
    Canvas(modifier) {
        val pad = 18.dp.toPx()
        val x0 = map.x.min()
        val x1 = map.x.max()
        val y0 = map.y.min()
        val y1 = map.y.max()
        val k = min((size.width - 2 * pad) / (x1 - x0 + 10), (size.height - 2 * pad) / (y1 - y0 + 10))
        fun at(x: Float, y: Float) = Offset(size.width / 2 + (x - (x0 + x1) / 2) * k, size.height / 2 - (y - (y0 + y1) / 2) * k)
        val n = map.x.size
        val road = Path().apply { fillType = PathFillType.EvenOdd }
        for (side in listOf(1f, -1f)) {
            for (i in 0 until n) {
                val (x, y) = map.edge(i, side * map.half[i])
                val o = at(x, y)
                if (i == 0) road.moveTo(o.x, o.y) else road.lineTo(o.x, o.y)
            }
            road.close()
        }
        drawPath(road, Color.White.copy(alpha = .07f * min(1f, p * 3)))
        drawPath(road, Color.White.copy(alpha = .28f * min(1f, p * 3)), style = Stroke(1.dp.toPx()))
        // finish line
        val (a, b) = map.edge(0, map.half[0] + 1.5f) to map.edge(0, -map.half[0] - 1.5f)
        drawLine(Color.White, at(a.first, a.second), at(b.first, b.second), 3.dp.toPx(), StrokeCap.Round)
        // the driven line, drawn in, with a soft glow under it
        if (lineX != null && lineY != null && lineX.size > 1) {
            val m = (lineX.size * p).toInt().coerceIn(1, lineX.size)
            val span = (vmax - vmin).takeIf { it > 1e-3f } ?: 1f
            for (pass in 0..1) for (i in 1 until m) {
                val c = if (value != null) ramp((value[i] - vmin) / span, colours) else Ax.Ember
                drawLine(
                    if (pass == 0) c.copy(alpha = .22f) else c,
                    at(lineX[i - 1], lineY[i - 1]),
                    at(lineX[i], lineY[i]),
                    (if (pass == 0) 9.dp else 3.dp).toPx(),
                    StrokeCap.Round,
                )
            }
            marker?.takeIf { it in lineX.indices }?.let { i ->
                val o = at(lineX[i], lineY[i])
                drawCircle(Color.White.copy(alpha = .25f), 12.dp.toPx(), o)
                drawCircle(Color.White, 6.dp.toPx(), o)
            }
        } else if (p < 1f) {
            // no line: trace the centre once, for life
            val path = Path()
            val m = (n * p).toInt().coerceIn(1, n)
            for (i in 0 until m) at(map.x[i], map.y[i]).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) }
            drawPath(path, Ax.Ember, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        }
        // numbered turns, outside the bend
        for ((num, dist, left) in turns) {
            val i = ((dist / map.length) * n).toInt().mod(n)
            val (x, y) = map.edge(i, (if (left) -1 else 1) * (map.half[i] + 7f))
            val o = at(x, y)
            val r = 9.dp.toPx()
            drawCircle(Ax.Slate.copy(alpha = .92f * min(1f, p * 2)), r, o)
            drawCircle(Color.White.copy(alpha = .35f * min(1f, p * 2)), r, o, style = Stroke(1.dp.toPx()))
            val t = text.measure("$num", label)
            drawText(t, topLeft = Offset(o.x - t.size.width / 2f, o.y - t.size.height / 2f), alpha = min(1f, p * 2))
        }
    }
}

/** A legend strip for the speed colours. */
@Composable
fun RampLegend(lo: String, hi: String, modifier: Modifier = Modifier, colours: List<Color> = SpeedRamp, mid: String? = null) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(lo, color = Ax.Fog, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Brush.horizontalGradient(colours)), contentAlignment = Alignment.Center) {}
        mid?.let {
            Spacer(Modifier.width(8.dp))
            Text(it, color = Ax.Fog, style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.width(8.dp))
        Text(hi, color = Ax.Fog, style = MaterialTheme.typography.labelMedium)
    }

/**
 * Lap times as bars, quicker laps taller. Tap one to pick it. Very slow laps (out laps, in laps) are cut at the top so they do not
 * flatten the rest.
 */
@Composable
fun LapBars(times: List<Double>, best: Int, off: Set<Int>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, pit: Set<Int> = emptySet()) {
    if (times.isEmpty()) return
    val sorted = times.filterIndexed { i, _ -> i !in pit }.ifEmpty { times }.sorted()
    val median = sorted[sorted.size / 2]
    val fast = sorted.first()
    val slow = max(median * 1.08, fast + 1.0)
    val floor = fast - (slow - fast) * .35
    val p = drawIn(times, 900)
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        times.forEachIndexed { i, t ->
            // quicker is taller: height from how far under the slow mark it is
            val h = (((slow - t) / (slow - floor)).coerceIn(.1, 1.0) * p).toFloat()
            val cut = t > slow
            val sel = i == selected
            val h2 by animateFloatAsState(h, spring(dampingRatio = .7f), label = "bar")
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(38.dp).clickable { onSelect(i) }) {
                Box(Modifier.height(140.dp).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (i in pit) "Pit" else "%.1f".format(Locale.US, t),
                        color = if (i == best) Ax.Amber else if (sel) Ax.Mist else Ax.Fog,
                        style = MaterialTheme.typography.labelMedium.merge(Tabular),
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        Modifier.fillMaxWidth()
                            .fillMaxHeight(h2 * .82f)
                            .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp, bottomStart = 4.dp, bottomEnd = 4.dp))
                            .background(
                                when {
                                    i == best -> Brush.verticalGradient(listOf(Ax.Amber, Ax.Ember))
                                    i in off || cut -> SolidColor(Color.White.copy(alpha = .08f))
                                    else -> Brush.verticalGradient(listOf(Color.White.copy(alpha = .34f), Color.White.copy(alpha = .12f)))
                                }
                            )
                            .then(if (sel) Modifier.border(2.dp, Color.White, RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp, bottomStart = 4.dp, bottomEnd = 4.dp)) else Modifier)
                    )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("${i + 1}", color = if (sel) Ax.Mist else Ax.Fog, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** Speed through the lap against distance, with the best lap behind it. Drag across to scrub: [onScrub] gets the sample index. */
@Composable
fun SpeedTrace(
    dist: FloatArray,
    speed: FloatArray,
    refDist: FloatArray?,
    refSpeed: FloatArray?,
    turns: List<Pair<Int, Double>>,
    modifier: Modifier = Modifier,
    value: FloatArray? = null,
    colours: List<Color> = SpeedRamp,
    onScrub: (Int?) -> Unit,
) {
    val text = rememberTextMeasurer()
    val small = TextStyle(fontSize = 10.sp, color = Ax.Dim)
    var cursor by remember(dist) { mutableStateOf<Float?>(null) }
    val p = drawIn(dist, 1100)
    val top = max(speed.maxOrNull() ?: 1f, refSpeed?.maxOrNull() ?: 0f) * 1.08f
    val len = max(dist.lastOrNull() ?: 1f, 1f)
    fun pick(x: Float, w: Float) {
        val d = (x / w).coerceIn(0f, 1f) * len
        val i = dist.indexOfFirst { it >= d }.let { if (it < 0) dist.size - 1 else it }
        cursor = x
        onScrub(i)
    }
    Canvas(
        modifier
            .pointerInput(dist) {
                detectDragGestures(onDragEnd = { cursor = null; onScrub(null) }, onDragCancel = { cursor = null; onScrub(null) }) { c, _ -> pick(c.position.x, size.width.toFloat()) }
            }
            .pointerInput(dist) { detectTapGestures { pick(it.x, size.width.toFloat()) } }
    ) {
        val w = size.width
        val h = size.height - 14.dp.toPx()
        fun sx(d: Float) = d / len * w
        fun sy(v: Float) = h - v / top * h
        for (kmh in listOf(20f, 40f, 60f, 80f)) {
            val v = kmh / 3.6f
            if (v > top) continue
            drawLine(Color.White.copy(alpha = .06f), Offset(0f, sy(v)), Offset(w, sy(v)), 1.dp.toPx())
            drawText(text.measure("${kmh.toInt()}", small), topLeft = Offset(2.dp.toPx(), sy(v) - 13.dp.toPx()))
        }
        var lastX = -1e9f
        for ((num, d) in turns.sortedBy { it.second }) {
            val x = sx(d.toFloat())
            if (x < 0 || x > w) continue
            drawLine(Color.White.copy(alpha = .05f), Offset(x, 0f), Offset(x, h), 1.dp.toPx())
            if (x - lastX < 16.dp.toPx()) continue
            lastX = x
            val t = text.measure("$num", small)
            drawText(t, topLeft = Offset(x - t.size.width / 2, h + 1.dp.toPx()))
        }
        fun line(d: FloatArray, s: FloatArray, c: Brush, width: Float, upTo: Float) {
            val path = Path()
            var first = true
            for (i in d.indices) {
                if (d[i] > upTo * len) break
                val o = Offset(sx(d[i]), sy(s[i]))
                if (first) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                first = false
            }
            drawPath(path, c, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        if (refDist != null && refSpeed != null) line(refDist, refSpeed, SolidColor(Ax.Sky.copy(alpha = .55f)), 1.6.dp.toPx(), 1f)
        // the lap itself, each piece in the map's colours
        if (value != null) {
            for (i in 1 until dist.size) {
                if (dist[i] > p * len) break
                drawLine(ramp(value[i], colours), Offset(sx(dist[i - 1]), sy(speed[i - 1])), Offset(sx(dist[i]), sy(speed[i])), 2.8.dp.toPx(), StrokeCap.Round)
            }
        } else line(dist, speed, Brush.horizontalGradient(SpeedRamp), 2.6.dp.toPx(), p)
        cursor?.let { x ->
            drawLine(Color.White.copy(alpha = .5f), Offset(x, 0f), Offset(x, h), 1.dp.toPx())
            val d = x / w * len
            val i = dist.indexOfFirst { it >= d }.let { if (it < 0) dist.size - 1 else it }
            val kmh = speed[i] * 3.6f
            drawCircle(Color.White, 4.dp.toPx(), Offset(x, sy(speed[i])))
            val t = text.measure("%.0f km/h".format(Locale.US, kmh), TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Ax.Mist))
            drawText(t, topLeft = Offset((x + 8.dp.toPx()).coerceAtMost(w - t.size.width), 2.dp.toPx()))
        }
    }
}

/** The friction circle: every moment of the lap as braking/accelerating against cornering force, coloured by speed. */
@Composable
fun GCircle(side: FloatArray, fwd: FloatArray, speed: FloatArray, modifier: Modifier = Modifier) {
    val text = rememberTextMeasurer()
    val small = TextStyle(fontSize = 10.sp, color = Ax.Dim)
    val p = drawIn(side, 1000)
    val top = max(speed.maxOrNull() ?: 1f, 1f)
    Canvas(modifier.aspectRatio(1f)) {
        val c = center
        val r = size.minDimension / 2 - 22.dp.toPx()
        val g = 1.5f // the edge of the plot
        for (ring in listOf(.5f, 1f, 1.5f)) {
            val rr = r * ring / g
            drawCircle(Color.White.copy(alpha = if (ring == 1f) .18f else .08f), rr, c, style = Stroke(1.dp.toPx()))
            val t = text.measure("%.1f".format(Locale.US, ring), small)
            drawText(t, topLeft = Offset(c.x + rr * .707f + 2.dp.toPx(), c.y + rr * .707f))
        }
        drawLine(Color.White.copy(alpha = .08f), Offset(c.x - r, c.y), Offset(c.x + r, c.y))
        drawLine(Color.White.copy(alpha = .08f), Offset(c.x, c.y - r), Offset(c.x, c.y + r))
        val m = (side.size * p).toInt()
        for (i in 0 until m) {
            val o = Offset(c.x + side[i] / 9.81f / g * r, c.y - fwd[i] / 9.81f / g * r)
            if (hypot(o.x - c.x, o.y - c.y) > r * 1.05f) continue
            drawCircle(ramp(speed[i] / top).copy(alpha = .55f), 2.2.dp.toPx(), o)
        }
        val dirs = listOf("Accel" to Offset(0f, -1f), "Brake" to Offset(0f, 1f), "Left" to Offset(-1f, 0f), "Right" to Offset(1f, 0f))
        for ((s, u) in dirs) {
            val t = text.measure(s, small)
            val o = Offset(c.x + u.x * (r + 4.dp.toPx()), c.y + u.y * (r + 4.dp.toPx()))
            val left = when { u.x < 0 -> o.x - t.size.width; u.x > 0 -> o.x; else -> o.x - t.size.width / 2 }
            val top = when { u.y < 0 -> o.y - t.size.height; u.y > 0 -> o.y; else -> o.y - t.size.height / 2 }
            drawText(t, topLeft = Offset(left.coerceIn(0f, size.width - t.size.width), top.coerceIn(0f, size.height - t.size.height)))
        }
    }
}

/** A tiny line of lap times: higher is quicker, the best one dotted. */
@Composable
fun Sparkline(times: List<Double>, modifier: Modifier = Modifier, colour: Color = Ax.Ember) =
    Canvas(modifier) {
        if (times.size < 2) return@Canvas
        val sorted = times.sorted()
        val lo = sorted.first()
        val hi = min(sorted.last(), sorted[sorted.size / 2] * 1.1)
        fun at(i: Int) =
            Offset(i * size.width / (times.size - 1), (((times[i].coerceAtMost(hi) - lo) / max(hi - lo, .1)) * (size.height - 6.dp.toPx()) + 3.dp.toPx()).toFloat())
        val path = Path()
        times.indices.forEach { if (it == 0) path.moveTo(at(it).x, at(it).y) else path.lineTo(at(it).x, at(it).y) }
        drawPath(path, colour.copy(alpha = .9f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        val b = times.indexOf(lo)
        drawCircle(Ax.Amber, 3.5.dp.toPx(), at(b))
    }

