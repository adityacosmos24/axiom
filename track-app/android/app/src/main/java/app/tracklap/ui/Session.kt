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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    val s = load(id, every = 2500) { api.session(id) }
    LaunchedEffect(id) { SessionLink.follow(ctx) } // this phone, if it is on the grid, follows the race by itself
    Column(Modifier.fillMaxSize()) {
        TopBar(s.value?.optString("title") ?: "Race", { nav.popBackStack() }) {
            s.value?.let { StatusPill(it.optString("status")) }
            Spacer(Modifier.width(12.dp))
        }
        Loaded(s) { j ->
            val me = api.me!!.id
            val hosting = j.optString("hostId") == me
            val riders = j.getJSONArray("riders").objects()
            val mine = riders.firstOrNull { it.optString("userId") == me }
            val status = j.optString("status")
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                item {
                    Text(
                        "${j.optString("trackName")} · created by ${if (hosting) "you" else j.optString("hostName")}",
                        color = Ax.Fog,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
                item {
                    Box(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                        Steps(
                            when (status) {
                                "open" -> 0
                                "live" -> 1
                                else -> 2
                            },
                            listOf("On the grid", "Racing", "Results"),
                        )
                    }
                }
                when (status) {
                    "open" -> {
                        if (mine != null) item { ReadyPanel(j, mine) { s.reload() } } else if (!hosting) item { WatchPanel(j) }
                        item { Grid(j, riders, me, hosting) { s.reload() } }
                        if (hosting) item { StartPanel(j, riders) { s.reload() } }
                    }
                    "live" -> {
                        if (mine != null) item { DrivingPanel(j, mine) } else if (!hosting) item { WatchPanel(j) }
                        item {
                            SectionTitle(
                                "Live timing",
                                { Text("${riders.size} driver${if (riders.size == 1) "" else "s"}", color = Ax.Fog, modifier = Modifier.padding(end = 8.dp)) },
                            )
                        }
                        item { PitWall(j) }
                        if (hosting) item { EndPanel(j) { s.reload() } }
                    }
                    else -> item { Results(j, me, nav) }
                }
                if (hosting && status != "open") item { AddFor(j, riders, me) }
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

/** Arms this phone for race [j]: precise location, the race's track timed, the recorder waiting; then [after]. */
@Composable
private fun rememberArm(j: JSONObject, onError: (String?) -> Unit, after: suspend () -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val perms =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
            if (got[Manifest.permission.ACCESS_FINE_LOCATION] == true)
                scope.launch {
                    runCatching {
                            SessionLink.prepare(ctx, j.getString("id"), j.getString("trackId"), j.getString("trackName"))
                            RecorderService.send(ctx, RecorderService.READY)
                            after()
                        }
                        .onSuccess { onError(null) }
                        .onFailure { onError(it.message) }
                }
            else onError("Lap times need your precise location.")
        }
    return {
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

/** This phone's recorder, four times a second. */
@Composable
private fun recorder(): app.tracklap.Status {
    var status by remember { mutableStateOf(RecorderService.status) }
    LaunchedEffect(Unit) {
        while (true) {
            status = RecorderService.status
            delay(250)
        }
    }
    return status
}

/** On the grid, before the start: tap ready once, and the phone does the rest. */
@Composable
private fun ReadyPanel(j: JSONObject, mine: JSONObject, onChange: () -> Unit) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val scope = rememberCoroutineScope()
    val id = j.getString("id")
    val status = recorder()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val armed = SessionLink.current(ctx) == id && status.on
    val ready = mine.optString("status") == "ready"
    val arm =
        rememberArm(j, { note = it; busy = false }) {
            api.ready(id, true)
            busy = false
            onChange()
        }
    Column(Modifier.padding(horizontal = 20.dp)) {
        AnimatedContent(ready && armed, transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) }, label = "ready") { on ->
            if (on)
                Panel(Modifier.glow(Ax.Mint, .18f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = Ax.Mint, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("You're ready", style = MaterialTheme.typography.titleLarge)
                            Text("Waiting for ${j.optString("hostName")} to start the race.", color = Ax.Fog)
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Phone in a zipped chest pocket, earphones in. It starts recording when the race starts and uploads your laps when it ends.",
                        color = Ax.Fog,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    QuietButton("Not ready", Modifier.fillMaxWidth(), Icons.Rounded.Undo) {
                        scope.launch {
                            runCatching { api.ready(id, false) }.onFailure { note = it.message }
                            SessionLink.clear(ctx)
                            RecorderService.send(ctx, RecorderService.STOP)
                            onChange()
                        }
                    }
                }
            else
                Panel {
                    Text(if (ready) "Arm this phone" else "Get ready", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (ready) "You're on the grid as ready, but this phone isn't armed yet. Tap to arm it."
                        else "When you're in the kart: tap I'm ready. Your phone records from the start and uploads your laps at the end, by itself.",
                        color = Ax.Fog,
                    )
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("I'm ready", Modifier.fillMaxWidth(), Icons.Rounded.Flag, busy) {
                        busy = true
                        arm()
                    }
                    if (j.optString("hostId") != mine.optString("userId"))
                        TextButton(
                            {
                                scope.launch {
                                    runCatching { api.leave(id, mine.getString("userId")) }.onFailure { note = it.message }
                                    onChange()
                                }
                            },
                            Modifier.align(Alignment.CenterHorizontally),
                        ) {
                            Text("Leave this race", color = Ax.Fog)
                        }
                }
        }
        note?.let { Text(it, color = Ax.Rose, modifier = Modifier.padding(top = 8.dp)) }
    }
}

/** Who's on the grid, and who's ready. */
@Composable
private fun Grid(j: JSONObject, riders: List<JSONObject>, me: String, hosting: Boolean, onChange: () -> Unit) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    val ready = riders.count { it.optString("status") == "ready" }
    SectionTitle(
        "On the grid",
        { Text("$ready of ${riders.size} ready", color = if (riders.isNotEmpty() && ready == riders.size) Ax.Mint else Ax.Fog, modifier = Modifier.padding(end = 8.dp)) },
    )
    if (riders.isEmpty())
        Text("Nobody yet. Invite your friends below.", color = Ax.Fog, modifier = Modifier.padding(horizontal = 20.dp))
    riders.forEachIndexed { i, r ->
        val on = r.optString("status") == "ready"
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(r.optString("name"), Ax.racer[i % Ax.racer.size], 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.optString("name") + if (r.optString("userId") == me) " (you)" else "", style = MaterialTheme.typography.titleMedium)
                if (r.optString("userId") == j.optString("hostId")) Text("Created the race", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
            }
            if (on) Pill("READY", Ax.Mint, dot = true) else Pill("NOT READY", Ax.Dim)
            if (hosting && r.optString("userId") != me)
                IconButton({
                    scope.launch {
                        runCatching { api.leave(j.getString("id"), r.getString("userId")) }
                        onChange()
                    }
                }) {
                    Icon(Icons.Rounded.Close, "Take ${r.optString("name")} off the grid", tint = Ax.Dim, modifier = Modifier.size(18.dp))
                }
        }
    }
}

/** The race's creator, before the start: invite friends, share the code, and start once everyone is ready. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StartPanel(j: JSONObject, riders: List<JSONObject>, onChange: () -> Unit) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val scope = rememberCoroutineScope()
    val id = j.getString("id")
    var inviting by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf(false) }
    var anyway by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val waiting = riders.count { it.optString("status") != "ready" }
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Invite friends", Modifier.weight(1f), Icons.Rounded.PersonAdd) { inviting = true }
            QuietButton(if (code) "Hide code" else "Join code", Modifier.weight(1f), Icons.Rounded.QrCode2) { code = !code }
        }
        AnimatedVisibility(code) { JoinCode(j) }
        Spacer(Modifier.height(4.dp))
        PrimaryButton(
            when {
                riders.isEmpty() -> "Invite someone to start"
                waiting == 0 -> "Start the race"
                else -> "Waiting for $waiting driver${if (waiting == 1) "" else "s"}"
            },
            Modifier.fillMaxWidth(),
            Icons.Rounded.SportsScore,
            busy,
            enabled = riders.isNotEmpty() && waiting == 0,
        ) {
            scope.launch {
                busy = true
                runCatching { api.start(id) }.onFailure { note = it.message }
                busy = false
                onChange()
            }
        }
        if (riders.isNotEmpty() && waiting > 0)
            TextButton({ anyway = true }, Modifier.align(Alignment.CenterHorizontally)) { Text("Start without them", color = Ax.Fog) }
        note?.let { Text(it, color = Ax.Rose) }
    }
    if (anyway)
        AlertDialog(
            { anyway = false },
            confirmButton = {
                TextButton({
                    anyway = false
                    scope.launch {
                        runCatching { api.start(id) }.onFailure { note = it.message }
                        onChange()
                    }
                }) { Text("Start", color = Ax.Ember) }
            },
            dismissButton = { TextButton({ anyway = false }) { Text("Wait", color = Ax.Fog) } },
            title = { Text("Start without everyone?") },
            text = { Text("$waiting driver${if (waiting == 1) " isn't" else "s aren't"} ready. Their phones won't record until they tap ready.") },
            containerColor = Ax.Slate,
        )
    if (inviting) {
        val friends = load { api.friends().objects() }
        var chosen by remember { mutableStateOf(setOf<String>()) }
        var email by remember { mutableStateOf("") }
        val taken = riders.map { it.optString("userId") }.toSet()
        ModalBottomSheet({ inviting = false }, containerColor = Ax.Slate.copy(alpha = .97f)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Invite friends", style = MaterialTheme.typography.headlineMedium)
                Loaded(friends) { f ->
                    if (f.isEmpty()) Text("No friends yet: add them on your dashboard, or by email here.", color = Ax.Fog)
                    else FriendPicker(f, taken, chosen) { chosen = if (it in chosen) chosen - it else chosen + it }
                }
                PrimaryButton(
                    if (chosen.isEmpty()) "Pick friends" else "Invite ${chosen.size}",
                    Modifier.fillMaxWidth(),
                    Icons.Rounded.PersonAdd,
                    enabled = chosen.isNotEmpty(),
                ) {
                    scope.launch {
                        runCatching { api.invite(id, chosen.toList()) }.onFailure { note = it.message }
                        inviting = false
                        onChange()
                    }
                }
                Spacer(Modifier.height(6.dp))
                Overline("Someone else")
                Field(email, { email = it }, "Their email", icon = Icons.Rounded.AlternateEmail)
                QuietButton("Invite by email", Modifier.fillMaxWidth()) {
                    scope.launch {
                        runCatching { api.addRider(id, email.trim()) }
                            .onSuccess {
                                inviting = false
                                onChange()
                            }
                            .onFailure { note = it.message }
                    }
                }
                note?.let { Text(it, color = Ax.Rose) }
            }
        }
    }
}

/** The QR code and the code: for anyone not yet a friend. */
@Composable
private fun JoinCode(j: JSONObject) =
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
        Box(Modifier.size(210.dp).clip(RoundedCornerShape(24.dp)).background(Color.White).padding(16.dp)) {
            QrCode(j.getString("joinUrl"), Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(16.dp))
        Text("or enter code", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
        Text(
            j.getString("code").chunked(3).joinToString("  "),
            style = MaterialTheme.typography.displaySmall.merge(Tabular).copy(letterSpacing = 6.sp),
            color = Ax.Mist,
        )
        Spacer(Modifier.height(6.dp))
        Text("On their dashboard: Join with a code.", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }

/** The race is on: this driver's lap clock, or how their laps are coming along. */
@Composable
private fun DrivingPanel(j: JSONObject, mine: JSONObject) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val id = j.getString("id")
    val status = recorder()
    var note by remember { mutableStateOf<String?>(null) }
    val linked = SessionLink.current(ctx) == id && status.on
    val done = mine.optString("status") in setOf("uploaded", "processed", "failed")
    val arm = rememberArm(j, { note = it }) { RecorderService.send(ctx, RecorderService.START) }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        when {
            linked ->
                LiveCard(status) {
                    scope.launch { note = runCatching { SessionLink.finish(ctx) }.getOrElse { it.message } }
                }
            done -> LapsComing(mine)
            else ->
                Panel {
                    Text("This phone isn't recording", style = MaterialTheme.typography.titleLarge)
                    Text("Driving now? Start it and your laps go on the board with everyone's.", color = Ax.Fog)
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton("Start recording", Modifier.fillMaxWidth(), Icons.Rounded.FiberManualRecord) { arm() }
                }
        }
        (note ?: SessionLink.note)?.let { Text(it, color = Ax.Fog, modifier = Modifier.padding(top = 10.dp)) }
    }
}

@Composable
private fun LapsComing(mine: JSONObject) =
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (mine.optString("status") == "processed") Icon(Icons.Rounded.CheckCircle, null, tint = Ax.Mint)
            else CircularProgressIndicator(Modifier.size(22.dp), color = Ax.Ember, strokeWidth = 2.5.dp)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    when (mine.optString("status")) {
                        "processed" -> "Your laps are in"
                        "failed" -> "We couldn't read that recording"
                        else -> "Working out your laps"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    when (mine.optString("status")) {
                        "processed" -> "Best ${lap(mine.num("bestLap"))}. The leaderboard is up when the race ends."
                        "failed" -> mine.optString("error")
                        else -> "Every sensor, every lap. Usually under a minute."
                    },
                    color = Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }

/** The race's creator, while it runs: one button ends it for everyone. */
@Composable
private fun EndPanel(j: JSONObject, onChange: () -> Unit) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.padding(20.dp)) {
        PrimaryButton("End the race", Modifier.fillMaxWidth(), Icons.Rounded.SportsScore, busy) { ask = true }
        Text(
            "Every phone stops recording and uploads its laps by itself; the leaderboard follows for everyone.",
            color = Ax.Fog,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    if (ask)
        AlertDialog(
            { ask = false },
            confirmButton = {
                TextButton({
                    ask = false
                    scope.launch {
                        busy = true
                        runCatching { api.end(j.getString("id")) }
                        busy = false
                        onChange()
                    }
                }) { Text("End it", color = Ax.Ember) }
            },
            dismissButton = { TextButton({ ask = false }) { Text("Keep racing", color = Ax.Fog) } },
            title = { Text("End the race?") },
            text = { Text("Make sure everyone is back in the pits.") },
            containerColor = Ax.Slate,
        )
}

@Composable
private fun Steps(at: Int, labels: List<String>) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        labels.forEachIndexed { i, label ->
            val on = i <= at
            val c by animateColorAsState(if (on) Ax.Ember else Ax.Raised, tween(400), label = "c")
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(22.dp).clip(CircleShape).background(c), contentAlignment = Alignment.Center) {
                    if (i < at) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.height(4.dp))
                Text(label, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = .4.sp), color = if (on) Ax.Mist else Ax.Dim)
            }
            if (i < labels.size - 1)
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
            Empty(Icons.Rounded.HourglassTop, "Results are on the way", "Each phone uploads its laps by itself. Usually a minute or two.")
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
        if (riders.size > 1) Compare(mine ?: riders.first(), riders) // you against anyone else in the race
        Spacer(Modifier.height(24.dp))
        Text("Leaderboard", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        riders.forEachIndexed { i, r -> RiderRow(r, i) }
        val coming = j.getJSONArray("riders").objects().filter { it.num("bestLap") == null }
        if (coming.isNotEmpty())
            Text(
                "Still coming in: " + coming.joinToString { it.optString("name") },
                color = Ax.Fog,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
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
    var title by remember { mutableStateOf("Race with friends") }
    val friends = load { api.friends().objects() }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var driving by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Create a race", { nav.popBackStack() })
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
            friends.value?.takeIf { it.isNotEmpty() }?.let { f ->
                Overline("Invite friends")
                Spacer(Modifier.height(8.dp))
                Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    FriendPicker(f, emptySet(), chosen) { chosen = if (it in chosen) chosen - it else chosen + it }
                }
                Spacer(Modifier.height(12.dp))
            }
            err?.let { Text(it, color = Ax.Rose, modifier = Modifier.padding(bottom = 8.dp)) }
            PrimaryButton(
                if (chosen.isEmpty()) "Create the race" else "Create and invite ${chosen.size}",
                Modifier.fillMaxWidth(),
                Icons.Rounded.Flag,
                busy,
                enabled = track != null,
            ) {
                scope.launch {
                    busy = true
                    runCatching {
                            api.createSession(track!!, title.ifBlank { "Race" }, room?.takeIf { it.isNotBlank() }, driving).also {
                                if (chosen.isNotEmpty()) api.invite(it.getString("id"), chosen.toList())
                            }
                        }
                        .onSuccess { nav.navigate("session/${it.getString("id")}") { popUpTo("home") } }
                        .onFailure { err = it.message }
                    busy = false
                }
            }
        }
    }
}

/** Two drivers from the same race side by side: best lap, sectors, speed, consistency, and every lap. */
@Composable
private fun Compare(me: JSONObject, all: List<JSONObject>) {
    val others = all.filter { it.optString("userId") != me.optString("userId") }
    if (others.isEmpty()) return
    var with by remember(me.optString("userId")) { mutableStateOf(others.first().optString("userId")) }
    val them = others.firstOrNull { it.optString("userId") == with } ?: others.first()
    fun racing(r: JSONObject) = r.optJSONArray("laps")?.objects().orEmpty().filter { !it.optBoolean("pit") }
    fun bestSector(r: JSONObject, k: Int) = racing(r).mapNotNull { it.optJSONArray("sectors")?.optDouble(k)?.takeIf { s -> !s.isNaN() } }.minOrNull()
    fun spread(r: JSONObject) = racing(r).map { it.optDouble("time") }.sorted().let { if (it.size > 2) (it[it.size * 3 / 4] - it[0]) / 2 else null }
    fun top(r: JSONObject) = r.optJSONObject("summary")?.optDouble("top_kmh")?.takeIf { !it.isNaN() && it > 0 }
    val a = me.optString("name")
    val b = them.optString("name")
    Spacer(Modifier.height(24.dp))
    Text("Compare", style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(10.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        others.forEach { r ->
            val on = r.optString("userId") == them.optString("userId")
            Text(
                r.optString("name"),
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (on) Ax.Ember.copy(alpha = .16f) else Ax.Glass)
                    .border(1.dp, if (on) Ax.Ember else Ax.Line, RoundedCornerShape(50))
                    .clickable { with = r.optString("userId") }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = if (on) Ax.Mist else Ax.Fog,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Panel {
        // who is better at each thing: lower is better for times, higher for speed
        @Composable
        fun line(label: String, x: Double?, y: Double?, show: (Double?) -> String, lowerWins: Boolean = true, delta: Boolean = true) {
            val win = if (x == null || y == null || x == y) 0 else if ((x < y) == lowerWins) 1 else 2
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(show(x), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = if (win == 1) Ax.Amber else Ax.Mist)
                Column(Modifier.weight(1.2f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                    if (delta && x != null && y != null && win != 0)
                        Text("%.2f".format(kotlin.math.abs(x - y)) + if (lowerWins) " s" else " km/h", color = Ax.Dim, style = MaterialTheme.typography.labelMedium)
                }
                Text(
                    show(y),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium.merge(Tabular),
                    color = if (win == 2) Ax.Amber else Ax.Mist,
                    textAlign = TextAlign.End,
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text(a, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Ax.Ember, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(b, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Ax.Sky, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(4.dp))
        line("Best lap", me.num("bestLap"), them.num("bestLap"), { lap(it) })
        for (k in 0 until 3) line("Best sector ${k + 1}", bestSector(me, k), bestSector(them, k), { it?.let { "%.2f".format(it) } ?: "–" })
        val ideal = { r: JSONObject -> (0 until 3).map { bestSector(r, it) }.takeIf { s -> s.all { it != null } }?.sumOf { it!! } }
        line("Best sectors joined", ideal(me), ideal(them), { lap(it) })
        line("Top speed", top(me), top(them), { it?.let { "%.0f".format(it) } ?: "–" }, lowerWins = false)
        line("Consistency ±", spread(me), spread(them), { it?.let { "%.2f".format(it) } ?: "–" })
        line("Laps", racing(me).size.toDouble(), racing(them).size.toDouble(), { it?.let { "%.0f".format(it) } ?: "–" }, lowerWins = false, delta = false)
    }
    // lap by lap: each one's time, and who was quicker on that lap number
    val la = racing(me)
    val lb = racing(them)
    val n = maxOf(la.size, lb.size)
    if (n > 0) {
        Spacer(Modifier.height(10.dp))
        Panel {
            Text("Lap by lap", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            for (i in 0 until n) {
                val x = la.getOrNull(i)?.optDouble("time")
                val y = lb.getOrNull(i)?.optDouble("time")
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", Modifier.width(26.dp), color = Ax.Fog, style = MaterialTheme.typography.bodyMedium.merge(Tabular))
                    Text(lap(x), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = if (x != null && y != null && x < y) Ax.Amber else Ax.Mist)
                    Text(
                        if (x != null && y != null) (if (x <= y) "−" else "+") + "%.2f".format(kotlin.math.abs(x - y)) else "",
                        Modifier.weight(.8f),
                        textAlign = TextAlign.Center,
                        color = if (x != null && y != null && x <= y) Ax.Mint else Ax.Rose,
                        style = MaterialTheme.typography.bodyMedium.merge(Tabular),
                    )
                    Text(lap(y), Modifier.weight(1f), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium.merge(Tabular), color = if (x != null && y != null && y < x) Ax.Amber else Ax.Mist)
                }
            }
            Text("The middle column is $a's gap to $b on that lap: green is quicker.", color = Ax.Dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
