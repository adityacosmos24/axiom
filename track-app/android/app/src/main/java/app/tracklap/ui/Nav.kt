package app.tracklap.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.tracklap.net.Api
import java.io.File
import kotlinx.coroutines.launch

/** Opens straight into starting a race, after signing in if needed. */
const val RACE = "axiom://race"

@Composable
fun AxiomApp(link: String?, onLinkUsed: () -> Unit) {
    val ctx = LocalContext.current
    val api = Api.get(ctx)
    val nav = rememberNavController()
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val enter = fadeIn(tween(260)) + slideInHorizontally(tween(320)) { it / 10 }
    val exit = fadeOut(tween(200))
    fun home() = nav.navigate("home") { popUpTo(0) }
    // a join link: join, then open the session
    LaunchedEffect(link, api.signedIn) {
        // from practice: Race with friends, once signed in
        if (link == RACE && api.signedIn) {
            onLinkUsed()
            nav.navigate("new-session?room=")
            return@LaunchedEffect
        }
        if (link != null && link != RACE && api.signedIn) {
            val code = link.substringAfterLast('/')
            onLinkUsed()
            runCatching { api.join(code) }
                .onSuccess { nav.navigate("session/${it.getString("id")}") }
                .onFailure { snack.showSnackbar(it.message ?: "Couldn't join") }
        }
    }
    Aurora {
    Scaffold(containerColor = Color.Transparent, snackbarHost = { SnackbarHost(snack) }) { _ ->
        NavHost(
            nav,
            if (api.signedIn) "home" else "welcome",
            Modifier.fillMaxSize(),
            enterTransition = { enter },
            exitTransition = { exit },
            popEnterTransition = { fadeIn(tween(260)) },
            popExitTransition = { fadeOut(tween(200)) + slideOutHorizontally(tween(300)) { it / 10 } },
        ) {
            composable("welcome") { WelcomeScreen { nav.navigate("auth/$it") } }
            composable("auth/{role}") { b -> AuthScreen(b.arguments!!.getString("role")!!, ::home) { nav.popBackStack() } }
            composable("home") { if (api.me?.owner == true) OwnerHome(nav) else RiderHome(nav) }
            composable("scan") {
                ScanScreen({ code ->
                    scope.launch {
                        runCatching { api.join(code) }
                            .onSuccess { nav.navigate("session/${it.getString("id")}") { popUpTo("home") } }
                            .onFailure {
                                nav.popBackStack()
                                snack.showSnackbar(it.message ?: "Couldn't join")
                            }
                    }
                }) {
                    nav.popBackStack()
                }
            }
            composable("session/{id}") { b -> SessionScreen(b.arguments!!.getString("id")!!, nav) }
            composable("new-session?room={room}") { b -> NewSessionScreen(nav, b.arguments?.getString("room")) }
            composable("replay/{id}") { b ->
                ReplayScreen(File(ctx.cacheDir, "replay-${b.arguments!!.getString("id")}.json")) { nav.popBackStack() }
            }
            composable("import") { ImportTrackScreen(nav) }
            composable("track/{id}") { b -> TrackScreen(b.arguments!!.getString("id")!!, nav) }
            composable("room/{id}") { b -> RoomScreen(b.arguments!!.getString("id")!!, nav) }
            composable("settings") {
                SettingsScreen(nav) {
                    api.signOut()
                    nav.navigate("welcome") { popUpTo(0) }
                }
            }
        }
    }
    }
}

/** Opens the 3D replay of a session once its data is downloaded. */
suspend fun openReplay(api: Api, ctx: android.content.Context, nav: NavHostController, id: String) {
    File(ctx.cacheDir, "replay-$id.json").writeText(api.replay(id))
    nav.navigate("replay/$id")
}
