package app.tracklap.ui

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import app.tracklap.SurveyActivity
import app.tracklap.net.Api
import app.tracklap.net.num
import app.tracklap.net.objects
import kotlinx.coroutines.launch

/** Add a track from a file people already have. The server checks it and says plainly what is wrong. */
@Composable
fun ImportTrackScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var city by remember { mutableStateOf("") }
    var file by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var width by remember { mutableStateOf("") }
    var clockwise by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
            if (u != null) {
                file = u
                fileName =
                    ctx.contentResolver.query(u, null, null, null, null)?.use { c ->
                        c.moveToFirst()
                        c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                    } ?: "track file"
                if (name.isBlank())
                    name = fileName.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
            }
        }
    Column(Modifier.fillMaxSize().background(Ax.Ink)) {
        TopBar("Add a track", { nav.popBackStack() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Upload a map of the track", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Draw the left and right edges in Google Earth and save as KML, or use GPX, GeoJSON, CSV or an Axiom track file.",
                color = Ax.Fog,
            )
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Ax.Carbon)
                    .border(1.5.dp, if (file != null) Ax.Ember else Ax.Line, RoundedCornerShape(22.dp))
                    .clickable { pick.launch(arrayOf("*/*")) }
                    .padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(Ax.Ember.copy(alpha = .14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(if (file != null) Icons.Rounded.Description else Icons.Rounded.UploadFile, null, tint = Ax.Ember)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(if (file != null) fileName else "Choose a file", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (file != null) "Tap to choose another" else "KML · GPX · GeoJSON · CSV · JSON",
                        color = Ax.Fog,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Field(name, { name = it }, "Track name", icon = Icons.Rounded.Flag)
            Spacer(Modifier.height(10.dp))
            Field(city, { city = it }, "City", icon = Icons.Rounded.Place)
            Spacer(Modifier.height(20.dp))
            Overline("Only if the file can't say")
            Spacer(Modifier.height(10.dp))
            Field(
                width,
                { width = it.filter { c -> c.isDigit() || c == '.' } },
                "Width in metres (for a centre line)",
                keyboard = KeyboardType.Decimal,
                icon = Icons.Rounded.Straighten,
            )
            Spacer(Modifier.height(10.dp))
            Text("Driving direction (for a polygon)", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(null to "From the file", true to "Clockwise", false to "Anticlockwise").forEach { (v, l) ->
                    FilterChip(clockwise == v, { clockwise = v }, { Text(l) })
                }
            }
            Spacer(Modifier.height(20.dp))
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.TipsAndUpdates, null, tint = Ax.Amber)
                    Spacer(Modifier.width(10.dp))
                    Text("Drawing it in Google Earth", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "1. Add a Path named \"Left edge\" along the left of the tarmac, all the way round, in the driving direction.\n2. Do the same for \"Right edge\".\n3. Add a Placemark named \"Finish\" on the finish line, and \"Sector 1\", \"Sector 2\" if you like.\n4. Save the folder as a .kml file.",
                    color = Ax.Fog,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.height(10.dp))
            TextButton({ ctx.startActivity(Intent(ctx, SurveyActivity::class.java)) }) {
                Icon(Icons.Rounded.DirectionsWalk, null, tint = Ax.Mist)
                Spacer(Modifier.width(8.dp))
                Text("No file? Map it by walking the edges", color = Ax.Mist)
            }
            AnimatedVisibility(err != null) { Text(err ?: "", color = Ax.Rose, modifier = Modifier.padding(vertical = 8.dp)) }
            AnimatedVisibility(done != null) {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = Ax.Mint)
                        Spacer(Modifier.width(10.dp))
                        Text(done ?: "", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        PrimaryButton(
            "Add track",
            Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding(),
            Icons.Rounded.Check,
            busy,
            enabled = file != null && name.isNotBlank(),
        ) {
            scope.launch {
                busy = true
                err = null
                runCatching {
                        val bytes = ctx.contentResolver.openInputStream(file!!)!!.use { it.readBytes() }
                        api.importTrack(name.trim(), city.trim(), bytes, width.toDoubleOrNull(), clockwise)
                    }
                    .onSuccess {
                        done = "${it.getString("name")}: %.0f m long, %.1f m wide".format(it.optDouble("lengthM"), it.optDouble("widthM"))
                        kotlinx.coroutines.delay(1200)
                        nav.popBackStack()
                    }
                    .onFailure { err = it.message }
                busy = false
            }
        }
    }
}

/** A track: its shape, the fastest riders, and every race run there that this person may see. */
@Composable
fun TrackScreen(id: String, nav: NavHostController) {
    val api = Api.get(LocalContext.current)
    val t = load(id) { api.tracks().objects().first { it.getString("id") == id } }
    val board = load(id) { api.leaderboard(id).objects() }
    val races = load(id) { api.trackSessions(id).objects() }
    LazyColumn(Modifier.fillMaxSize().background(Ax.Ink), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { TopBar(t.value?.optString("name") ?: "Track", { nav.popBackStack() }) }
        item {
            t.value?.let { tr ->
                Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    TrackShape(id, size = 112.dp)
                    Spacer(Modifier.width(18.dp))
                    Column {
                        Stat("Length", "%.0f m".format(tr.optDouble("lengthM")))
                        Spacer(Modifier.height(8.dp))
                        Text("%.1f m wide · %s".format(tr.optDouble("widthM"), tr.optString("city")), color = Ax.Fog)
                    }
                }
            }
        }
        item { SectionTitle("Fastest laps") }
        item { Loaded(board) { if (it.isEmpty()) Text("No laps yet.", color = Ax.Fog, modifier = Modifier.padding(horizontal = 20.dp)) } }
        itemsIndexed(board.value.orEmpty().take(10)) { i, r ->
            Appear(i) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${i + 1}",
                        color = if (i == 0) Ax.Amber else Ax.Fog,
                        style = MaterialTheme.typography.titleMedium.merge(Tabular),
                        modifier = Modifier.width(28.dp),
                    )
                    Avatar(r.optString("name"), Ax.racer[i % Ax.racer.size], 34.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(r.optString("name"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(
                        lap(r.num("bestLap")),
                        style = MaterialTheme.typography.titleMedium.merge(Tabular),
                        color = if (i == 0) Ax.Amber else Ax.Mist,
                    )
                }
            }
        }
        item { SectionTitle("Previous races") }
        item {
            Loaded(races) { if (it.isEmpty()) Text("No races here yet.", color = Ax.Fog, modifier = Modifier.padding(horizontal = 20.dp)) }
        }
        itemsIndexed(races.value.orEmpty()) { i, s ->
            Appear(i) {
                SessionRow(s.put("trackName", t.value?.optString("name") ?: "").put("myBest", s.opt("bestLap"))) {
                    nav.navigate("session/${s.getString("id")}")
                }
            }
        }
    }
}
