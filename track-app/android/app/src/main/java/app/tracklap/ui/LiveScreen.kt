@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.tracklap.ui

import android.app.Activity
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tracklap.Announcer
import app.tracklap.LiveSession
import app.tracklap.RecorderService
import app.tracklap.TrackMap
import java.util.Locale

/** Big live times for a glance on the pit wall; the driver hears them, the phone stays in the pocket. */
@Composable
fun LiveScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val s = recorderStatus(60)
    val record = rememberRecorder()
    var voice by remember { mutableStateOf(Announcer.mode(ctx)) }
    var calls by remember { mutableStateOf(Announcer.calls(ctx)) }
    var chosen by remember { mutableStateOf(LiveSession.chosen(ctx)) }
    var trouble by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    val maps = remember { TrackMap.all(ctx) }
    var speaker by remember { mutableStateOf<Announcer?>(null) }
    DisposableEffect(Unit) {
        val w = (ctx as? Activity)?.window
        w?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            w?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            speaker?.close()
        }
    }
    val l = s.live
    val start = l?.start
    val now = SystemClock.elapsedRealtimeNanos() / 1e9
    Column(Modifier.fillMaxSize()) {
        TopBar(l?.track ?: "Live timer", onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Panel(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).glow(if ((l?.delta ?: 0.0) < 0) Ax.Mint else Ax.Ember, if (start != null) .3f else .12f), padding = 22.dp) {
                Overline(if (start == null) "Waiting" else "Lap ${(l.laps.size) + 1}", if (start == null) Ax.Fog else Ax.Ember)
                Text(
                    if (start != null) app.tracklap.lapTime(now - start).dropLast(1) else "0:00.0",
                    style = MaterialTheme.typography.displayLarge.merge(Tabular).copy(fontSize = 76.sp, fontWeight = FontWeight.Bold),
                    color = if (start != null) Ax.Mist else Ax.Dim,
                )
                val d = l?.delta
                AnimatedVisibility(d != null) {
                    val good = (d ?: 0.0) < 0
                    val c by animateColorAsState(if (good) Ax.Mint else Ax.Rose, label = "d")
                    Row(
                        Modifier.clip(RoundedCornerShape(14.dp)).background(c.copy(alpha = .16f)).padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(if (good) Icons.Rounded.TrendingDown else Icons.Rounded.TrendingUp, null, tint = c)
                        Spacer(Modifier.width(8.dp))
                        Text("%+.1f s on your best".format(Locale.US, d ?: 0.0), color = c, style = MaterialTheme.typography.titleLarge.merge(Tabular))
                    }
                }
                AnimatedContent(l?.call, label = "call", transitionSpec = { (fadeIn() + slideInVertically { it / 2 }) togetherWith fadeOut() }) { call ->
                    if (call != null) Text(call, color = Ax.Amber, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(top = 10.dp))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    trouble ?: s.problem
                        ?: if (!s.on) "Tap Get ready, lock the phone and pocket it. Times are spoken through your headset or earphones."
                        else if (l == null) "Waiting for you to drive on a mapped track."
                        else if (start == null) "Timing starts at the finish line."
                        else "Live times. Open the recording afterwards for the most accurate ones.",
                    color = if (trouble != null || s.problem != null) Ax.Amber else Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            val last = l?.laps?.lastOrNull()
            val best = l?.best
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Panel(Modifier.weight(1f), padding = 16.dp) {
                    Stat("Last lap", last?.let { if (it.good) lap(it.time) else "not timed" } ?: "–")
                }
                Panel(Modifier.weight(1f), padding = 16.dp) { Stat("Best lap", best?.let { lap(it.time) } ?: "–", accent = Ax.Amber) }
            }
            if (!l?.laps.isNullOrEmpty())
                Panel(padding = 16.dp) {
                    Overline("This session")
                    Spacer(Modifier.height(6.dp))
                    for (q in l.laps.reversed()) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${q.number}", Modifier.width(30.dp), color = Ax.Fog, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (q.good) lap(q.time) else "GPS lost",
                                Modifier.width(96.dp),
                                color = if (q == best) Ax.Amber else Ax.Mist,
                                style = MaterialTheme.typography.titleMedium.merge(Tabular),
                            )
                            Text(q.sectors.joinToString("   ") { "%.1f".format(Locale.US, it) }, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium.merge(Tabular), modifier = Modifier.weight(1f))
                            if (!q.exact && q.good) Text("GPS", color = Ax.Dim, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            Panel(padding = 16.dp) {
                Overline("In your ear")
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = .05f)).padding(4.dp)) {
                    for (m in Announcer.Mode.entries) {
                        val on = voice == m
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (on) Ax.Ember.copy(alpha = .9f) else Color.Transparent)
                                .clickable {
                                    voice = m
                                    Announcer.mode(ctx, m)
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                when (m) {
                                    Announcer.Mode.OFF -> "Silent"
                                    Announcer.Mode.LAPS -> "Laps"
                                    Announcer.Mode.ALL -> "+ Sectors"
                                },
                                color = if (on) Color.White else Ax.Fog,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Turn calls", style = MaterialTheme.typography.titleMedium)
                        Text("“Right 3, long, into left 2”, before each turn", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                    }
                    Switch(calls, {
                        calls = it
                        Announcer.calls(ctx, it)
                    }, colors = SwitchDefaults.colors(checkedTrackColor = Ax.Ember))
                }
                HorizontalDivider(color = Ax.Line, modifier = Modifier.padding(vertical = 8.dp))
                Row(Modifier.fillMaxWidth().clickable { if (s.on) trouble = "Stop first, then change the track." else picking = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Route, null, tint = Ax.Fog)
                    Spacer(Modifier.width(12.dp))
                    Text("Track", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(maps.firstOrNull { it.file.name == chosen }?.name ?: "Automatic", color = Ax.Fog)
                    Icon(Icons.Rounded.ChevronRight, null, tint = Ax.Dim)
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            trouble = null
                            val sp = speaker ?: Announcer(ctx) { m -> trouble = m }.also { speaker = it }
                            sp.say("Lap 3. 48.9. Best lap, by 0.4")
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.VolumeUp, null, tint = Ax.Fog)
                    Spacer(Modifier.width(12.dp))
                    Text("Test the voice", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Icon(Icons.Rounded.ChevronRight, null, tint = Ax.Dim)
                }
            }
            PrimaryButton(if (s.on) "Stop" else "Get ready", Modifier.fillMaxWidth(), if (s.on) Icons.Rounded.Stop else Icons.Rounded.PlayArrow) {
                record(if (s.on) RecorderService.STOP else RecorderService.READY)
            }
        }
    }
    if (picking)
        ModalBottomSheet({ picking = false }, containerColor = Ax.Slate.copy(alpha = .97f)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Which track?", style = MaterialTheme.typography.headlineMedium)
                Panel(onClick = {
                    LiveSession.choose(ctx, null)
                    chosen = null
                    picking = false
                }, padding = 14.dp) { Text("Choose automatically", style = MaterialTheme.typography.titleMedium) }
                for (m in maps)
                    Panel(onClick = {
                        LiveSession.choose(ctx, m.file.name)
                        chosen = m.file.name
                        picking = false
                    }, padding = 12.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TrackCanvas(m, Modifier.size(52.dp), key = m.name)
                            Spacer(Modifier.width(12.dp))
                            Text(m.name, style = MaterialTheme.typography.titleMedium)
                        }
                    }
            }
        }
}
