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
fun WelcomeScreen(onCreate: () -> Unit, onSignIn: () -> Unit, onOffline: () -> Unit) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        delay(1300)
        step = 1
        delay(500)
        step = 2
    }
    Box(Modifier.fillMaxSize().glow(alpha = .22f)) {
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
                    // an account is your dashboard: races with friends, live timing, every result; practice works without one
                    PrimaryButton("Create an account", Modifier.fillMaxWidth(), Icons.AutoMirrored.Rounded.ArrowForward) { onCreate() }
                    QuietButton("Sign in", Modifier.fillMaxWidth(), onClick = onSignIn)
                    TextButton(onOffline, Modifier.align(Alignment.CenterHorizontally)) {
                        Text("Practise offline, without an account", color = Ax.Fog)
                    }
                }
            }
        }
    }
}

/** Sign in or create an account: one kind for everyone, to race with friends, watch them live and keep it all. */
@Composable
fun AuthScreen(startCreating: Boolean, onDone: () -> Unit, onBack: () -> Unit) {
    val api = Api.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var create by remember { mutableStateOf(startCreating) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val owner = false // test logins: riders
    fun go(e: String = email, p: String = password) =
        scope.launch {
            busy = true
            error = null
            runCatching { if (create) api.register(e.trim(), p, name.trim()) else api.login(e.trim(), p) }
                .onSuccess { onDone() }
                .onFailure { error = it.message }
            busy = false
        }
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp)
    ) {
        IconButton(onBack, Modifier.offset(x = (-12).dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Spacer(Modifier.height(12.dp))
        Overline("Your Axiom account", Ax.Ember)
        Spacer(Modifier.height(8.dp))
        Text(if (create) "Create your account" else "Welcome back", style = MaterialTheme.typography.displaySmall)
        Spacer(Modifier.height(6.dp))
        Text(
            "Race your friends, watch them live from the pit wall, and keep every lap. Practice works without one.",
            color = Ax.Fog,
        )
        Spacer(Modifier.height(28.dp))
        AnimatedVisibility(create) {
            Column {
                Field(name, { name = it }, "Your name (your driver name)", icon = Icons.Rounded.Person)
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
