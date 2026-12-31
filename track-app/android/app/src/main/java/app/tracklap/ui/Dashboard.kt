package app.tracklap.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.tracklap.net.Api
import app.tracklap.net.SessionLink
import app.tracklap.net.Sync
import app.tracklap.net.num
import app.tracklap.net.objects
import app.tracklap.net.text
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Home, once signed in: the race you are in (or invited to) first, then one button to create a race, your friends, and every result.
 * Practice on your own, tracks and watching a race are one tap further down.
 */
@Composable
fun Dashboard(nav: NavHostController) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val me = api.me
    val sessions = load(every = 4000) { api.sessions().objects() }
    val friends = load(every = 30000) { api.friends().objects() }
    LaunchedEffect(Unit) {
        Sync.now(ctx) // every recording on the account, both ways
        SessionLink.follow(ctx) // on a race's grid: keep following it
    }
    val list = sessions.value.orEmpty()
    // a race you are on (driving or hosting) and not finished: the one thing that matters now
    val now = list.filter { it.text("status") != "finished" && (it.optBoolean("hosting") || it.text("myStatus") != null) }
    val done = list.filter { it.text("status") == "finished" }
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${greeting()}, ${me?.name?.substringBefore(' ') ?: ""}",
                        style = MaterialTheme.typography.headlineMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (now.isEmpty()) "Ready when you are" else if (now.size == 1) "You have a race on" else "You have ${now.size} races on",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Ax.Fog,
                    )
                }
                IconButton({ nav.navigate("settings") }) { Avatar(me?.name ?: "?", size = 40.dp) }
            }
        }
        itemsIndexed(now) { i, s ->
            Box(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { Appear(i) { CurrentRace(s, me?.id) { nav.navigate("session/${s.getString("id")}") } } }
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton("Create a race", Modifier.fillMaxWidth(), Icons.Rounded.Flag) { nav.navigate("new-session?room=") }
                QuietButton("Join with a code", Modifier.fillMaxWidth(), Icons.Rounded.QrCodeScanner) { nav.navigate("scan?watch=false") }
            }
        }
        item {
            SectionTitle("Friends") {
                TextButton({ nav.navigate("friends") }) {
                    Icon(Icons.Rounded.PersonAdd, null, tint = Ax.Ember, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add", color = Ax.Ember)
                }
            }
            val f = friends.value
            if (f != null && f.isEmpty())
                Panel(Modifier.padding(horizontal = 20.dp), onClick = { nav.navigate("friends") }) {
                    Text("Add the people you race with", style = MaterialTheme.typography.titleMedium)
                    Text("Then invite them to a race in one tap. Anyone you've raced with is suggested.", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                }
            else
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(f.orEmpty()) { i, p ->
                        Column(
                            Modifier.width(64.dp).clickable { nav.navigate("friends") },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Avatar(p.optString("name"), Ax.racer[i % Ax.racer.size], 52.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(p.optString("name"), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
        }
        item {
            SectionTitle("Results") {
                if (done.size > 4) TextButton({ nav.navigate("races") }) { Text("All races", color = Ax.Ember) }
            }
            if (sessions.value != null && done.isEmpty())
                Text(
                    "Your races and everyone's laps in them land here when the race ends.",
                    color = Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
        }
        itemsIndexed(done.take(5)) { i, s -> Appear(i) { ResultRow(s) { nav.navigate("session/${s.getString("id")}") } } }
        item {
            SectionTitle("More")
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MoreTile(Icons.Rounded.SportsMotorsports, "Practice", "On your own, laps in your ear", Modifier.weight(1f).fillMaxHeight()) {
                        ctx.startActivity(Intent(ctx, PracticeActivity::class.java))
                    }
                    MoreTile(Icons.Rounded.Visibility, "Watch a race", "Scan its code: every lap live", Modifier.weight(1f).fillMaxHeight()) {
                        nav.navigate("scan?watch=true")
                    }
                }
                Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MoreTile(Icons.Rounded.Route, "Tracks", "Maps and fastest laps", Modifier.weight(1f).fillMaxHeight()) { nav.navigate("tracks") }
                    MoreTile(Icons.Rounded.Timer, "All races", "Every race you've been in", Modifier.weight(1f).fillMaxHeight()) { nav.navigate("races") }
                }
            }
        }
    }
}

/** The race you are in, as it stands: invited, on the grid, live. */
@Composable
private fun CurrentRace(s: JSONObject, me: String?, onClick: () -> Unit) {
    val status = s.text("status")
    val hosting = s.optBoolean("hosting")
    val mine = s.text("myStatus")
    val riders = s.optInt("riders")
    val ready = s.optInt("ready")
    val shape = RoundedCornerShape(26.dp)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(Ax.GlassFill)
            .glow(if (status == "live") Ax.Rose else Ax.Ember, .28f)
            .border(1.dp, (if (status == "live") Ax.Rose else Ax.Ember).copy(alpha = .3f), shape)
            .clickable(onClick = onClick)
            .padding(20.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (status == "live") Pill("LIVE", Ax.Rose, dot = true) else Pill(if (mine == "joined" && !hosting) "INVITED" else "ON THE GRID", Ax.Mint)
            Spacer(Modifier.weight(1f))
            Text(s.optString("trackName"), color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(12.dp))
        Text(s.optString("title"), style = MaterialTheme.typography.headlineMedium)
        Text(
            when {
                status == "live" -> "Racing now · tap for live timing"
                hosting -> "$ready of $riders ready · " + if (riders > 0 && ready == riders) "start when you like" else "waiting for the grid"
                mine == "joined" -> "${s.optString("hostName")} invited you · tap to get ready"
                mine == "ready" -> "You're ready · waiting for ${s.optString("hostName")} to start"
                else -> "$ready of $riders ready"
            },
            color = Ax.Fog,
        )
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    status == "live" -> "Open the race"
                    hosting -> "Open the grid"
                    mine == "joined" -> "Get ready"
                    else -> "Open"
                },
                style = MaterialTheme.typography.labelLarge,
                color = Ax.Amber,
            )
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = Ax.Amber, modifier = Modifier.size(18.dp))
        }
    }
}

/** A finished race: where you placed and your best. */
@Composable
private fun ResultRow(s: JSONObject, onClick: () -> Unit) =
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val place = s.optInt("myPlace").takeIf { s.num("myBest") != null }
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (place == 1) Ax.Amber.copy(alpha = .18f) else Ax.Slate),
            contentAlignment = Alignment.Center,
        ) {
            if (place != null) Text("P$place", style = MaterialTheme.typography.titleMedium, color = if (place == 1) Ax.Amber else Ax.Mist)
            else Icon(Icons.Rounded.EmojiEvents, null, tint = Ax.Fog)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(s.getString("title"), style = MaterialTheme.typography.titleMedium)
            Text(
                "${s.optString("trackName")} · ${s.optInt("riders")} drivers · ${ago(s.text("createdAt"))}",
                style = MaterialTheme.typography.bodyMedium,
                color = Ax.Fog,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(lap(s.num("myBest")), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = if (place == 1) Ax.Amber else Ax.Mist)
    }

@Composable
private fun MoreTile(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    Panel(modifier, onClick, padding = 16.dp) {
        Icon(icon, null, tint = Ax.Ember)
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Ax.Fog, minLines = 2)
    }

/** Friends: add by email or from the people you've raced with; remove with the cross. */
@Composable
fun FriendsScreen(nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    val friends = load { api.friends().objects() }
    val suggest = load { api.friendSuggestions().objects() }
    var email by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun reload() {
        friends.reload()
        suggest.reload()
    }
    Column(Modifier.fillMaxSize()) {
        TopBar("Friends", { nav.popBackStack() })
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    Field(email, { email = it }, "Their email", icon = Icons.Rounded.AlternateEmail)
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton("Add friend", Modifier.fillMaxWidth(), Icons.Rounded.PersonAdd, busy, enabled = email.contains('@')) {
                        scope.launch {
                            busy = true
                            runCatching { api.addFriend(email = email.trim()) }
                                .onSuccess {
                                    note = "${it.optString("name")} is your friend now"
                                    email = ""
                                    reload()
                                }
                                .onFailure { note = it.message }
                            busy = false
                        }
                    }
                    note?.let { Text(it, color = Ax.Fog, modifier = Modifier.padding(top = 8.dp)) }
                    Text(
                        "They need an Axiom account. Friends see each other's invites and results; either of you can remove the other.",
                        color = Ax.Dim,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            val s = suggest.value.orEmpty()
            if (s.isNotEmpty()) {
                item { SectionTitle("People you've raced with") }
                items(s) { p ->
                    PersonRow(p, "${p.optInt("races")} race${if (p.optInt("races") == 1) "" else "s"} together") {
                        IconButton({
                            scope.launch {
                                runCatching { api.addFriend(userId = p.getString("id")) }.onFailure { note = it.message }
                                reload()
                            }
                        }) {
                            Icon(Icons.Rounded.PersonAdd, "Add ${p.optString("name")}", tint = Ax.Ember)
                        }
                    }
                }
            }
            item { SectionTitle("Your friends") }
            item { Loaded(friends) { if (it.isEmpty()) Text("None yet.", color = Ax.Fog, modifier = Modifier.padding(horizontal = 20.dp)) } }
            items(friends.value.orEmpty()) { p ->
                PersonRow(p, if (p.optInt("races") > 0) "${p.optInt("races")} races together" else "No races together yet") {
                    IconButton({
                        scope.launch {
                            runCatching { api.removeFriend(p.getString("id")) }.onFailure { note = it.message }
                            reload()
                        }
                    }) {
                        Icon(Icons.Rounded.Close, "Remove ${p.optString("name")}", tint = Ax.Dim)
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonRow(p: JSONObject, sub: String, action: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(p.optString("name"), Ax.racer[p.optInt("colour") % Ax.racer.size], 42.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.optString("name") + (p.optString("kart").takeIf { it.isNotBlank() }?.let { "  #$it" } ?: ""), style = MaterialTheme.typography.titleMedium)
            Text(sub, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
        }
        action()
    }

/** Pick friends to put on a race's grid. [taken] are already on it. */
@Composable
fun FriendPicker(friends: List<JSONObject>, taken: Set<String>, chosen: Set<String>, onToggle: (String) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        friends.forEachIndexed { i, p ->
            val id = p.getString("id")
            val there = id in taken
            val on = id in chosen || there
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (on) Ax.Ember.copy(alpha = .12f) else Ax.Glass)
                    .border(1.dp, if (on) Ax.Ember else Ax.Line, RoundedCornerShape(16.dp))
                    .clickable(enabled = !there) { onToggle(id) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(p.optString("name"), Ax.racer[i % Ax.racer.size], 34.dp)
                Spacer(Modifier.width(12.dp))
                Text(p.optString("name"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (there) Text("On the grid", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                else if (on) Icon(Icons.Rounded.CheckCircle, null, tint = Ax.Ember)
                else Icon(Icons.Rounded.RadioButtonUnchecked, null, tint = Ax.Dim)
            }
        }
    }
