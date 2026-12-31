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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import app.tracklap.net.Api
import app.tracklap.net.num
import app.tracklap.net.objects
import app.tracklap.net.text
import org.json.JSONObject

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

/** Every race you have been in, hosted, watched or were invited to. */
@Composable
fun SessionsTab(nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val l = load(every = 8000) { api.sessions().objects() }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item { TopBar("All races", { nav.popBackStack() }) }
        item {
            Loaded(l) { list ->
                if (list.isEmpty())
                    Empty(
                        Icons.Rounded.Timer,
                        "Nothing here yet",
                        "Races you create, join or watch appear here.",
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
fun TracksTab(nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val l = load { api.tracks().objects() }
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            TopBar("Tracks", { nav.popBackStack() }) {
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
