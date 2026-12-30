package app.tracklap.ui

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import app.tracklap.ToolsActivity
import app.tracklap.net.Api
import app.tracklap.net.num
import app.tracklap.net.objects
import app.tracklap.net.text
import org.json.JSONObject

private data class Tab(val label: String, val icon: ImageVector)

@Composable
private fun Tabs(tabs: List<Tab>, content: @Composable (Int) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            NavigationBar(containerColor = Ax.Ink.copy(alpha = .55f), tonalElevation = 0.dp) {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        tab == i,
                        { tab = i },
                        { Icon(t.icon, null) },
                        label = { Text(t.label, style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.2.sp)) },
                        colors =
                            NavigationBarItemDefaults.colors(
                                selectedIconColor = Ax.Ember,
                                selectedTextColor = Ax.Mist,
                                indicatorColor = Ax.Ember.copy(alpha = .14f),
                                unselectedIconColor = Ax.Fog,
                                unselectedTextColor = Ax.Fog,
                            ),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(bottom = pad.calculateBottomPadding())) {
            AnimatedContent(tab, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "tab") { content(it) }
        }
    } // screens handle the status bar themselves
}

@Composable
fun RiderHome(nav: NavHostController) =
    Tabs(
        listOf(
            Tab("Home", Icons.Rounded.Home),
            Tab("Sessions", Icons.Rounded.Timer),
            Tab("Rooms", Icons.Rounded.Groups),
            Tab("Tracks", Icons.Rounded.Route),
        )
    ) {
        when (it) {
            0 -> RiderToday(nav)
            1 -> SessionsTab(nav)
            2 -> RoomsTab(nav)
            else -> TracksTab(nav)
        }
    }

@Composable
fun OwnerHome(nav: NavHostController) =
    Tabs(listOf(Tab("Today", Icons.Rounded.Flag), Tab("Races", Icons.Rounded.EmojiEvents), Tab("Tracks", Icons.Rounded.Route))) {
        when (it) {
            0 -> OwnerToday(nav)
            1 -> SessionsTab(nav)
            else -> TracksTab(nav)
        }
    }

@Composable
private fun Header(nav: NavHostController, subtitle: String) {
    val me = Api.get(LocalContext.current).me
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Logo(30.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${greeting()}, ${if (me?.owner == true) me.name else me?.name?.substringBefore(' ') ?: ""}",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Ax.Fog)
        }
        IconButton({ nav.navigate("settings") }) { Avatar(me?.name ?: "?", size = 36.dp) }
    }
}

/** The big, warm card for the one thing most people came to do. */
@Composable
private fun Hero(icon: ImageVector, title: String, body: String, action: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(Ax.GlassFill)
            .glow(alpha = .3f)
            .border(1.dp, Ax.Ember.copy(alpha = .25f), shape)
            .clickable(onClick = onClick)
            .padding(22.dp)
    ) {
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(Ax.Glow), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(4.dp))
        Text(body, color = Ax.Fog)
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(action, style = MaterialTheme.typography.labelLarge, color = Ax.Amber)
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = Ax.Amber, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun Tile(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Panel(modifier, onClick) {
        Icon(icon, null, tint = Ax.Ember)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(2.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Ax.Fog, minLines = 2)
    }

@Composable
private fun RiderToday(nav: NavHostController) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val sessions = load { api.sessions().objects() }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Header(nav, "Ready when you are") }
        item {
            Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Appear(0) {
                    Hero(
                        Icons.Rounded.QrCodeScanner,
                        "Join a session",
                        "Scan the QR code at the track. Your laps, the live board and the replay come with it.",
                        "Scan code",
                    ) {
                        nav.navigate("scan")
                    }
                }
            }
        }
        item {
            Row(Modifier.padding(horizontal = 20.dp).height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile(Icons.Rounded.Groups, "Ride with friends", "Start a session and share its code", Modifier.weight(1f).fillMaxHeight()) {
                    nav.navigate("new-session?room=")
                }
                Tile(Icons.Rounded.DirectionsRun, "Practice solo", "Record, time laps, map a track", Modifier.weight(1f).fillMaxHeight()) {
                    ctx.startActivity(Intent(ctx, ToolsActivity::class.java))
                }
            }
        }
        val list = sessions.value.orEmpty()
        val last = list.firstOrNull { it.text("status") == "finished" }
        val live = list.filter { it.text("status") != "finished" }
        if (live.isNotEmpty()) {
            item { SectionTitle("Happening now") }
            itemsIndexed(live) { i, s -> Appear(i) { SessionRow(s) { nav.navigate("session/${s.getString("id")}") } } }
        }
        if (last != null)
            item {
                SectionTitle("Your last session")
                Box(Modifier.padding(horizontal = 20.dp)) {
                    Appear(3) { LastSession(last) { nav.navigate("session/${last.getString("id")}") } }
                }
            }
        if (sessions.value?.isEmpty() == true)
            item { Empty(Icons.Rounded.SportsMotorsports, "No sessions yet", "Scan a code at the track, or start one with friends.") }
    }
}

@Composable
private fun LastSession(s: JSONObject, onClick: () -> Unit) =
    Panel(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackShape(s.getString("trackId"), size = 64.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(s.getString("title"), style = MaterialTheme.typography.titleMedium)
                Text(
                    "${s.getString("trackName")} · ${ago(s.text("createdAt"))}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ax.Fog,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row {
            Stat("Your best", lap(s.num("myBest")), Modifier.weight(1f), Ax.Amber)
            Stat("Riders", "${s.optInt("riders")}", Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ViewInAr, null, tint = Ax.Ember, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Results and 3D replay", color = Ax.Mist, style = MaterialTheme.typography.labelLarge)
        }
    }

@Composable
fun SectionTitle(text: String, action: (@Composable () -> Unit)? = null) =
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 26.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        action?.invoke()
    }

@Composable
fun SessionRow(s: JSONObject, onClick: () -> Unit) {
    val status = s.text("status")
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Ax.Slate), contentAlignment = Alignment.Center) {
            Icon(
                if (s.optString("kind") == "friends") Icons.Rounded.Groups else Icons.Rounded.Flag,
                null,
                tint = if (status == "finished") Ax.Fog else Ax.Ember,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(s.getString("title"), style = MaterialTheme.typography.titleMedium)
            Text(
                "${s.optString("trackName")} · ${s.optInt("riders")} riders · ${ago(s.text("createdAt"))}",
                style = MaterialTheme.typography.bodyMedium,
                color = Ax.Fog,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when (status) {
            "live" -> Pill("LIVE", Ax.Rose, dot = true)
            "open" -> Pill("OPEN", Ax.Mint)
            else -> s.num("myBest")?.let { Text(lap(it), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = Ax.Fog) }
        }
    }
}

@Composable
private fun SessionsTab(nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val l = load(every = 8000) { api.sessions().objects() }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { TopBar(if (api.me?.owner == true) "Races" else "Sessions") }
        item {
            Loaded(l) { list ->
                if (list.isEmpty())
                    Empty(
                        Icons.Rounded.Timer,
                        "Nothing here yet",
                        if (api.me?.owner == true) "Sessions you run will appear here, with every result."
                        else "Sessions you join will appear here.",
                    )
            }
        }
        val list = l.value.orEmpty()
        val now = list.filter { it.text("status") != "finished" }
        val done = list.filter { it.text("status") == "finished" }
        if (now.isNotEmpty()) {
            item { SectionTitle("Now") }
            itemsIndexed(now) { i, s -> Appear(i) { SessionRow(s) { nav.navigate("session/${s.getString("id")}") } } }
        }
        if (done.isNotEmpty()) {
            item { SectionTitle("Finished") }
            itemsIndexed(done) { i, s -> Appear(i) { SessionRow(s) { nav.navigate("session/${s.getString("id")}") } } }
        }
    }
}

@Composable
private fun OwnerToday(nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val sessions = load(every = 5000) { api.sessions().objects() }
    val tracks = load { api.tracks().objects().filter { it.optString("ownerId") == api.me?.id } }
    var picking by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Header(nav, "Your track at a glance") }
        item {
            Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Appear(0) {
                    Hero(
                        Icons.Rounded.QrCode2,
                        "Start a session",
                        "Riders scan your code to join. You watch their laps live and keep every result.",
                        "Choose a track",
                    ) {
                        picking = true
                    }
                }
            }
        }
        val list = sessions.value.orEmpty()
        val active = list.filter { it.text("status") != "finished" }
        item {
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Panel(Modifier.weight(1f)) { Stat("Running", "${active.size}", accent = if (active.isNotEmpty()) Ax.Mint else Ax.Mist) }
                Panel(Modifier.weight(1f)) { Stat("Races", "${list.size}") }
                Panel(Modifier.weight(1f)) { Stat("Tracks", "${tracks.value?.size ?: "–"}") }
            }
        }
        if (active.isNotEmpty()) {
            item { SectionTitle("Running now") }
            itemsIndexed(active) { i, s -> Appear(i) { SessionRow(s) { nav.navigate("session/${s.getString("id")}") } } }
        }
        val recent = list.filter { it.text("status") == "finished" }.take(4)
        if (recent.isNotEmpty()) {
            item { SectionTitle("Recent races") }
            itemsIndexed(recent) { i, s -> Appear(i) { SessionRow(s) { nav.navigate("session/${s.getString("id")}") } } }
        }
    }
    if (picking)
        TrackPicker(
            tracks.value.orEmpty(),
            { picking = false },
            {
                nav.navigate("import")
                picking = false
            },
        ) { t ->
            picking = false
            pendingTrack = t.getString("id")
            nav.navigate("new-session?room=")
        }
}

/** The track chosen on the owner's home, handed to the new-session screen. */
var pendingTrack: String? = null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackPicker(tracks: List<JSONObject>, onDismiss: () -> Unit, onAdd: () -> Unit, onPick: (JSONObject) -> Unit) =
    ModalBottomSheet(onDismiss, containerColor = Ax.Slate.copy(alpha = .94f)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Text("Which track?", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(14.dp))
            if (tracks.isEmpty()) Text("Add your track first: upload a map from Google Earth or another file.", color = Ax.Fog)
            tracks.forEach { t ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onPick(t) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TrackShape(t.getString("id"), size = 48.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.getString("name"), style = MaterialTheme.typography.titleMedium)
                        Text(
                            "%.0f m · %s".format(t.optDouble("lengthM"), t.optString("city")),
                            color = Ax.Fog,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            QuietButton("Add a track", Modifier.fillMaxWidth(), Icons.Rounded.Add, onClick = onAdd)
        }
    }

@Composable
private fun TracksTab(nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val l = load { api.tracks().objects() }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            TopBar("Tracks") {
                TextButton({ nav.navigate("import") }) {
                    Icon(Icons.Rounded.Add, null, tint = Ax.Ember)
                    Spacer(Modifier.width(4.dp))
                    Text("Add", color = Ax.Ember)
                }
            }
        }
        item {
            Loaded(l) {
                if (it.isEmpty())
                    Empty(Icons.Rounded.Route, "No tracks yet", "Add a track from a Google Earth file, GPX, GeoJSON or CSV.") {
                        PrimaryButton("Add a track") { nav.navigate("import") }
                    }
            }
        }
        itemsIndexed(l.value.orEmpty()) { i, t ->
            Appear(i) {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { nav.navigate("track/${t.getString("id")}") }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TrackShape(t.getString("id"), size = 60.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t.getString("name"), style = MaterialTheme.typography.titleMedium)
                            if (t.optBoolean("official")) {
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.Rounded.Verified, "Official", tint = Ax.Sky, modifier = Modifier.size(16.dp))
                            }
                        }
                        Text(
                            "%.0f m long · %.0f m wide · %s"
                                .format(
                                    t.optDouble("lengthM"),
                                    t.optDouble("widthM"),
                                    t.optString("city").ifEmpty { t.optString("ownerName") },
                                ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Ax.Fog,
                        )
                    }
                    Text("${t.optInt("sessions")}", style = MaterialTheme.typography.titleMedium, color = Ax.Fog)
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Rounded.Timer, null, tint = Ax.Dim, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}
