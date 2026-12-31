package app.tracklap.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.tracklap.Board
import app.tracklap.LapReport
import app.tracklap.RecorderService
import app.tracklap.TrackMap
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Purple = Color(0xFFC084FC)

/** Everything about one recording on one track: the best lap up top, then the map, every lap, sectors, speed, forces and turns. */
@Composable
fun ResultsScreen(recName: String, trackName: String, onBack: () -> Unit, onBoard: (String) -> Unit) {
    val ctx = LocalContext.current
    val rec = File(RecorderService.sessions(ctx), File(recName).name)
    val track = File(RecorderService.tracks(ctx), File(trackName).name)
    val data by
        produceState<Result<Pair<TrackMap, LapReport>>?>(null, rec, track) {
            value = withContext(Dispatchers.IO) { runCatching { app.tracklap.ui.Sessions.analyse(ctx, rec, track) } }
        }
    Column(Modifier.fillMaxSize()) {
        TopBar(Sessions.nice(rec), onBack)
        val d = data
        when {
            d == null -> Working()
            d.isFailure ->
                Empty(Icons.Rounded.ErrorOutline, "No lap times", (d.exceptionOrNull()?.message ?: "The recording could not be read.").replaceFirstChar { it.uppercase() })
            else -> {
                val (m, q) = d.getOrThrow()
                if (q.laps.isEmpty())
                    Column(Modifier.padding(20.dp)) {
                        Panel {
                            TrackCanvas(m, Modifier.fillMaxWidth().aspectRatio(1.1f), key = m.name)
                            Text("No full laps in this recording. A lap counts from one crossing of the finish line to the next.", color = Ax.Fog)
                        }
                    }
                else Results(rec, m, q) { onBoard(rec.nameWithoutExtension) }
            }
        }
    }
}

@Composable
private fun Working() =
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        val spin by rememberInfiniteTransition(label = "w").animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "s")
        Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(progress = { spin }, Modifier.fillMaxSize(), color = Ax.Ember, strokeWidth = 3.dp, trackColor = Ax.Line)
            Logo(48.dp)
        }
        Spacer(Modifier.height(20.dp))
        Text("Working out your laps", style = MaterialTheme.typography.titleLarge)
        Text("Solving the path, every lap and every turn. A few seconds.", color = Ax.Fog)
    }

@Composable
private fun Results(rec: File, m: TrackMap, q: LapReport, onBoard: () -> Unit) {
    val best = q.laps.indexOfFirst { it.best }.coerceAtLeast(0)
    var sel by remember { mutableIntStateOf(best) }
    val cur = q.laps[sel]
    val bl = q.laps[best]
    val tr = q.trace
    val range = remember(sel) { q.range(cur) }
    val bestRange = remember { q.range(bl) }
    fun cut(k: String, r: IntRange) = tr[k]?.let { a -> FloatArray(r.last - r.first + 1) { a[r.first + it] } }
    val xs = remember(sel) { cut("x", range) }
    val ys = remember(sel) { cut("y", range) }
    val sp = remember(sel) { cut("speed", range) }
    val ds = remember(sel) { cut("distance", range)?.let { a -> FloatArray(a.size) { a[it] - a[0] } } }
    val bsp = remember { cut("speed", bestRange) }
    val bds = remember { cut("distance", bestRange)?.let { a -> FloatArray(a.size) { a[it] - a[0] } } }
    val side = remember(sel) { cut("side_accel", range) }
    val fwd = remember(sel) { cut("forward_accel", range) }
    var scrub by remember(sel) { mutableStateOf<Int?>(null) }
    // colour the line like a race line (brake red, throttle green), or by speed
    var byPedals by remember { mutableStateOf(true) }
    val pedal = remember(sel) {
        val th = cut("throttle_est", range)
        val br = cut("brake_est", range)
        if (th != null && br != null) pedals(th, br) else null
    }
    val allSpeed = tr["speed"]
    val vmin = remember { q.laps.flatMap { l -> q.range(l).map { allSpeed?.get(it) ?: 0f } }.minOrNull() ?: 0f }
    val vmax = remember { q.laps.flatMap { l -> q.range(l).map { allSpeed?.get(it) ?: 0f } }.maxOrNull() ?: 1f }
    val turns = remember { q.corners.map { Triple(it.number, it.start + it.length / 2, it.side.startsWith("L")) } }
    val clean = q.laps
    val nSec = clean.maxOf { it.sectors.size }
    val bestSec = (0 until nSec).map { i -> clean.mapNotNull { it.sectors.getOrNull(i) }.min() }
    val top = sp?.maxOrNull()?.times(3.6f)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // the headline
        Appear(0) {
            Panel(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).glow(Ax.Ember, .28f), padding = 20.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Overline(m.name, modifier = Modifier.weight(1f))
                    if (Board.isDemo(rec)) {
                        Text("kqubit", color = Ax.Fog, style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.width(6.dp))
                        Badge("Admin")
                    }
                }
                Spacer(Modifier.height(10.dp))
                Overline("Best lap  ·  lap ${bl.number}", Ax.Amber)
                Rolling(bl.time, { lap(it) }, MaterialTheme.typography.displayLarge.copy(fontSize = androidx.compose.ui.unit.TextUnit(56f, androidx.compose.ui.unit.TextUnitType.Sp)), Ax.Mist)
                q.ideal?.takeIf { it.gain >= .05 }?.let {
                    Text("A %s lap is in there: %.1f s from a better line".format(Locale.US, lap(it.time), it.gain), color = Ax.Mint, style = MaterialTheme.typography.bodyLarge)
                }
                Spacer(Modifier.height(16.dp))
                Row {
                    Stat("Laps", "${q.laps.size}", Modifier.weight(1f))
                    Stat("Top speed", top?.let { "%.0f".format(Locale.US, (allSpeed?.slice(bestRange)?.maxOrNull() ?: 0f) * 3.6f) } ?: "–", Modifier.weight(1f), sub = "km/h")
                    Stat("Kerbs", "${q.kerbs.values.sum()}", Modifier.weight(1f), sub = "hits")
                }
            }
        }
        // the map and speed, scrubbable together
        Appear(1) {
            Panel(padding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Overline("Lap ${cur.number}", modifier = Modifier.weight(1f))
                    when {
                        cur.best -> Pill("Best", Ax.Amber)
                        cur.pit -> Pill("Pit lap · ${lap(cur.time)}", Ax.Fog)
                        else -> Pill("+%.2f".format(Locale.US, cur.time - bl.time), Ax.Fog)
                    }
                }
                if (pedal != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = .05f)).padding(3.dp)) {
                        for ((k, label) in listOf(true to "Brake & throttle", false to "Speed")) {
                            val on = byPedals == k
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (on) Color.White.copy(alpha = .14f) else Color.Transparent)
                                    .clickable { byPedals = k }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) { Text(label, color = if (on) Ax.Mist else Ax.Fog, style = MaterialTheme.typography.labelLarge) }
                        }
                    }
                }
                val usePedals = byPedals && pedal != null
                if (usePedals) TrackCanvas(m, Modifier.fillMaxWidth().aspectRatio(1.05f), xs, ys, pedal, 0f, 1f, turns, scrub, key = sel, colours = PedalRamp)
                else TrackCanvas(m, Modifier.fillMaxWidth().aspectRatio(1.05f), xs, ys, sp, vmin, vmax, turns, scrub, key = sel)
                if (usePedals) RampLegend("Braking", "Throttle", colours = PedalRamp)
                else RampLegend("%.0f km/h".format(Locale.US, vmin * 3.6f), "%.0f km/h".format(Locale.US, vmax * 3.6f))
                if (usePedals) {
                    Spacer(Modifier.height(10.dp))
                    val n = pedal!!.size.coerceAtLeast(1)
                    val brake = pedal.count { it < .42f } * 100 / n
                    val full = pedal.count { it > .9f } * 100 / n
                    val coast = 100 - brake - pedal.count { it > .58f } * 100 / n
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Share("Full throttle", "$full%", PedalRamp[4], Modifier.weight(1f))
                        Share("Coasting", "${coast.coerceAtLeast(0)}%", PedalRamp[2], Modifier.weight(1f))
                        Share("Braking", "$brake%", PedalRamp[0], Modifier.weight(1f))
                    }
                }
                if (ds != null && sp != null) {
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Overline("Speed through the lap", modifier = Modifier.weight(1f))
                        if (!cur.best) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(Ax.Sky))
                            Spacer(Modifier.width(6.dp))
                            Text("best lap", color = Ax.Fog, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    SpeedTrace(
                        ds,
                        sp,
                        if (cur.best) null else bds,
                        if (cur.best) null else bsp,
                        q.corners.map { it.number to it.start },
                        Modifier.fillMaxWidth().height(150.dp),
                        value = if (usePedals) pedal else null,
                        colours = PedalRamp,
                    ) { scrub = it }
                    Text("Drag across the chart to follow the lap on the map.", color = Ax.Dim, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        // every lap
        Appear(2) {
            Panel(padding = 16.dp) {
                Overline("Every lap  ·  tap one")
                Spacer(Modifier.height(10.dp))
                LapBars(q.laps.map { it.time }, best, q.laps.indices.filter { q.laps[it].off }.toSet(), sel, { sel = it }, Modifier.fillMaxWidth(), pit = q.laps.indices.filter { q.laps[it].pit }.toSet())
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text("Lap ${cur.number}", color = Ax.Fog, style = MaterialTheme.typography.labelLarge)
                        Text(lap(cur.time), style = MaterialTheme.typography.headlineMedium.merge(Tabular))
                    }
                    if (cur.off) Pill("Possibly off track", Ax.Rose)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    cur.sectors.forEachIndexed { i, s ->
                        val b = bestSec.getOrNull(i)
                        val isBest = b != null && abs(s - b) < .005
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (isBest) Purple.copy(alpha = .16f) else Color.White.copy(alpha = .05f)).padding(10.dp)
                        ) {
                            Text("S${i + 1}", color = if (isBest) Purple else Ax.Fog, style = MaterialTheme.typography.labelMedium)
                            Text("%.2f".format(Locale.US, s), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = if (isBest) Purple else Ax.Mist)
                            Text(if (isBest) "fastest" else "%+.2f".format(Locale.US, s - (b ?: s)), color = Ax.Fog, style = MaterialTheme.typography.labelMedium.merge(Tabular))
                        }
                    }
                }
                if (nSec > 0 && clean.all { it.sectors.size == nSec }) {
                    Spacer(Modifier.height(10.dp))
                    Text("Your best sectors together: %s".format(lap(bestSec.sum())), color = Purple, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        // forces
        if (side != null && fwd != null && sp != null)
            Appear(3) {
                Panel(padding = 16.dp) {
                    Overline("Grip  ·  lap ${cur.number}")
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GCircle(side, fwd, sp, Modifier.weight(1.2f))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Stat("Cornering", "%.2f g".format(Locale.US, side.maxOf { abs(it) } / 9.81f))
                            Stat("Braking", "%.2f g".format(Locale.US, -(fwd.minOrNull() ?: 0f) / 9.81f))
                            Stat("Accelerating", "%.2f g".format(Locale.US, (fwd.maxOrNull() ?: 0f) / 9.81f))
                        }
                    }
                    Text("Each dot is a moment of the lap. The fuller the circle, the more of the tyres' grip you used.", color = Ax.Dim, style = MaterialTheme.typography.bodyMedium)
                }
            }
        // turn by turn
        val drives = q.drives.filter { it.lap == cur.number }
        if (drives.isNotEmpty())
            Appear(4) {
                Column {
                    Overline("Turn by turn  ·  lap ${cur.number}")
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (dr in drives) TurnCard(dr, q.corners.firstOrNull { it.number == dr.corner }, q.idealMin[dr.corner])
                    }
                }
            }
        // coaching
        if (q.tips.isNotEmpty())
            Appear(5) {
                Panel(padding = 16.dp) {
                    Overline("Where to find time")
                    Spacer(Modifier.height(8.dp))
                    for (t in q.tips.take(5)) {
                        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                            Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Ax.Ember.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
                                Text("T${t.corner}", color = Ax.Ember, style = MaterialTheme.typography.labelLarge)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Lap ${t.lap}  ·  %.2f s".format(Locale.US, t.loss), style = MaterialTheme.typography.titleMedium)
                                Text(t.why.replaceFirstChar { it.uppercase() }, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        // the ideal line
        q.ideal?.takeIf { it.turns.isNotEmpty() }?.let { i ->
            Appear(6) {
                Panel(padding = 16.dp) {
                    Overline("The ideal line  ·  worth %.1f s".format(Locale.US, i.gain), Ax.Mint)
                    Spacer(Modifier.height(10.dp))
                    val most = i.turns.maxOf { it.second }
                    for ((c, g) in i.turns.take(6)) {
                        Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("T$c", Modifier.width(40.dp), style = MaterialTheme.typography.titleMedium)
                            val w by animateFloatAsState((g / most).toFloat(), tween(900), label = "g")
                            Box(Modifier.weight(1f).height(10.dp).clip(CircleShape).background(Ax.Line)) {
                                Box(Modifier.fillMaxWidth(w).fillMaxHeight().clip(CircleShape).background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Ax.Mint, Ax.Sky))))
                            }
                            Text("%.2f s".format(Locale.US, g), Modifier.width(64.dp), color = Ax.Mint, style = MaterialTheme.typography.labelLarge.merge(Tabular), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                        }
                    }
                }
            }
        }
        Appear(7) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton("Leaderboard and share with friends", Modifier.fillMaxWidth(), Icons.Rounded.EmojiEvents, onClick = onBoard)
                Text(
                    "Calculated from phone sensors, not an official timing system." + if (q.converged) "" else " This recording is less certain than usual.",
                    color = Ax.Dim,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** One share of the lap, with its colour. */
@Composable
private fun Share(label: String, value: String, colour: Color, modifier: Modifier) =
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(colour.copy(alpha = .12f)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(colour))
            Spacer(Modifier.width(6.dp))
            Text(label, color = Ax.Fog, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
        Text(value, style = MaterialTheme.typography.titleLarge.merge(Tabular))
    }

@Composable
private fun TurnCard(d: LapReport.Drive, c: LapReport.Corner?, ideal: Double?) =
    Column(Modifier.width(168.dp).glass(RoundedCornerShape(20.dp)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("T${d.corner}", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.width(8.dp))
            Text(c?.call ?: "", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        Overline("Slowest")
        Row(verticalAlignment = Alignment.Bottom) {
            Text("%.0f".format(Locale.US, d.min), style = MaterialTheme.typography.displaySmall.merge(Tabular))
            Text(" km/h", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 6.dp))
        }
        ideal?.let { Text("Ideal %.0f km/h".format(Locale.US, it), color = Ax.Mint, style = MaterialTheme.typography.bodyMedium) }
        Spacer(Modifier.height(8.dp))
        Text("In %.0f  →  out %.0f".format(Locale.US, d.entry, d.exit), color = Ax.Mist, style = MaterialTheme.typography.bodyMedium.merge(Tabular))
        Text(
            d.brakeAt?.let {
                if (it < 0) "Brakes %.0f m before, %.2f g".format(Locale.US, -it, d.brakeG) else "Brakes %.0f m into it, %.2f g".format(Locale.US, it, d.brakeG)
            } ?: "No braking",
            color = Ax.Fog,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (d.coast > .3) Text("Coasted %.1f s".format(Locale.US, d.coast), color = Ax.Amber, style = MaterialTheme.typography.bodyMedium)
        if (d.lost > .05) {
            Spacer(Modifier.height(6.dp))
            Pill("%.2f s off your best".format(Locale.US, d.lost), Ax.Rose)
        }
    }
