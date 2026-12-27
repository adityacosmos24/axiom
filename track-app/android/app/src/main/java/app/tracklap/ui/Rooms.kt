package app.tracklap.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import app.tracklap.Announcer
import app.tracklap.ToolsActivity
import app.tracklap.net.Api
import app.tracklap.net.num
import app.tracklap.net.objects
import kotlinx.coroutines.launch

/** Rooms: the same friends, racing each other session after session. */
@Composable
fun RoomsTab(nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    val l = load { api.rooms().objects() }
    var making by remember { mutableStateOf(false) }
    var joining by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { TopBar("Rooms") }
        item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text("Race the same friends, again and again. Every session in a room adds to its leaderboard.", color = Ax.Fog)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton("New room", Modifier.weight(1f), Icons.Rounded.Add) {
                        making = true
                        joining = false
                        text = ""
                    }
                    QuietButton("Join with code", Modifier.weight(1f), Icons.Rounded.Login) {
                        joining = true
                        making = false
                        text = ""
                    }
                }
                if (making || joining) {
                    Spacer(Modifier.height(12.dp))
                    Field(text, { text = if (joining) it.uppercase().take(6) else it }, if (making) "Room name" else "Room code")
                    Spacer(Modifier.height(8.dp))
                    QuietButton(if (making) "Create room" else "Join room", Modifier.fillMaxWidth()) {
                        scope.launch {
                            runCatching { if (making) api.createRoom(text.trim()) else api.joinRoom(text.trim()) }
                                .onSuccess {
                                    making = false
                                    joining = false
                                    nav.navigate("room/${it.getString("id")}")
                                }
                                .onFailure { err = it.message }
                        }
                    }
                }
                err?.let { Text(it, color = Ax.Rose, modifier = Modifier.padding(top = 8.dp)) }
            }
        }
        item { SectionTitle("Your rooms") }
        item { Loaded(l) { if (it.isEmpty()) Empty(Icons.Rounded.Groups, "No rooms yet", "Make one and send the code to your friends.") } }
        itemsIndexed(l.value.orEmpty()) { i, r ->
            Appear(i) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { nav.navigate("room/${r.getString("id")}") }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Ax.racer[i % Ax.racer.size].copy(alpha = .16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Groups, null, tint = Ax.racer[i % Ax.racer.size])
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.getString("name"), style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${r.optInt("members")} members · code ${r.getString("code")}",
                            color = Ax.Fog,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun RoomScreen(id: String, nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val r = load(id) { api.room(id) }
    Column(Modifier.fillMaxSize().background(Ax.Ink)) {
        TopBar(r.value?.optString("name") ?: "Room", { nav.popBackStack() })
        Loaded(r) { room ->
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                item {
                    Panel(Modifier.padding(horizontal = 20.dp)) {
                        Overline("Invite code")
                        Text(
                            room.getString("code").chunked(3).joinToString(" "),
                            style = MaterialTheme.typography.displaySmall.copy(letterSpacing = 6.sp).merge(Tabular),
                        )
                        Text("Friends tap Rooms, then Join with code.", color = Ax.Fog)
                    }
                }
                item {
                    Box(Modifier.padding(20.dp)) {
                        PrimaryButton("Start a session in this room", Modifier.fillMaxWidth(), Icons.Rounded.Flag) {
                            nav.navigate("new-session?room=$id")
                        }
                    }
                }
                item { SectionTitle("Leaderboard") }
                val board = room.getJSONArray("leaderboard").objects()
                if (board.isEmpty())
                    item {
                        Text("Laps from this room's sessions appear here.", color = Ax.Fog, modifier = Modifier.padding(horizontal = 20.dp))
                    }
                board
                    .groupBy { it.optString("trackName") }
                    .forEach { (track, rows) ->
                        item { Overline(track, modifier = Modifier.padding(start = 20.dp, top = 6.dp, bottom = 4.dp)) }
                        itemsIndexed(rows) { i, x ->
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${i + 1}",
                                    color = if (i == 0) Ax.Amber else Ax.Fog,
                                    modifier = Modifier.width(26.dp),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Avatar(x.optString("name"), Ax.racer[i % Ax.racer.size], 34.dp)
                                Spacer(Modifier.width(12.dp))
                                Text(x.optString("name"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                Text(
                                    lap(x.num("bestLap")),
                                    style = MaterialTheme.typography.titleMedium.merge(Tabular),
                                    color = if (i == 0) Ax.Amber else Ax.Mist,
                                )
                            }
                        }
                    }
                item { SectionTitle("Members") }
                itemsIndexed(room.getJSONArray("members").objects()) { i, m ->
                    Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(m.optString("name"), Ax.racer[i % Ax.racer.size], 34.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(m.optString("name"))
                    }
                }
                item { SectionTitle("Sessions") }
                itemsIndexed(room.getJSONArray("sessions").objects()) { _, s ->
                    SessionRow(s) { nav.navigate("session/${s.getString("id")}") }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(nav: NavHostController, onSignOut: () -> Unit) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val me = api.me
    var server by remember { mutableStateOf(api.server) }
    var calls by remember { mutableStateOf(Announcer.calls(ctx)) }
    var voice by remember { mutableStateOf(Announcer.mode(ctx)) }
    Column(Modifier.fillMaxSize().background(Ax.Ink).verticalScroll(rememberScrollState())) {
        TopBar("You", { nav.popBackStack() })
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(me?.name ?: "?", size = 60.dp)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(me?.name ?: "", style = MaterialTheme.typography.headlineMedium)
                Text("${me?.email} · ${if (me?.owner == true) "Track owner" else "Rider"}", color = Ax.Fog)
            }
        }
        SectionTitle("In your ear")
        Panel(Modifier.padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Turn calls", style = MaterialTheme.typography.titleMedium)
                    Text("A co-driver calls each corner ahead of you", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                }
                Switch(
                    calls,
                    {
                        calls = it
                        Announcer.calls(ctx, it)
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = Ax.Ember),
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Ax.Line)
            Text("Lap times", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Announcer.Mode.entries.forEach { m ->
                    FilterChip(
                        voice == m,
                        {
                            voice = m
                            Announcer.mode(ctx, m)
                        },
                        { Text(m.label.removePrefix("Voice: ").replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
        }
        SectionTitle("GPS receiver")
        val ctx2 = LocalContext.current
        var gps by remember { mutableStateOf(app.tracklap.ExternalGps.chosen(ctx2)) }
        var devices by remember { mutableStateOf(app.tracklap.ExternalGps.paired(ctx2)) }
        val btPerm =
            androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
            ) {
                devices = app.tracklap.ExternalGps.paired(ctx2)
            }
        Panel(Modifier.padding(horizontal = 20.dp)) {
            Text(
                "A 10–25 Hz receiver is the biggest accuracy upgrade. Pair it in Android's Bluetooth settings, then choose it here.",
                color = Ax.Fog,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(10.dp))
            FilterChip(
                gps == null,
                {
                    gps = null
                    app.tracklap.ExternalGps.choose(ctx2, null)
                },
                { Text("Phone's own GPS") },
            )
            devices.forEach { (name, addr) ->
                FilterChip(
                    gps == addr,
                    {
                        gps = addr
                        app.tracklap.ExternalGps.choose(ctx2, addr)
                    },
                    { Text(name) },
                )
            }
            if (devices.isEmpty())
                TextButton({
                    if (android.os.Build.VERSION.SDK_INT >= 31) btPerm.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
                    else devices = app.tracklap.ExternalGps.paired(ctx2)
                }) {
                    Text("Show paired Bluetooth devices", color = Ax.Ember)
                }
        }
        SectionTitle("Practice")
        Panel(Modifier.padding(horizontal = 20.dp), onClick = { ctx.startActivity(Intent(ctx, ToolsActivity::class.java)) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Build, null, tint = Ax.Ember)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Practice tools", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Record on your own, map a track by walking, see recordings",
                        color = Ax.Fog,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        SectionTitle("Server")
        Column(Modifier.padding(horizontal = 20.dp)) {
            Field(server, { server = it }, "Axiom server address", icon = Icons.Rounded.Dns)
            Spacer(Modifier.height(8.dp))
            QuietButton("Save address", Modifier.fillMaxWidth()) { api.server = server.trim() }
        }
        Spacer(Modifier.height(28.dp))
        QuietButton("Sign out", Modifier.fillMaxWidth().padding(horizontal = 20.dp), Icons.Rounded.Logout, Ax.Rose, onSignOut)
        Spacer(Modifier.height(12.dp))
        Text(
            "Axiom ${app.tracklap.BuildConfig.VERSION_NAME}",
            color = Ax.Dim,
            modifier = Modifier.align(Alignment.CenterHorizontally).navigationBarsPadding().padding(16.dp),
        )
    }
}
