package app.tracklap.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tracklap.net.Api
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Something loaded from the server: shown while it loads, with its error, and reloadable. */
class Load<T>(val value: T?, val error: String?, val loading: Boolean, val reload: () -> Unit)

@Composable
fun <T> load(vararg keys: Any?, every: Long = 0, block: suspend () -> T): Load<T> {
    var tick by remember { mutableIntStateOf(0) }
    var value by remember { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(*keys, tick) {
        while (true) {
            loading = true
            runCatching { block() }
                .onSuccess {
                    value = it
                    error = null
                }
                .onFailure { error = it.message }
            loading = false
            if (every <= 0) break
            delay(every)
        }
    }
    return Load(value, error, loading) { tick++ }
}

@Composable
fun <T> Loaded(l: Load<T>, content: @Composable (T) -> Unit) {
    when {
        l.value != null -> content(l.value)
        l.error != null -> Empty(Icons.Rounded.CloudOff, "Couldn't load this", l.error) { QuietButton("Try again") { l.reload() } }
        else ->
            Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Ax.Ember, strokeWidth = 2.5.dp)
            }
    }
}

@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) =
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } else Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        actions()
    }

fun lap(s: Double?): String = if (s == null || s.isNaN()) "–" else app.tracklap.lapTime(s)

fun gap(s: Double?): String = if (s == null) "" else if (s < .005) "Leader" else "+%.2f".format(Locale.US, s)

fun ago(iso: String?): String {
    val t = iso?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return ""
    val d = Duration.between(t, Instant.now())
    return when {
        d.toMinutes() < 1 -> "just now"
        d.toMinutes() < 60 -> "${d.toMinutes()} min ago"
        d.toHours() < 24 -> "${d.toHours()} h ago"
        d.toDays() < 7 -> "${d.toDays()} days ago"
        else -> java.time.format.DateTimeFormatter.ofPattern("d MMM").withZone(java.time.ZoneId.systemDefault()).format(t)
    }
}

fun greeting(): String {
    val h = java.time.LocalTime.now().hour
    return if (h < 12) "Good morning" else if (h < 17) "Good afternoon" else "Good evening"
}

private val shapes = HashMap<String, List<Offset>>()

/** The track's outline from its map, normalised; fetched once and kept. */
@Composable
fun TrackShape(trackId: String, modifier: Modifier = Modifier, size: Dp = 56.dp, color: Color = Ax.Ember, draw: Boolean = true) {
    val api = Api.get(LocalContext.current)
    var pts by remember(trackId) { mutableStateOf(shapes[trackId]) }
    LaunchedEffect(trackId) {
        if (pts == null)
            runCatching {
                val c = JSONObject(api.trackMap(trackId)).getJSONArray("centre")
                val step = maxOf(1, c.length() / 160)
                pts =
                    (0 until c.length() step step)
                        .map {
                            val p = c.getJSONArray(it)
                            Offset(p.getDouble(0).toFloat(), -p.getDouble(1).toFloat())
                        }
                        .also { shapes[trackId] = it }
            }
    }
    val p by animateFloatAsState(if (pts != null) 1f else 0f, tween(if (draw) 1200 else 0, easing = FastOutSlowInEasing), label = "draw")
    Box(modifier.size(size).clip(RoundedCornerShape(16.dp)).background(Ax.Slate), contentAlignment = Alignment.Center) {
        val list = pts ?: return@Box
        Canvas(Modifier.fillMaxSize().padding(size / 7)) {
            val minX = list.minOf { it.x }
            val maxX = list.maxOf { it.x }
            val minY = list.minOf { it.y }
            val maxY = list.maxOf { it.y }
            val k = minOf(this.size.width / (maxX - minX), this.size.height / (maxY - minY))
            val ox = (this.size.width - (maxX - minX) * k) / 2
            val oy = (this.size.height - (maxY - minY) * k) / 2
            val path = Path()
            list.forEachIndexed { i, o ->
                val x = ox + (o.x - minX) * k
                val y = oy + (o.y - minY) * k
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            val seg = Path()
            PathMeasure().apply {
                setPath(path, false)
                getSegment(0f, length * p, seg, true)
            }
            drawPath(seg, color, style = Stroke(width = this.size.width / 18, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
