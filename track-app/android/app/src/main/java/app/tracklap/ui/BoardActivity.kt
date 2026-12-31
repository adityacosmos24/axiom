package app.tracklap.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.core.content.FileProvider
import app.tracklap.Board
import app.tracklap.LapReport
import app.tracklap.RecorderService
import app.tracklap.TrackMap
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The leaderboard, all on the phone: your driver profile, friends added by scanning the QR code of their results, and standings for
 * each day and of all time. Opened with [SHARE] set to a recording's name, it goes straight to that result's QR code.
 */
class BoardActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(b)
        val share = intent.getStringExtra(SHARE)
        setContent { AxiomTheme { Aurora { BoardApp(share) { finish() } } } }
    }

    companion object {
        const val SHARE = "share"

        /** Your laps from recordings already worked out, for a profile made after them. */
        fun backfill(c: Context) {
            val me = Board.me(c) ?: return
            val have = Board.load(c).filter { it.driver.id == me.id }.map { it.session }.toSet()
            val tracks = RecorderService.tracks(c).listFiles().orEmpty()
            for (rec in RecorderService.sessions(c).listFiles { f -> f.extension == "trk" }.orEmpty()) {
                if (rec.nameWithoutExtension in have) continue
                val out = File(rec.path + ".laps.json")
                val used = File(rec.path + ".laps.track")
                if (!out.exists() || !used.exists()) continue
                val key = used.readText()
                val track = tracks.firstOrNull { key == it.name + it.lastModified() + app.tracklap.ui.Sessions.ENGINE } ?: continue
                runCatching { Board.own(c, rec, TrackMap(track).name, LapReport.read(out)) }
            }
        }
    }
}

private sealed interface Page {
    data object Main : Page

    data object Profile : Page

    data object Scan : Page

    data class Qr(val session: String?) : Page

    data class Driver(val id: String, val track: String) : Page
}

@Composable
fun BoardApp(share: String?, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var me by remember { mutableStateOf(Board.me(ctx)) }
    var all by remember { mutableStateOf(Board.load(ctx)) }
    var page by remember { mutableStateOf<Page>(if (me == null) Page.Profile else if (share != null) Page.Qr(share) else Page.Main) }
    fun reload() {
        all = Board.load(ctx)
        me = Board.me(ctx)
    }
    LaunchedEffect(me?.id) {
        if (me != null) {
            withContext(Dispatchers.IO) { BoardActivity.backfill(ctx) }
            reload()
        }
    }
    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    val n =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                                Board.add(ctx, Board.import(text))
                            }
                        }
                    n.onSuccess { toast(if (it == 0) "Nothing new in that file" else "Added $it result${if (it == 1) "" else "s"}") }
                        .onFailure { toast(it.message ?: "That file could not be read") }
                    reload()
                }
        }
    val back: () -> Unit = { if (page == Page.Main || (page == Page.Profile && me == null)) close() else page = Page.Main }
    BackHandler(onBack = back)
    when (val p = page) {
        Page.Profile ->
            ProfilePage(me, onBack = back) { name, kart, colour ->
                val api = app.tracklap.net.Api.get(ctx)
                if (api.signedIn)
                    scope.launch {
                        // signed in: the profile lives on the server, and this phone follows it
                        runCatching { api.updateMe(name.trim(), kart.trim(), colour) }
                            .onSuccess {
                                me = Board.me(ctx)
                                all = Board.load(ctx)
                                page = if (share != null) Page.Qr(share) else Page.Main
                            }
                            .onFailure { toast(it.message ?: "Could not save your profile. Check the connection.") }
                    }
                else {
                    me = Board.setMe(ctx, name, kart, colour)
                    all = Board.load(ctx)
                    page = if (share != null) Page.Qr(share) else Page.Main
                }
            }
        Page.Scan ->
            ScanScreen(
                { text ->
                    val r = Board.decode(text)
                    if (r != null) {
                        val n = Board.add(ctx, listOf(r))
                        toast(
                            if (r.driver.id == me?.id) "That's your own result"
                            else if (n == 0) "${r.driver.name}'s result was already here, now updated"
                            else "Added ${r.driver.name}: best lap ${lap(r.best?.time)}"
                        )
                        reload()
                    }
                    page = Page.Main
                },
                onClose = { page = Page.Main },
                accept = { it.startsWith(Board.QR_PREFIX) },
                title = "Scan a friend's results",
                hint = "On their phone: Leaderboard, then Share my results",
                canType = false,
            )
        is Page.Qr -> QrPage(all.filter { it.driver.id == me?.id }.sortedByDescending { it.session }, p.session, onBack = back)
        is Page.Driver -> DriverPage(all, p.id, p.track, me?.id, onBack = back) { r ->
            Board.remove(ctx, r)
            reload()
        }
        Page.Main ->
            MainPage(
                me!!,
                all,
                onBack = close,
                onProfile = { page = Page.Profile },
                onShare = { page = Page.Qr(null) },
                onScan = { page = Page.Scan },
                onDriver = { id, track -> page = Page.Driver(id, track) },
                onExport = {
                    val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
                    val f = File(dir, "axiom-leaderboard-${LocalDate.now()}.json")
                    f.writeText(Board.export(all))
                    ctx.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND)
                                .setType("application/json")
                                .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f))
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            "Send the leaderboard",
                        )
                    )
                },
                onImport = { pick.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) },
            )
    }
}

private fun pretty(day: String): String =
    runCatching { LocalDate.parse(day).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.UK)) }.getOrDefault(day)

private fun colour(d: Board.Driver) = Ax.racer[d.colour.mod(Ax.racer.size)]

private fun who(d: Board.Driver, me: String?) = if (d.id == me) "${d.name} (you)" else d.name

@Composable
private fun Frame(title: String, onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize()) {
        TopBar(title, onBack, actions)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }

@Composable
private fun MainPage(
    me: Board.Driver,
    all: List<Board.Result>,
    onBack: () -> Unit,
    onProfile: () -> Unit,
    onShare: () -> Unit,
    onScan: () -> Unit,
    onDriver: (String, String) -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    val tracks = remember(all) { Board.tracks(all) }
    var track by remember(tracks) { mutableStateOf(tracks.firstOrNull()) }
    Frame("Leaderboard", onBack) {
        Appear(0) {
            Panel(onClick = onProfile) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(me.name, colour(me), 48.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(me.name, style = MaterialTheme.typography.titleLarge)
                            if (me.badge.isNotEmpty()) {
                                Spacer(Modifier.width(8.dp))
                                Badge(me.badge)
                            }
                        }
                        Text(if (me.kart.isBlank()) "Driver profile" else "Kart ${me.kart}", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                    }
                    Icon(Icons.Rounded.Edit, "Edit profile", tint = Ax.Fog)
                }
            }
        }
        Appear(1) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton("Share my results", Modifier.weight(1f), Icons.Rounded.QrCode2, onClick = onShare)
                QuietButton("Scan a friend", Modifier.weight(1f), Icons.Rounded.QrCodeScanner, onClick = onScan)
            }
        }
        if (track == null) {
            Panel {
                Empty(
                    Icons.Rounded.EmojiEvents,
                    "No results yet",
                    "Open Laps on one of your recordings and it lands here. Then swap QR codes with the people you raced: each of you taps Share my results, the others tap Scan a friend.",
                )
            }
        } else {
            if (tracks.size > 1)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (t in tracks) FilterChip(t == track, { track = t }, { Text(t) })
                }
            val t = track!!
            val ever = remember(all, t) { Board.allTime(all, t) }
            val days = remember(all, t) { Board.days(all, t) }
            Appear(2) {
                Panel {
                    Overline("All time at $t")
                    Spacer(Modifier.height(10.dp))
                    ever.forEachIndexed { i, a ->
                        Standing(i + 1, a.driver, me.id, a.best, if (i == 0) null else a.best - ever[0].best, pretty(a.day)) { onDriver(a.driver.id, t) }
                    }
                }
            }
            days.forEachIndexed { k, d ->
                Appear(3 + k) { DayPanel(d, me.id) { onDriver(it, t) } }
            }
        }
        Appear(4) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                QuietButton("Send the whole board to a friend", Modifier.fillMaxWidth(), Icons.Rounded.IosShare, onClick = onExport)
                QuietButton("Add a board file a friend sent", Modifier.fillMaxWidth(), Icons.Rounded.FileOpen, onClick = onImport)
                Text(
                    "Everything stays on this phone. Times come from each driver's phone sensors, not an official timing system.",
                    color = Ax.Dim,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun Standing(place: Int, d: Board.Driver, me: String, best: Double, gap: Double?, sub: String, onClick: () -> Unit) {
    val mine = d.id == me
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (mine) Ax.Ember.copy(alpha = .10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$place",
            Modifier.width(26.dp),
            style = MaterialTheme.typography.titleMedium.merge(Tabular),
            color = if (place == 1) Ax.Amber else Ax.Fog,
        )
        Avatar(d.name, colour(d), 34.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(who(d, me) + if (d.kart.isNotBlank()) "  ·  #${d.kart}" else "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (d.badge.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Badge(d.badge)
                }
            }
            Text(sub, color = Ax.Fog, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(lap(best), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = if (place == 1) Ax.Amber else Ax.Mist)
            if (gap != null) Text("+%.2f".format(Locale.US, gap), color = Ax.Fog, style = MaterialTheme.typography.bodyMedium.merge(Tabular))
        }
    }
}

@Composable
private fun DayPanel(d: Board.Day, me: String, onDriver: (String) -> Unit) =
    Panel {
        Overline(pretty(d.day))
        Spacer(Modifier.height(10.dp))
        d.rows.forEachIndexed { i, r ->
            val sub =
                buildList {
                        add("${r.laps} laps")
                        r.possible?.let { add("best sectors ${lap(it)}") }
                    }
                    .joinToString("  ·  ")
            Standing(i + 1, r.driver, me, r.best, if (i == 0) null else r.best - d.rows[0].best, sub) { onDriver(r.driver.id) }
        }
        if (d.sectorKings.isNotEmpty() && d.rows.size > 1) {
            Spacer(Modifier.height(10.dp))
            Overline("Fastest in each sector")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                d.sectorKings.forEachIndexed { i, (who, t) ->
                    Column(
                        Modifier.weight(1f).glass(RoundedCornerShape(14.dp)).padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Text("S${i + 1}", color = Ax.Fog, style = MaterialTheme.typography.labelMedium)
                        Text("%.2f".format(Locale.US, t), style = MaterialTheme.typography.titleMedium.merge(Tabular))
                        Text(if (who.id == me) "You" else who.name, color = colour(who), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }

@Composable
private fun ProfilePage(me: Board.Driver?, onBack: () -> Unit, onSave: (String, String, Int) -> Unit) {
    var name by remember { mutableStateOf(me?.name.orEmpty()) }
    var kart by remember { mutableStateOf(me?.kart.orEmpty()) }
    var c by remember { mutableIntStateOf(me?.colour ?: 0) }
    Frame(if (me == null) "Your driver profile" else "Edit profile", onBack) {
        Text(
            "This is how you appear on your friends' leaderboards. Signed in, it and every recording are saved to your Axiom account; otherwise they stay on this phone.",
            color = Ax.Fog,
        )
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Avatar(name.ifBlank { "?" }, Ax.racer[c], 84.dp)
        }
        Field(name, { name = it.take(24) }, "Name", icon = Icons.Rounded.Person)
        Field(kart, { kart = it.take(6) }, "Kart number (optional)", icon = Icons.Rounded.Tag)
        Overline("Your colour")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Ax.racer.forEachIndexed { i, col ->
                Box(
                    Modifier.size(40.dp)
                        .clip(CircleShape)
                        .background(col)
                        .border(3.dp, if (i == c) Color.White else Color.Transparent, CircleShape)
                        .clickable { c = i }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        PrimaryButton("Save", Modifier.fillMaxWidth(), enabled = name.isNotBlank()) { onSave(name, kart, c) }
    }
}

@Composable
private fun QrPage(mine: List<Board.Result>, start: String?, onBack: () -> Unit) {
    var pick by remember { mutableStateOf(mine.firstOrNull { it.session == start } ?: mine.firstOrNull()) }
    Frame("Share my results", onBack) {
        val r = pick
        if (r == null) {
            Panel {
                Empty(
                    Icons.Rounded.Timer,
                    "No results to share yet",
                    "Record a session, then open Laps on it. Your laps are added here and you can show them as a QR code.",
                )
            }
            return@Frame
        }
        val text = remember(r) { Board.encode(r) }
        Text("Ask your friends to tap Scan a friend on their Leaderboard and point at this code.", color = Ax.Fog)
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Color.White).padding(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            QrCode(text, Modifier.fillMaxWidth(), Color.Black, ErrorCorrectionLevel.L)
        }
        Panel {
            Overline("${r.track}  ·  ${pretty(r.day)}")
            Spacer(Modifier.height(10.dp))
            Row {
                Stat("Best lap", lap(r.best?.time), Modifier.weight(1f), Ax.Amber)
                Stat("Laps", "${r.laps.size}", Modifier.weight(1f))
                r.ideal?.let { Stat("Ideal line", lap(it), Modifier.weight(1f)) }
            }
        }
        if (mine.size > 1) {
            Overline("Choose a session")
            for (m in mine)
                Panel(onClick = { pick = m }, padding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${pretty(m.day)}  ${m.session.drop(11).take(5).replace('-', ':')}", style = MaterialTheme.typography.titleMedium)
                            Text("${m.track}  ·  ${m.laps.size} laps", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(lap(m.best?.time), style = MaterialTheme.typography.titleMedium.merge(Tabular), color = if (m == r) Ax.Ember else Ax.Mist)
                    }
                }
        }
    }
}

@Composable
private fun DriverPage(all: List<Board.Result>, id: String, track: String, me: String?, onBack: () -> Unit, onRemove: (Board.Result) -> Unit) {
    val rs = all.filter { it.driver.id == id && it.track == track }.sortedByDescending { it.session }
    val d = rs.firstOrNull()?.driver
    var ask by remember { mutableStateOf<Board.Result?>(null) }
    Frame(d?.let { who(it, me) } ?: "Driver", onBack) {
        if (d == null) return@Frame
        val fastest = rs.mapNotNull { it.best?.time }.minOrNull()
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(d.name, colour(d), 52.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(track, style = MaterialTheme.typography.titleLarge)
                    Text("${rs.size} session${if (rs.size == 1) "" else "s"}" + if (d.kart.isNotBlank()) "  ·  kart ${d.kart}" else "", color = Ax.Fog)
                }
                Stat("Best", lap(fastest), accent = Ax.Amber)
            }
        }
        for (r in rs) {
            val best = r.best
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Overline("${pretty(r.day)}  ${r.session.drop(11).take(5).replace('-', ':')}", modifier = Modifier.weight(1f))
                    TextButton({ ask = r }) { Text("Remove", color = Ax.Fog) }
                }
                r.ideal?.let { Text("Ideal line: ${lap(it)}  ·  kerb hits ${r.kerbs}", color = Ax.Fog, style = MaterialTheme.typography.bodyMedium) }
                Spacer(Modifier.height(6.dp))
                r.laps.forEachIndexed { i, l ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Lap ${i + 1}", Modifier.width(62.dp), color = Ax.Fog, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            lap(l.time),
                            Modifier.width(84.dp),
                            style = MaterialTheme.typography.titleMedium.merge(Tabular),
                            color = if (l == best) Ax.Amber else if (l.off) Ax.Dim else Ax.Mist,
                        )
                        Text(
                            l.sectors.joinToString("   ") { "%.2f".format(Locale.US, it) } + if (l.off) "   off track" else "",
                            color = Ax.Fog,
                            style = MaterialTheme.typography.bodyMedium.merge(Tabular),
                        )
                    }
                }
            }
        }
    }
    ask?.let { r ->
        AlertDialog(
            { ask = null },
            confirmButton = {
                TextButton({
                    onRemove(r)
                    ask = null
                }) { Text("Remove", color = Ax.Ember) }
            },
            dismissButton = { TextButton({ ask = null }) { Text("Keep") } },
            title = { Text("Remove this session?") },
            text = { Text("It goes from this phone's leaderboard. Scan the QR code again to bring it back.") },
            containerColor = Ax.Slate,
        )
    }
}
