@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.tracklap.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.tracklap.Board
import app.tracklap.Chunks
import app.tracklap.Engine
import app.tracklap.LapReport
import app.tracklap.RecorderService
import app.tracklap.Status
import app.tracklap.SurveyActivity
import app.tracklap.TrackMap
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Practice: everything that works on the phone alone. Record, time laps live, see every lap afterwards, and race friends by QR. */
class PracticeActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(b)
        getSharedPreferences("app", MODE_PRIVATE).edit().putBoolean("practice", true).apply()
        setContent { AxiomTheme { Aurora { PracticeApp { finish() } } } }
    }
}

/** Recordings on the phone, and what the engine made of them. */
object Sessions {
    /** Changes whenever the engine's laps change, so recordings already worked out are worked out again. */
    const val ENGINE = "engine-2026-12-31"

    data class Summary(val track: String, val laps: List<Double>, val off: List<Boolean>, val ideal: Double?, val top: Double?) {
        val best get() = laps.minOrNull()
    }

    fun all(c: Context): List<File> =
        RecorderService.sessions(c).listFiles { f -> f.extension == "trk" }?.sortedByDescending { it.name }.orEmpty()

    fun time(f: File): LocalDateTime? =
        runCatching { LocalDateTime.parse(f.name.take(19), DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) }.getOrNull()

    fun nice(f: File): String = time(f)?.format(DateTimeFormatter.ofPattern("EEE d MMM  ·  HH:mm", Locale.UK)) ?: f.nameWithoutExtension

    private fun sum(f: File) = File(f.path + ".laps.sum.json")

    fun summary(f: File): Summary? =
        runCatching {
                val j = JSONObject(sum(f).readText())
                val l = j.getJSONArray("laps")
                val o = j.getJSONArray("off")
                Summary(
                    j.getString("track"),
                    List(l.length()) { l.getDouble(it) },
                    List(o.length()) { o.getBoolean(it) },
                    if (j.has("ideal")) j.getDouble("ideal") else null,
                    if (j.has("top")) j.getDouble("top") else null,
                )
            }
            .getOrNull()

    /** The map to time [f] on without asking: the only one, or Aruani Grid for the demo runs. */
    fun track(c: Context, f: File): File? {
        val maps = TrackMap.files(c)
        return maps.singleOrNull() ?: if (Board.isDemo(f)) maps.firstOrNull { it.name == "aruani-grid.json" } else null
    }

    /** Laps for [rec] on [track]: worked out once, then kept. Your laps also go on your leaderboard. */
    fun analyse(c: Context, rec: File, track: File): Pair<TrackMap, LapReport> {
        val out = File(rec.path + ".laps.json")
        val used = File(rec.path + ".laps.track")
        val key = track.name + track.lastModified() + ENGINE // a new engine works every recording out again
        if (!out.exists() || !used.exists() || used.readText() != key) {
            Engine.report(rec, track, out)
            used.writeText(key)
            sum(rec).delete()
        }
        val m = TrackMap(track)
        val q = LapReport.read(out)
        if (!sum(rec).exists()) {
            val sp = q.trace["speed"]
            val top = q.laps.mapNotNull { l -> sp?.slice(q.range(l))?.maxOrNull() }.maxOrNull()?.times(3.6)
            sum(rec).writeText(
                JSONObject()
                    .put("track", m.name)
                    .put("laps", JSONArray(q.laps.filter { !it.pit }.map { it.time })) // racing laps: a pit lap is never the best
                    .put("off", JSONArray(q.laps.filter { !it.pit }.map { it.off }))
                    .put("pit", q.laps.count { it.pit })
                    .apply {
                        q.ideal?.let { put("ideal", it.time) }
                        top?.let { put("top", it) }
                    }
                    .toString()
            )
        }
        runCatching { Board.own(c, rec, m.name, q) }
        return m to q
    }

    fun delete(f: File) {
        for (e in listOf(".check.json", ".laps.json", ".laps.track", ".laps.sum.json")) File(f.path + e).delete()
        f.delete()
    }

    fun share(c: Context, f: File) =
        c.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(c, "${c.packageName}.files", f))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "Share recording",
            )
        )
}

/** The recorder's state, read a few times a second. */
@Composable
fun recorderStatus(every: Long = 250): Status {
    var s by remember { mutableStateOf(RecorderService.status) }
    LaunchedEffect(every) {
        while (isActive) {
            s = RecorderService.status
            delay(every)
        }
    }
    return s
}

/** Sends the recorder [action], asking for location (and notifications) first when needed. */
@Composable
fun rememberRecorder(): (String) -> Unit {
    val ctx = LocalContext.current
    var wanted by remember { mutableStateOf<String?>(null) }
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
            if (got[Manifest.permission.ACCESS_FINE_LOCATION] == true) wanted?.let { RecorderService.send(ctx, it) }
            wanted = null
        }
    return { action ->
        val fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (action == RecorderService.STOP || fine) RecorderService.send(ctx, action)
        else {
            wanted = action
            ask.launch(
                buildList {
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    .toTypedArray()
            )
        }
    }
}

@Composable
private fun PracticeApp(close: () -> Unit) {
    val ctx = LocalContext.current
    val nav = rememberNavController()
    val enter = fadeIn(tween(280)) + slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { it / 8 }
    NavHost(
        nav,
        "home",
        Modifier.fillMaxSize(),
        enterTransition = { enter },
        exitTransition = { fadeOut(tween(200)) },
        popEnterTransition = { fadeIn(tween(260)) },
        popExitTransition = { fadeOut(tween(200)) + slideOutHorizontally(tween(300)) { it / 8 } },
    ) {
        composable("home") {
            PracticeHome(
                onOpen = { rec, track -> nav.navigate("results/${rec.name}/${track.name}") },
                onLive = { nav.navigate("live") },
                onBoard = { nav.navigate("board") },
                onAccounts = {
                    ctx.startActivity(Intent(ctx, app.tracklap.MainActivity::class.java).putExtra(app.tracklap.MainActivity.ACCOUNTS, true))
                },
            )
        }
        composable("results/{rec}/{track}") { b ->
            ResultsScreen(b.arguments!!.getString("rec")!!, b.arguments!!.getString("track")!!, onBack = { nav.popBackStack() }) {
                nav.navigate("board?share=$it")
            }
        }
        composable("live") { LiveScreen { nav.popBackStack() } }
        composable("board?share={share}") { b -> BoardApp(b.arguments?.getString("share")) { nav.popBackStack() } }
    }
}

@Composable
private fun PracticeHome(onOpen: (File, File) -> Unit, onLive: () -> Unit, onBoard: () -> Unit, onAccounts: () -> Unit) {
    val ctx = LocalContext.current
    val status = recorderStatus()
    val record = rememberRecorder()
    var me by remember { mutableStateOf(Board.me(ctx)) }
    var maps by remember { mutableStateOf<List<TrackMap>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var recs by remember { mutableStateOf<List<File>>(emptyList()) }
    var sums by remember { mutableStateOf<Map<String, Sessions.Summary>>(emptyMap()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var board by remember { mutableStateOf<List<Board.Result>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    var pickFor by remember { mutableStateOf<File?>(null) }
    var menu by remember { mutableStateOf<File?>(null) }
    var showMap by remember { mutableStateOf<TrackMap?>(null) }
    val resumed = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(resumed) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) tick++ }
        resumed.lifecycle.addObserver(o)
        onDispose { resumed.lifecycle.removeObserver(o) }
    }
    // load, then work out laps for recordings that have none yet, newest first, one at a time
    LaunchedEffect(tick, status.recording) {
        // signed in: recordings up to the account, and any the phone lacks back down
        if (!status.recording) app.tracklap.net.Sync.now(ctx) { tick++ }
        withContext(Dispatchers.IO) {
            maps = TrackMap.all(ctx)
            recs = Sessions.all(ctx)
            sums = recs.mapNotNull { f -> Sessions.summary(f)?.let { f.name to it } }.toMap()
            board = Board.load(ctx)
            me = Board.me(ctx)
        }
        loaded = true
        if (status.recording) return@LaunchedEffect
        for (f in recs) {
            if (f.name in sums) continue
            val t = withContext(Dispatchers.IO) { Sessions.track(ctx, f) } ?: continue
            busy = f.name
            withContext(Dispatchers.IO) { runCatching { Sessions.analyse(ctx, f, t) } }
            sums = sums + listOfNotNull(Sessions.summary(f)?.let { f.name to it })
            board = withContext(Dispatchers.IO) { Board.load(ctx) }
        }
        busy = null
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Logo(30.dp)
            Spacer(Modifier.width(10.dp))
            Wordmark(size = 16)
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.clip(CircleShape).glass(CircleShape).clickable(onClick = onBoard).padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(me?.name ?: "?", me?.let { Ax.racer[it.colour.mod(Ax.racer.size)] } ?: Ax.Fog, 30.dp)
                Spacer(Modifier.width(8.dp))
                Text(me?.name ?: "Profile", style = MaterialTheme.typography.labelLarge)
                me?.badge?.takeIf { it.isNotEmpty() }?.let {
                    Spacer(Modifier.width(6.dp))
                    Badge(it)
                }
            }
        }
        Appear(0) {
            Column {
                Text(greeting() + if (me != null) "," else "", color = Ax.Fog, style = MaterialTheme.typography.titleMedium)
                Text(me?.name ?: "Ready to drive?", style = MaterialTheme.typography.displaySmall)
            }
        }
        Appear(1) { RecorderCard(status, record, ctx) }
        Appear(2) { BatteryNudge() }
        Appear(3) {
            val m = maps.firstOrNull()
            if (!loaded) Spacer(Modifier.height(150.dp))
            else if (m != null) TrackCard(m, maps.size, onView = { showMap = m }) { ctx.startActivity(Intent(ctx, SurveyActivity::class.java)) }
            else
                Panel(onClick = { ctx.startActivity(Intent(ctx, SurveyActivity::class.java)) }) {
                    Text("Map your first track", style = MaterialTheme.typography.titleLarge)
                    Text("Walk it once with the phone. It takes ten minutes.", color = Ax.Fog)
                }
        }
        Appear(4) {
            Panel(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).glow(Ax.Sky, .22f),
                onClick = {
                    ctx.startActivity(
                        Intent(ctx, app.tracklap.MainActivity::class.java)
                            .putExtra(app.tracklap.MainActivity.ACCOUNTS, true)
                            .putExtra(app.tracklap.MainActivity.RACE_EXTRA, true)
                    )
                },
                padding = 18.dp,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(Ax.Sky.copy(alpha = .18f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.QrCode2, null, tint = Ax.Sky, modifier = Modifier.size(26.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        val signedIn = app.tracklap.net.Api.get(ctx).signedIn
                        Text(if (signedIn) "Your dashboard" else "Race with friends", style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (signedIn) "Races with friends, live timing and every result."
                            else "Create an account to race your friends: everyone's laps live, and one leaderboard at the end.",
                            color = Ax.Fog,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Icon(Icons.Rounded.ChevronRight, null, tint = Ax.Fog)
                }
            }
        }
        Appear(5) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(Icons.Rounded.Timer, "Live timer", "Laps in your ear", Modifier.weight(1f), onLive)
                Tile(Icons.Rounded.EmojiEvents, "Leaderboard", "You and your friends", Modifier.weight(1f), onBoard)
            }
        }
        Appear(6) { MyStats(board, me, maps.firstOrNull()?.name) }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.Bottom) {
            Text("Recordings", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            Text("${recs.size}", color = Ax.Fog, style = MaterialTheme.typography.titleMedium)
        }
        app.tracklap.net.Sync.note?.let { Text(it, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium) }
        if (loaded && recs.isEmpty())
            Panel { Empty(Icons.Rounded.Sensors, "No recordings yet", "Tap the big button, put the phone in a zipped chest pocket and drive.") }
        recs.forEachIndexed { i, f ->
            Appear(7 + i) {
                RecordingCard(
                    f,
                    sums[f.name],
                    working = busy == f.name,
                    live = status.recording && i == 0 && !Board.isDemo(f),
                    onClick = {
                        val t = Sessions.track(ctx, f)
                        if (t != null) onOpen(f, t) else pickFor = f
                    },
                    onMore = { menu = f },
                )
            }
        }
        if (!app.tracklap.net.Api.get(ctx).signedIn)
            TextButton(onAccounts, Modifier.align(Alignment.CenterHorizontally)) { Text("Sign in or create an account", color = Ax.Fog) }
    }
    pickFor?.let { f ->
        ChooseTrack(maps, { pickFor = null }) { m ->
            pickFor = null
            onOpen(f, m.file)
        }
    }
    menu?.let { f ->
        ModalBottomSheet({ menu = null }, containerColor = Ax.Slate.copy(alpha = .97f)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(Sessions.nice(f), style = MaterialTheme.typography.titleLarge)
                Text("%.1f MB".format(Locale.US, f.length() / 1e6) + if (Board.isDemo(f)) "  ·  demo run by kqubit" else "", color = Ax.Fog)
                Spacer(Modifier.height(4.dp))
                QuietButton("Time it on another track", Modifier.fillMaxWidth(), Icons.Rounded.Route) {
                    menu = null
                    pickFor = f
                }
                QuietButton("Share the recording file", Modifier.fillMaxWidth(), Icons.Rounded.IosShare) {
                    menu = null
                    Sessions.share(ctx, f)
                }
                QuietButton("Delete", Modifier.fillMaxWidth(), Icons.Rounded.DeleteOutline, tint = Ax.Rose) {
                    menu = null
                    Sessions.delete(f)
                    app.tracklap.net.Sync.delete(ctx, f.nameWithoutExtension) // and from your account, so it does not come back
                    tick++
                }
            }
        }
    }
    showMap?.let { m ->
        AlertDialog(
            { showMap = null },
            confirmButton = { TextButton({ showMap = null }) { Text("Close", color = Ax.Ember) } },
            title = { Text(m.name) },
            text = { TrackCanvas(m, Modifier.fillMaxWidth().aspectRatio(1f), key = m.name) },
            containerColor = Ax.Slate,
        )
    }
}

@Composable
fun Badge(text: String) =
    Text(
        text.uppercase(),
        Modifier.clip(RoundedCornerShape(6.dp)).background(Ax.Glow).padding(horizontal = 6.dp, vertical = 2.dp),
        color = Color.White,
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(.8f, androidx.compose.ui.unit.TextUnitType.Sp)),
    )

@Composable
private fun RecorderCard(s: Status, record: (String) -> Unit, ctx: Context) {
    val state = if (!s.on) 0 else if (s.recording) 2 else 1
    val pulse by rememberInfiniteTransition(label = "p").animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "r")
    val colour by animateColorAsState(listOf(Ax.Ember, Ax.Amber, Ax.Rose)[state], tween(500), label = "c")
    Panel(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).glow(colour, if (state == 0) .14f else .26f), padding = 20.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(92.dp).drawBehind {
                    if (state > 0)
                        for (k in 0..1) {
                            val f = (pulse + k * .5f) % 1f
                            drawCircle(colour.copy(alpha = (1 - f) * .45f), size.minDimension / 2 * (.72f + .3f * f), style = Stroke(2.dp.toPx()))
                        }
                },
                contentAlignment = Alignment.Center,
            ) {
                val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val down by press.collectIsPressedAsState()
                Box(
                    Modifier.size(68.dp)
                        .scale(if (down) .92f else 1f)
                        .clip(CircleShape)
                        .background(if (state == 2) Brush.linearGradient(listOf(Ax.Rose, Color(0xFFE11D48))) else Ax.Glow)
                        .clickable(press, null) { record(if (s.on) RecorderService.STOP else RecorderService.READY) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (state == 0) Icons.Rounded.PlayArrow else Icons.Rounded.Stop, if (state == 0) "Get ready" else "Stop", tint = Color.White, modifier = Modifier.size(34.dp))
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                AnimatedContent(state, label = "t", transitionSpec = { (fadeIn() + slideInVertically { it / 3 }) togetherWith fadeOut() }) { st ->
                    Text(
                        when (st) {
                            0 -> "Get ready"
                            1 -> "Armed"
                            else -> "%d:%02d".format(s.seconds / 60, s.seconds % 60)
                        },
                        style = if (st == 2) MaterialTheme.typography.displaySmall.merge(Tabular) else MaterialTheme.typography.headlineMedium,
                    )
                }
                Text(
                    s.problem
                        ?: when (state) {
                            0 -> "Tap, lock the phone and zip it into a chest pocket. Recording starts when you drive off."
                            1 -> "Stand still for 10 seconds, then drive. Recording starts by itself."
                            else -> "Recording. Stops by itself 3 minutes after you park."
                        },
                    color = if (s.problem != null) Ax.Amber else Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        AnimatedVisibility(s.on) {
            Column {
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val acc = s.gpsAccuracy
                    SensorChip(
                        if (acc == null) "Finding GPS" else "GPS ±%.0f m".format(Locale.US, acc),
                        if (acc == null) Ax.Rose else if (acc <= 5) Ax.Mint else if (acc <= 12) Ax.Amber else Ax.Rose,
                    )
                    SensorChip("${s.satellites} satellites" + if (s.dualFrequency) ", L5" else "", if (s.satellites >= 8) Ax.Mint else Ax.Amber)
                    val hz = minOf(s.rates[Chunks.ACCEL] ?: 0, s.rates[Chunks.GYRO] ?: 0)
                    SensorChip("Motion $hz/s", if (hz >= 90) Ax.Mint else if (hz > 0) Ax.Amber else Ax.Rose)
                }
                if (state == 1)
                    TextButton({ record(RecorderService.START) }) { Text("Start recording now", color = Ax.Amber) }
            }
        }
    }
}

@Composable
private fun SensorChip(text: String, colour: Color, modifier: Modifier = Modifier) {
    val a by rememberInfiniteTransition(label = "s").animateFloat(1f, .35f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(colour.copy(alpha = .12f)).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(colour.copy(alpha = if (colour == Ax.Mint) 1f else a)))
        Spacer(Modifier.width(7.dp))
        Text(text, style = MaterialTheme.typography.labelMedium.merge(Tabular), color = Ax.Mist, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Only when Android may stop the recording: one tap to fix. */
@Composable
private fun BatteryNudge() {
    val ctx = LocalContext.current
    var free by remember { mutableStateOf(true) }
    val life = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(life) {
        val o =
            androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME)
                    free = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
            }
        life.lifecycle.addObserver(o)
        onDispose { life.lifecycle.removeObserver(o) }
    }
    AnimatedVisibility(!free) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Ax.Amber.copy(alpha = .12f))
                .border(1.dp, Ax.Amber.copy(alpha = .35f), RoundedCornerShape(18.dp))
                .clickable { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.BatteryAlert, null, tint = Ax.Amber)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Android may stop a long recording", style = MaterialTheme.typography.titleMedium)
                Text("Tap, find Axiom and choose Don't optimise.", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.Rounded.ChevronRight, null, tint = Ax.Fog)
        }
    }
}

@Composable
private fun TrackCard(m: TrackMap, count: Int, onView: () -> Unit, onSurvey: () -> Unit) =
    Panel(padding = 0.dp) {
        Row(Modifier.clickable(onClick = onView).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            TrackCanvas(m, Modifier.size(104.dp), key = m.name)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Overline(if (count > 1) "Your tracks  ·  $count" else "Your track")
                Spacer(Modifier.height(4.dp))
                Text(m.name, style = MaterialTheme.typography.headlineMedium)
                Text("%.0f m  ·  %.1f m wide".format(Locale.US, m.length, m.width), color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Pill("Ready to time", Ax.Mint, dot = true)
            }
        }
        HorizontalDivider(color = Ax.Line)
        Row(Modifier.fillMaxWidth().clickable(onClick = onSurvey).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AddLocationAlt, null, tint = Ax.Fog, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text("Map a new track", color = Ax.Fog, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.ChevronRight, null, tint = Ax.Dim)
        }
    }

@Composable
private fun Tile(icon: ImageVector, title: String, sub: String, modifier: Modifier, onClick: () -> Unit) =
    Panel(modifier, onClick = onClick, padding = 16.dp) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Ax.Ember.copy(alpha = .16f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Ax.Ember, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(sub, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun MyStats(board: List<Board.Result>, me: Board.Driver?, track: String?) {
    if (me == null || track == null) return
    val mine = board.filter { it.driver.id == me.id && it.track == track }
    if (mine.isEmpty()) return
    val best = mine.mapNotNull { it.best?.time }.minOrNull()
    val ever = Board.allTime(board, track)
    val place = ever.indexOfFirst { it.driver.id == me.id } + 1
    Panel {
        Overline("You at $track")
        Spacer(Modifier.height(10.dp))
        Row {
            Stat("Best lap", lap(best), Modifier.weight(1.3f), Ax.Amber)
            Stat("Sessions", "${mine.size}", Modifier.weight(1f))
            Stat("Laps", "${mine.sumOf { it.laps.size }}", Modifier.weight(.8f))
        }
        if (ever.size > 1) {
            Spacer(Modifier.height(10.dp))
            Text("P$place of ${ever.size} on your leaderboard", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun RecordingCard(f: File, s: Sessions.Summary?, working: Boolean, live: Boolean, onClick: () -> Unit, onMore: () -> Unit) =
    Panel(onClick = if (live) null else onClick, padding = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Sessions.nice(f), style = MaterialTheme.typography.titleMedium)
                    if (f.nameWithoutExtension in app.tracklap.net.Sync.onAccount) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Rounded.CloudDone, "Saved to your account", tint = Ax.Mint.copy(alpha = .8f), modifier = Modifier.size(16.dp))
                    }
                    if (Board.isDemo(f)) {
                        Spacer(Modifier.width(8.dp))
                        Pill("Demo · kqubit", Ax.Sky)
                    }
                    app.tracklap.net.Sync.addedBy[f.nameWithoutExtension]?.let {
                        Spacer(Modifier.width(8.dp))
                        Pill("Added by $it", Ax.Sky)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        live -> "Recording now"
                        working -> "Working out your laps…"
                        s == null -> "Tap to see your laps"
                        s.laps.isEmpty() -> "${s.track}  ·  no full laps"
                        else -> "${s.track}  ·  ${s.laps.size} laps" + (s.top?.let { "  ·  top %.0f km/h".format(Locale.US, it) } ?: "")
                    },
                    color = if (live) Ax.Rose else Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            IconButton(onMore) { Icon(Icons.Rounded.MoreVert, "More", tint = Ax.Fog) }
        }
        if (working) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape), color = Ax.Ember, trackColor = Ax.Line)
        }
        if (s != null && s.laps.size > 1) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Overline("Best lap")
                    Text(lap(s.best), style = MaterialTheme.typography.headlineMedium.merge(Tabular), color = Ax.Amber)
                }
                Spacer(Modifier.width(16.dp))
                Sparkline(s.laps, Modifier.weight(1f).height(44.dp))
                s.ideal?.let {
                    Spacer(Modifier.width(16.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Overline("Ideal")
                        Text(lap(it), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = Ax.Mint)
                    }
                }
            }
        }
    }

@Composable
fun ChooseTrack(maps: List<TrackMap>, onDismiss: () -> Unit, onPick: (TrackMap) -> Unit) =
    ModalBottomSheet(onDismiss, containerColor = Ax.Slate.copy(alpha = .97f)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Which track?", style = MaterialTheme.typography.headlineMedium)
            if (maps.isEmpty()) Text("Map a track first.", color = Ax.Fog)
            for (m in maps)
                Panel(onClick = { onPick(m) }, padding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TrackCanvas(m, Modifier.size(56.dp), key = m.name)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(m.name, style = MaterialTheme.typography.titleMedium)
                            Text("%.0f m".format(Locale.US, m.length), color = Ax.Fog)
                        }
                    }
                }
        }
    }
