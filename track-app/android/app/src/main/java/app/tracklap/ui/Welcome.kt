package app.tracklap.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.tracklap.BuildConfig
import app.tracklap.net.Api
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun WelcomeScreen(onRole: (String) -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        delay(1300)
        step = 1
        delay(500)
        step = 2
    }
    Box(Modifier.fillMaxSize().background(Ax.Ink).glow(alpha = .22f)) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp)) {
            Spacer(Modifier.weight(1f))
            Logo(72.dp, animate = true)
            Spacer(Modifier.height(28.dp))
            AnimatedVisibility(step >= 1, enter = fadeIn(tween(600)) + slideInVertically(tween(600)) { it / 3 }) {
                Column {
                    Wordmark(size = 30)
                    Spacer(Modifier.height(14.dp))
                    Text("Every lap, understood.", style = MaterialTheme.typography.displaySmall, color = Ax.Mist)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Accurate lap times from the phone in your pocket, a co-driver in your ear, and a 3D replay of every session.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = Ax.Fog,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(step >= 2, enter = fadeIn(tween(500)) + slideInVertically(tween(500)) { it / 2 }) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoleCard(
                        Icons.Rounded.SportsMotorsports,
                        "I race",
                        "Join track sessions, ride with friends, and get every lap and a replay.",
                    ) {
                        onRole("rider")
                    }
                    RoleCard(Icons.Rounded.Flag, "I run a track", "Start sessions, sign riders in with a QR code, and keep every race.") {
                        onRole("owner")
                    }
                    // recording, live timing and track mapping all work offline: no account needed to try them
                    val ctx = LocalContext.current
                    TextButton(
                        { ctx.startActivity(android.content.Intent(ctx, app.tracklap.ToolsActivity::class.java)) },
                        Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Text("Practise on my own, without an account", color = Ax.Fog)
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleCard(icon: ImageVector, title: String, body: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Ax.Carbon)
            .border(1.dp, Ax.Line, RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(Ax.Ember.copy(alpha = .14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = Ax.Ember)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = Ax.Fog)
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = Ax.Fog)
    }
}

/** Sign in or create an account for the role chosen on the welcome screen. */
@Composable
fun AuthScreen(role: String, onDone: () -> Unit, onBack: () -> Unit) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var create by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val owner = role == "owner"
    fun go(e: String = email, p: String = password) =
        scope.launch {
            busy = true
            error = null
            runCatching { if (create) api.register(e.trim(), p, name.trim(), role) else api.login(e.trim(), p) }
                .onSuccess { onDone() }
                .onFailure { error = it.message }
            busy = false
        }
    Column(
        Modifier.fillMaxSize().background(Ax.Ink).systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp)
    ) {
        IconButton(onBack, Modifier.offset(x = (-12).dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Spacer(Modifier.height(12.dp))
        Overline(if (owner) "Track owner" else "Rider", Ax.Ember)
        Spacer(Modifier.height(8.dp))
        Text(if (create) "Create your account" else "Welcome back", style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(6.dp))
        Text(
            if (owner) "Run sessions and keep your track's history in one place." else "Your laps, your friends, your replays.",
            color = Ax.Fog,
        )
        Spacer(Modifier.height(28.dp))
        AnimatedVisibility(create) {
            Column {
                Field(name, { name = it }, if (owner) "Track or business name" else "Your name", icon = Icons.Rounded.Person)
                Spacer(Modifier.height(12.dp))
            }
        }
        Field(email, { email = it }, "Email", keyboard = KeyboardType.Email, icon = Icons.Rounded.AlternateEmail)
        Spacer(Modifier.height(12.dp))
        Field(password, { password = it }, "Password", password = true, icon = Icons.Rounded.Lock)
        if (create)
            Text(
                "At least 8 characters.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ax.Fog,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp),
            )
        AnimatedVisibility(error != null) { Text(error ?: "", color = Ax.Rose, modifier = Modifier.padding(top = 12.dp)) }
        Spacer(Modifier.height(22.dp))
        PrimaryButton(
            if (create) "Create account" else "Sign in",
            Modifier.fillMaxWidth(),
            busy = busy,
            enabled = email.isNotBlank() && password.isNotBlank() && (!create || name.isNotBlank()),
        ) {
            go()
        }
        TextButton(
            {
                create = !create
                error = null
            },
            Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp),
        ) {
            Text(if (create) "I already have an account" else "New to Axiom? Create an account", color = Ax.Mist)
        }
        ServerAddress(api)
        if (BuildConfig.DEMO_LOGINS) {
            Spacer(Modifier.height(24.dp))
            Overline("Test accounts")
            Spacer(Modifier.height(10.dp))
            val demo =
                if (owner) listOf("owner@axiom.test" to "Ring Circuit Ops")
                else listOf("aditya@axiom.test" to "Aditya", "meera@axiom.test" to "Meera", "kabir@axiom.test" to "Kabir")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                demo.forEach { (e, n) ->
                    AssistChip(
                        {
                            create = false
                            go(e, if (owner) "axiom-owner-2026" else "axiom-rider-2026")
                        },
                        { Text(n) },
                        leadingIcon = { Icon(Icons.Rounded.Bolt, null, tint = Ax.Amber, modifier = Modifier.size(16.dp)) },
                    )
                }
            }
        }
    }
}

/** Where Axiom's server is: tucked away, for testing against a computer on the same Wi-Fi or another server. */
@Composable
private fun ServerAddress(api: Api) {
    var open by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf(api.server) }
    var saved by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton({ open = !open }) {
            Text(
                if (open) "Hide server address" else "Server: ${api.server.removePrefix("http://").removePrefix("https://")}",
                color = Ax.Dim,
            )
        }
        AnimatedVisibility(open) {
            Column {
                Field(
                    address,
                    {
                        address = it.trim()
                        saved = false
                    },
                    "Server address",
                    keyboard = KeyboardType.Uri,
                    icon = Icons.Rounded.Dns,
                )
                Text(
                    "For a test on your Wi-Fi: http:// and your computer's address with :8090, for example http://192.168.1.20:8090",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ax.Fog,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp),
                )
                Spacer(Modifier.height(8.dp))
                QuietButton(if (saved) "Saved" else "Use this server", Modifier.fillMaxWidth()) {
                    api.server = if (address.startsWith("http")) address else "http://$address"
                    saved = true
                }
            }
        }
    }
}
