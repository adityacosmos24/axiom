package app.tracklap.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import app.tracklap.RecorderService
import app.tracklap.net.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun SessionScreen(id: String, nav: NavHostController) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val s = load(id, every = 3000) { api.session(id) }
    Column(Modifier.fillMaxSize()) {
        TopBar(s.value?.optString("title") ?: "Session", { nav.popBackStack() }) {
            s.value?.let { StatusPill(it.optString("status")) }
            Spacer(Modifier.width(12.dp))
        }
        Loaded(s) { j ->
            val me = api.me!!.id
            val hosting = j.optString("hostId") == me
            val riders = j.getJSONArray("riders").objects()
            val mine = riders.firstOrNull { it.optString("userId") == me }
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                item {
                    Text(
                        "${j.optString("trackName")} · ${if (j.optString("kind") == "friends") "with friends" else "hosted by ${j.optString("hostName")}"}",
                        color = Ax.Fog,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
                if (j.optString("status") == "finished") {
                    item { Results(j, me, nav) }
                    if (hosting) item { AddFor(j, riders, me) }
                } else {
                    if (hosting) item { HostPanel(j, riders) }
                    if (hosting) item { AddFor(j, riders, me) }
                    if (mine != null) item { RiderPanel(j, mine) } else if (!hosting) item { WatchPanel(j) }
                    // everyone sees everyone live: the drivers, the host, room-mates and whoever came to watch
                    item {
                        SectionTitle(
                            "Live timing",
                            { Text("${riders.size} driver${if (riders.size == 1) "" else "s"}", color = Ax.Fog, modifier = Modifier.padding(end = 8.dp)) },
                        )
                    }
                    item { PitWall(j) }
                    val watching = j.optJSONArray("watchers")?.objects().orEmpty()
                    if (watching.isNotEmpty())
                        item {
                            Text(
                                "Watching: " + watching.joinToString { it.optString("name") },
                                color = Ax.Fog,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            )
                        }
                }
            }
        }
    }
}

@Composable
fun StatusPill(status: String) =
    when (status) {
        "live" -> Pill("LIVE", Ax.Rose, dot = true)
        "open" -> Pill("OPEN", Ax.Mint, dot = true)
        else -> Pill("FINISHED", Ax.Fog)
    }

/** Someone who can see the race but is not in it (a room-mate, or watching): drive in it, or stay on the pit wall. */
@Composable
private fun WatchPanel(j: JSONObject) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    Panel(Modifier.padding(20.dp)) {
        Overline("You're on the pit wall", Ax.Sky)
        Text("Every driver's lap clock, speed and gap, live. Going out too? Join as a driver.", color = Ax.Fog)
        Spacer(Modifier.height(12.dp))
        PrimaryButton("Drive in this race", Modifier.fillMaxWidth(), Icons.Rounded.SportsMotorsports, busy) {
            scope.launch {
                busy = true
                runCatching { api.joinById(j.getString("id"), watch = false) }.onFailure { err = it.message }
                busy = false
            }
        }
        err?.let { Text(it, color = Ax.Rose, modifier = Modifier.padding(top = 8.dp)) }
    }
}

/** The organiser's view: a code everyone can scan, then the controls to run it. */
@Composable
private fun HostPanel(j: JSONObject, riders: List<JSONObject>) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    val open = j.optString("status") == "open"
    val id = j.getString("id")
    Column(Modifier.padding(20.dp)) {
        AnimatedVisibility(open) {
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(Ax.GlassFill)
                    .glow(alpha = .25f)
                    .border(1.dp, Ax.Line, RoundedCornerShape(28.dp))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Overline("Scan to join", Ax.Amber)
                Spacer(Modifier.height(16.dp))
                Box(Modifier.size(230.dp).clip(RoundedCornerShape(24.dp)).background(Color.White).padding(18.dp)) {
                    QrCode(j.getString("joinUrl"), Modifier.fillMaxSize())
                }
                Spacer(Modifier.height(18.dp))
                Text("or enter code", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                Text(
                    j.getString("code").chunked(3).joinToString("  "),
                    style = MaterialTheme.typography.displaySmall.merge(Tabular).copy(letterSpacing = 6.sp),
                    color = Ax.Mist,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Friends open Axiom, tap Race, then Join a race to drive or Watch a race for the pit wall.",
                    color = Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        when (j.optString("status")) {
            "open" ->
                PrimaryButton(
                    if (riders.isEmpty()) "Start without riders"
                    else "Start the session · ${riders.size} rider${if (riders.size == 1) "" else "s"}",
                    Modifier.fillMaxWidth(),
                    Icons.Rounded.Flag,
                    busy,
                ) {
                    scope.launch {
                        busy = true
                        runCatching { api.start(id) }
                        busy = false
                    }
                }
            "live" ->
                PrimaryButton("End the session", Modifier.fillMaxWidth(), Icons.Rounded.SportsScore, busy) {
                    scope.launch {
                        busy = true
                        runCatching { api.end(id) }
                        busy = false
                    }
                }
        }
        Spacer(Modifier.height(10.dp))
        if (adding) {
            Field(email, { email = it }, "Rider's email", icon = Icons.Rounded.AlternateEmail)
            Spacer(Modifier.height(8.dp))
            QuietButton("Add rider", Modifier.fillMaxWidth()) {
                scope.launch {
                    runCatching { api.addRider(id, email.trim()) }
                        .onSuccess {
                            email = ""
                            adding = false
                            note = null
                        }
                        .onFailure { note = it.message }
                }
            }
        } else QuietButton("Add a rider by email", Modifier.fillMaxWidth(), Icons.Rounded.PersonAdd) { adding = true }
        note?.let { Text(it, color = Ax.Rose, modifier = Modifier.padding(top = 8.dp)) }
    }
}

/**
 * The host's fix for a driver whose laps never arrived (a flat phone, an old app, never signed in): pick their recording file, and it
 * goes onto their account as their laps in this race. A driver's own upload always wins over it.
 */
@Composable
private fun AddFor(j: JSONObject, riders: List<JSONObject>, me: String) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val scope = rememberCoroutineScope()
    val id = j.getString("id")
    val missing =
        riders.filter { r ->
            r.optString("userId") != me &&
                (r.optString("status") in setOf("joined", "ready", "driving", "failed") || !r.isNull("addedBy") && r.optString("status") != "uploaded")
        }
    if (missing.isEmpty()) return
    var forWho by remember { mutableStateOf<JSONObject?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val r = forWho
            if (uri == null || r == null) return@rememberLauncherForActivityResult
            scope.launch {
                busy = r.optString("userId")
                note = null
                runCatching {
                        val shown =
                            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                                if (it.moveToFirst()) it.getString(0) else null
                            } ?: "recording.trk"
                        val name = shown.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_.-]"), "_").trimStart('.').take(80).ifEmpty { "recording" }
                        val f = java.io.File(ctx.cacheDir, "$name.trk")
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                        }
                        try {
                            api.addRiderRecording(id, r.getString("userId"), f)
                        } finally {
                            f.delete()
                        }
                    }
                    .onSuccess { note = "Added for ${r.optString("name")}: their laps appear in a minute" }
                    .onFailure { note = it.message ?: "That did not work" }
                busy = null
            }
        }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        Overline("Laps missing?")
        Spacer(Modifier.height(6.dp))
        Text(
            "If a driver's phone could not send their laps, add their recording (.trk) here. It goes onto their account as their laps in this race.",
            color = Ax.Fog,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        missing.forEach { r ->
            QuietButton(
                if (busy == r.optString("userId")) "Sending ${r.optString("name")}'s recording…"
                else if (!r.isNull("addedBy")) "Replace ${r.optString("name")}'s recording"
                else "Add recording for ${r.optString("name")}",
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                Icons.Rounded.UploadFile,
            ) {
                if (busy == null) {
                    forWho = r
                    pick.launch(arrayOf("*/*"))
                }
            }
        }
        note?.let { Text(it, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp)) }
    }
}

/** The rider's view: one clear next step at a time. */
@Composable
private fun RiderPanel(j: JSONObject, mine: JSONObject) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = j.getString("id")
    var status by remember { mutableStateOf(RecorderService.status) }
    LaunchedEffect(Unit) {
        while (true) {
            status = RecorderService.status
            delay(250)
        }
    }
    val linked = SessionLink.current(ctx) == id && status.on
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val uploaded = mine.optString("status") in setOf("uploaded", "processed", "failed")
    val perms =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
            if (got[Manifest.permission.ACCESS_FINE_LOCATION] == true)
                scope.launch {
                    busy = true
                    runCatching {
                            SessionLink.prepare(ctx, id, j.getString("trackId"), j.getString("trackName"))
                            RecorderService.send(ctx, RecorderService.READY)
                        }
                        .onFailure { note = it.message }
                    busy = false
                }
            else note = "Lap times need your precise location."
        }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
        Steps(
            when {
                uploaded -> 3
                linked && status.recording -> 2
                linked -> 1
                else -> 0
            }
        )
        Spacer(Modifier.height(16.dp))
        AnimatedContent(
            when {
                uploaded -> "done"
                linked -> "drive"
                else -> "ready"
            },
            transitionSpec = { (fadeIn(tween(300)) + slideInVertically { it / 6 }) togetherWith fadeOut(tween(200)) },
            label = "step",
        ) { step ->
            when (step) {
                "ready" ->
                    Panel {
                        Text("Get ready to drive", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Zip your phone into a tight chest pocket. Recording starts by itself when you move, and lap times and turn calls come through your earphones.",
                            color = Ax.Fog,
                        )
                        Spacer(Modifier.height(16.dp))
                        PrimaryButton("Get ready", Modifier.fillMaxWidth(), Icons.Rounded.PlayArrow, busy) {
                            perms.launch(
                                buildList {
                                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    .toTypedArray()
                            )
                        }
                    }
                "drive" ->
                    LiveCard(status) {
                        scope.launch {
                            busy = true
                            note = runCatching { SessionLink.finish(ctx) }.getOrElse { it.message }
                            busy = false
                        }
                    }
                else ->
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (mine.optString("status") == "processed") Icon(Icons.Rounded.CheckCircle, null, tint = Ax.Mint)
                            else CircularProgressIndicator(Modifier.size(22.dp), color = Ax.Ember, strokeWidth = 2.5.dp)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    when (mine.optString("status")) {
                                        "processed" -> "Your laps are ready"
                                        "failed" -> "We couldn't read that recording"
                                        else -> "Working out your laps"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    when (mine.optString("status")) {
                                        "processed" -> "Best ${lap(mine.num("bestLap"))}. Full results when the session ends."
                                        "failed" -> mine.optString("error")
                                        else -> "Every sensor, every lap. Usually under a minute."
                                    },
                                    color = Ax.Fog,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
            }
        }
        note?.let { Text(it, color = Ax.Fog, modifier = Modifier.padding(top = 10.dp)) }
    }
}

@Composable
private fun Steps(at: Int) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        listOf("Joined", "Ready", "Driving", "Results").forEachIndexed { i, label ->
            val on = i <= at
            val c by animateColorAsState(if (on) Ax.Ember else Ax.Raised, tween(400), label = "c")
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(c), contentAlignment = Alignment.Center) {
                    if (i < at) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.height(4.dp))
                Text(label, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = .4.sp), color = if (on) Ax.Mist else Ax.Dim)
            }
            if (i < 3)
                Box(
                    Modifier.weight(1f)
                        .padding(horizontal = 4.dp)
                        .padding(bottom = 18.dp)
                        .height(2.dp)
                        .background(if (i < at) Ax.Ember else Ax.Raised)
                )
        }
    }

/** While driving: big numbers for whoever holds the phone between runs. */
@Composable
private fun LiveCard(s: app.tracklap.Status, onFinish: () -> Unit) {
    val live = s.live
    var now by remember { mutableDoubleStateOf(0.0) }
    LaunchedEffect(Unit) {
        while (true) {
            now = android.os.SystemClock.elapsedRealtimeNanos() / 1e9
            delay(50)
        }
    }
    Panel(padding = 22.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(if (s.recording) "RECORDING" else "READY", if (s.recording) Ax.Rose else Ax.Mint, dot = true)
            Spacer(Modifier.weight(1f))
            Text("${"%.0f".format(s.speed * 3.6)} km/h", color = Ax.Fog, style = MaterialTheme.typography.titleMedium.merge(Tabular))
        }
        Spacer(Modifier.height(14.dp))
        Overline(live?.start?.let { "Lap ${live.laps.size + 1}" } ?: "Waiting for the finish line")
        Text(
            live?.start?.let { lap(now - it).dropLast(1) } ?: "0:00.0",
            style = MaterialTheme.typography.displayLarge.merge(Tabular).copy(fontSize = 56.sp),
            color = Ax.Mist,
        )
        live?.delta?.let {
            Text(
                (if (it < 0) "−" else "+") + "%.1f".format(kotlin.math.abs(it)),
                color = if (it < 0) Ax.Mint else Ax.Rose,
                style = MaterialTheme.typography.titleLarge.merge(Tabular),
            )
        }
        live?.call?.let {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.RecordVoiceOver, null, tint = Ax.Amber, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(it, color = Ax.Amber)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row {
            Stat("Last", lap(live?.laps?.lastOrNull()?.time), Modifier.weight(1f))
            Stat("Best", lap(live?.best?.time), Modifier.weight(1f), Ax.Amber)
            Stat("Laps", "${live?.laps?.size ?: 0}", Modifier.weight(1f))
        }
        Spacer(Modifier.height(18.dp))
        QuietButton("I've finished · upload my laps", Modifier.fillMaxWidth(), Icons.Rounded.CloudUpload, onClick = onFinish)
    }
}

@Composable
private fun RiderRow(r: JSONObject, i: Int) {
    val color = Ax.racer[i % Ax.racer.size]
    val live = r.optJSONObject("live")
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "${r.optInt("position")}",
            style = MaterialTheme.typography.titleMedium.merge(Tabular),
            color = Ax.Fog,
            modifier = Modifier.width(24.dp),
        )
        Avatar(r.optString("name"), color, 38.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(r.optString("name"), style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    live != null -> "Lap ${live.optInt("lap")} · last ${lap(live.num("last"))}"
                    else ->
                        when (r.optString("status")) {
                            "joined" -> "Joined"
                            "driving" -> "Driving"
                            "uploaded" -> "Working out laps"
                            "processed" ->
                                "${r.optJSONArray("laps")?.length() ?: 0} laps" +
                                    (r.optString("addedBy").takeIf { !r.isNull("addedBy") && it.isNotEmpty() }?.let { " · added by $it" } ?: "")
                            "failed" -> r.optString("error").takeIf { !r.isNull("error") && it.isNotEmpty() } ?: "Recording unreadable"
                            else -> r.optString("status")
                        }
                },
                color = Ax.Fog,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(lap(r.num("bestLap") ?: live?.num("best")), style = MaterialTheme.typography.titleMedium.merge(Tabular))
            r.num("gap")?.let { if (it > 0) Text(gap(it), color = Ax.Fog, style = MaterialTheme.typography.bodyMedium.merge(Tabular)) }
        }
    }
}

/** After the session: who won, how you did, where to find time, and the replay. */
@Composable
private fun Results(j: JSONObject, me: String, nav: NavHostController) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val riders = j.getJSONArray("riders").objects().filter { it.num("bestLap") != null }
    val mine = riders.firstOrNull { it.optString("userId") == me }
    val w = j.optJSONObject("weather")
    Column(Modifier.padding(20.dp)) {
        if (riders.isEmpty()) {
            Empty(Icons.Rounded.HourglassTop, "Results are on the way", "They appear as riders upload their laps.")
            return@Column
        }
        Podium(riders.take(3))
        Spacer(Modifier.height(18.dp))
        PrimaryButton(
            if (opening) "Building the replay" else "Watch the 3D replay",
            Modifier.fillMaxWidth(),
            Icons.Rounded.ViewInAr,
            opening,
        ) {
            scope.launch {
                opening = true
                runCatching { openReplay(api, ctx, nav, j.getString("id")) }.onFailure { err = it.message }
                opening = false
            }
        }
        err?.let { Text(it, color = Ax.Rose, modifier = Modifier.padding(top = 8.dp)) }
        w?.let {
            Spacer(Modifier.height(10.dp))
            Text(
                "${"%.0f".format(it.optDouble("temp_c"))}°C, ${it.optString("condition")} · wind ${"%.0f".format(it.optDouble("wind_ms") * 3.6)} km/h",
                color = Ax.Fog,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        if (mine != null) {
            Spacer(Modifier.height(24.dp))
            YourSession(mine, riders, j.getString("id"))
        }
        Spacer(Modifier.height(24.dp))
        Text("Everyone", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        riders.forEachIndexed { i, r -> RiderRow(r, i) }
    }
}

@Composable
private fun Podium(top: List<JSONObject>) {
    val order = listOfNotNull(top.getOrNull(1)?.let { it to 2 }, top.getOrNull(0)?.let { it to 1 }, top.getOrNull(2)?.let { it to 3 })
    var grown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(150)
        grown = true
    }
    Row(Modifier.fillMaxWidth().height(230.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        order.forEach { (r, place) ->
            val h by
                animateDpAsState(
                    if (grown)
                        (when (place) {
                                1 -> 120
                                2 -> 88
                                else -> 64
                            })
                            .dp
                    else 0.dp,
                    spring(dampingRatio = .7f, stiffness = 120f),
                    label = "h",
                )
            val color = if (place == 1) Ax.Amber else if (place == 2) Color(0xFFC7CDD6) else Color(0xFFCD8B5A)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(r.optString("name"), color, if (place == 1) 52.dp else 44.dp)
                Spacer(Modifier.height(6.dp))
                Text(r.optString("name"), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(lap(r.num("bestLap")), style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = Ax.Fog)
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .height(h)
                        .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                        .background(color.copy(alpha = .16f))
                        .border(1.dp, color.copy(alpha = .35f), RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Text("$place", style = MaterialTheme.typography.displaySmall, color = color, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun YourSession(mine: JSONObject, all: List<JSONObject>, session: String) {
    val api = Api.get(LocalContext.current)
    val words = load(session) { api.coach(session) }
    val laps = mine.optJSONArray("laps")?.objects().orEmpty()
    val times = laps.map { it.optDouble("time") }
    val best = times.minOrNull() ?: 0.0
    val worst = times.maxOrNull() ?: 1.0
    val sum = mine.optJSONObject("summary")
    val pos = all.indexOf(mine) + 1
    var openLaps by remember { mutableStateOf(false) }
    Text("Your session", style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(Modifier.weight(1f)) { Stat("Position", "$pos", accent = if (pos == 1) Ax.Amber else Ax.Mist, sub = "of ${all.size}") }
        Panel(Modifier.weight(1f)) {
            Stat("Best lap", lap(best), accent = Ax.Amber, sub = mine.num("gap")?.takeIf { it > 0 }?.let { gap(it) } ?: "Fastest")
        }
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Panel(Modifier.weight(1f)) { Stat("Top speed", "${"%.0f".format(sum?.optDouble("top_kmh") ?: 0.0)}", sub = "km/h") }
        Panel(Modifier.weight(1f)) {
            val spread = if (times.size > 2) times.sorted().let { it[it.size * 3 / 4] - it[0] } else 0.0
            Stat("Consistency", "±%.2f".format(spread / 2), sub = "seconds")
        }
    }
    // laps as bars: shorter is better, the best one glows
    Spacer(Modifier.height(16.dp))
    Panel(onClick = { openLaps = !openLaps }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Laps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(if (openLaps) "Hide sectors" else "Show sectors", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(10.dp))
        laps.forEachIndexed { i, l ->
            val t = l.optDouble("time")
            val f = if (worst > best) ((t - best) / (worst - best)).toFloat() else 0f
            val isBest = t == best
            val grow by animateFloatAsState(1f, tween(600, delayMillis = 60 * i), label = "bar")
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${l.optInt("number")}",
                    color = Ax.Fog,
                    modifier = Modifier.width(22.dp),
                    style = MaterialTheme.typography.bodyMedium.merge(Tabular),
                )
                Box(Modifier.weight(1f).height(10.dp).clip(CircleShape).background(Ax.Raised)) {
                    Box(
                        Modifier.fillMaxHeight()
                            .fillMaxWidth((1f - .6f * f) * grow)
                            .clip(CircleShape)
                            .background(if (isBest) Ax.Glow else androidx.compose.ui.graphics.SolidColor(Ax.Fog.copy(alpha = .5f)))
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(lap(t), style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = if (isBest) Ax.Amber else Ax.Mist)
                if (l.optBoolean("off_track")) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Rounded.Warning, "Possibly off track", tint = Ax.Rose, modifier = Modifier.size(14.dp))
                }
            }
            AnimatedVisibility(openLaps) {
                Text(
                    l.optJSONArray("sectors")?.let { s ->
                        (0 until s.length()).joinToString("   ") { "S${it + 1} %.2f".format(s.getDouble(it)) }
                    } ?: "",
                    color = Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium.merge(Tabular),
                    modifier = Modifier.padding(start = 22.dp, bottom = 4.dp),
                )
            }
        }
    }
    // coaching: the few corners where the most time went, in plain words
    val tips = sum?.optJSONArray("tips")?.objects().orEmpty().sortedByDescending { it.optDouble("loss") }.take(3)
    if (tips.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Lightbulb, null, tint = Ax.Amber)
                Spacer(Modifier.width(10.dp))
                Text("Where to find time", style = MaterialTheme.typography.titleMedium)
            }
            words.value
                ?.optString("text")
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodyLarge, color = Ax.Mist)
                }
            tips.forEach { t ->
                Spacer(Modifier.height(12.dp))
                Row {
                    Text("Turn ${t.optInt("corner")}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(72.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${"%.2f".format(t.optDouble("loss"))} s lost on lap ${t.optInt("lap")}",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            t.optJSONArray("reasons")
                                ?.let { r -> (0 until r.length()).joinToString(", ") { r.getString(it) } }
                                ?.replaceFirstChar { it.uppercase() } + " than your best lap.",
                            color = Ax.Fog,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
    // the line the track allows: what it is worth, and where
    val ideal = sum?.optJSONObject("ideal")
    if (ideal != null && ideal.optDouble("gain", 0.0) >= 0.05) {
        Spacer(Modifier.height(16.dp))
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Route, null, tint = Ax.Amber)
                Spacer(Modifier.width(10.dp))
                Text("The ideal line", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "About ${"%.1f".format(ideal.optDouble("gain"))} s a lap: a ${"%.2f".format(ideal.optDouble("ideal_time"))} s lap against your best ${"%.2f".format(ideal.optDouble("best_time"))} s.",
                style = MaterialTheme.typography.bodyLarge,
                color = Ax.Mist,
            )
            ideal.optJSONArray("corners")?.objects().orEmpty().take(3).forEach { c ->
                Spacer(Modifier.height(8.dp))
                Row {
                    Text("Turn ${c.optInt("corner")}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(72.dp))
                    Text(
                        "${"%.2f".format(c.optDouble("gain"))} s, carrying ${"%.0f".format(c.optDouble("ideal_min_kmh"))} km/h through it (you: ${"%.0f".format(c.optDouble("min_kmh"))})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ax.Fog,
                    )
                }
            }
        }
    }
    // how each corner went on the best lap
    val bc = sum?.optJSONArray("best_corners")?.objects().orEmpty()
    if (bc.isNotEmpty()) {
        Spacer(Modifier.height(16.dp))
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.SportsScore, null, tint = Ax.Amber)
                Spacer(Modifier.width(10.dp))
                Text("Corners on your best lap", style = MaterialTheme.typography.titleMedium)
            }
            val kerbs = sum?.optJSONArray("kerbs")?.objects().orEmpty().associateBy { it.optInt("corner") }
            bc.forEach { c ->
                Spacer(Modifier.height(8.dp))
                val brake = if (c.isNull("brake_at")) "lift" else "brake ${"%.0f".format(c.optDouble("brake_at"))} m before"
                val k = kerbs[c.optInt("corner")]?.optInt("hits") ?: 0
                Row {
                    Text("T${c.optInt("corner")}", style = MaterialTheme.typography.titleMedium.merge(Tabular), modifier = Modifier.width(44.dp))
                    Text(
                        "${"%.0f".format(c.optDouble("entry_kmh"))} → ${"%.0f".format(c.optDouble("min_kmh"))} → ${"%.0f".format(c.optDouble("exit_kmh"))} km/h · $brake · ${"%.1f".format(c.optDouble("lateral_peak_g"))} g" +
                            (if (k > 0) " · kerb ×$k in session" else ""),
                        style = MaterialTheme.typography.bodyMedium.merge(Tabular),
                        color = Ax.Fog,
                    )
                }
            }
        }
    }
}

/** Start a session with friends (or, for an owner, at their track): pick the track, name it, share the code. */
@Composable
fun NewSessionScreen(nav: NavHostController, room: String?) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    val tracks = load { api.tracks().objects() }
    var track by remember { mutableStateOf(pendingTrack.also { pendingTrack = null }) }
    var title by remember { mutableStateOf("Laps with friends") }
    var driving by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Start a race", { nav.popBackStack() })
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(20.dp)) {
            item {
                Field(title, { title = it }, "Name", icon = Icons.Rounded.Edit)
                Spacer(Modifier.height(20.dp))
                Overline("You")
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for ((on, label, icon) in listOf(
                        Triple(true, "I'm driving", Icons.Rounded.SportsMotorsports),
                        Triple(false, "I'm watching", Icons.Rounded.Visibility),
                    )) {
                        val chosen = driving == on
                        Row(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (chosen) Ax.Ember.copy(alpha = .12f) else Ax.Glass)
                                .border(1.dp, if (chosen) Ax.Ember else Ax.Line, RoundedCornerShape(18.dp))
                                .clickable { driving = on }
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(icon, null, tint = if (chosen) Ax.Ember else Ax.Fog)
                            Spacer(Modifier.width(10.dp))
                            Text(label, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                Text(
                    if (driving) "Your laps go on the board with everyone's." else "You run the race from the pit wall: everyone's laps live, none of your own.",
                    color = Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Spacer(Modifier.height(20.dp))
                Overline("Track")
                Spacer(Modifier.height(10.dp))
            }
            item { Loaded(tracks) {} }
            itemsIndexed(tracks.value.orEmpty()) { i, t ->
                val on = track == t.getString("id")
                Appear(i) {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (on) Ax.Ember.copy(alpha = .12f) else Ax.Glass)
                            .border(1.dp, if (on) Ax.Ember else Ax.Line, RoundedCornerShape(18.dp))
                            .clickable { track = t.getString("id") }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TrackShape(t.getString("id"), size = 48.dp, color = if (on) Ax.Ember else Ax.Fog)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.getString("name"), style = MaterialTheme.typography.titleMedium)
                            Text(
                                "%.0f m · %s".format(t.optDouble("lengthM"), t.optString("city")),
                                color = Ax.Fog,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        if (on) Icon(Icons.Rounded.CheckCircle, null, tint = Ax.Ember)
                    }
                }
            }
        }
        Column(Modifier.padding(20.dp).navigationBarsPadding()) {
            err?.let { Text(it, color = Ax.Rose, modifier = Modifier.padding(bottom = 8.dp)) }
            PrimaryButton("Create and show the code", Modifier.fillMaxWidth(), Icons.Rounded.QrCode2, busy, enabled = track != null) {
                scope.launch {
                    busy = true
                    runCatching { api.createSession(track!!, title.ifBlank { "Session" }, room?.takeIf { it.isNotBlank() }, driving) }
                        .onSuccess { nav.navigate("session/${it.getString("id")}") { popUpTo("home") } }
                        .onFailure { err = it.message }
                    busy = false
                }
            }
        }
    }
}
