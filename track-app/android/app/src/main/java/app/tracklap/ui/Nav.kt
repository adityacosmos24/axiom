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

/** Opens the racing screens (rooms, races, the pit wall), after signing in if needed. */
const val RACE = "axiom://race"

/** Practice on your own, without an account. Remembers that the welcome has been seen. */
fun openHome(ctx: android.content.Context) {
    ctx.getSharedPreferences("app", android.content.Context.MODE_PRIVATE).edit().putBoolean("practice", true).apply()
    ctx.startActivity(
        android.content.Intent(ctx, PracticeActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
    )
    (ctx as? android.app.Activity)?.finish()
}

@Composable
fun AxiomApp(link: String?, accounts: Boolean, onLinkUsed: () -> Unit) {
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
        // from home: Race with friends, once signed in, is the racing screens
        if (link == RACE) {
            if (api.signedIn) onLinkUsed()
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
            when {
                api.signedIn -> "home"
                accounts || link != null -> "auth?create=false" // came from practice to race, or with a join link
                else -> "welcome"
            },
            Modifier.fillMaxSize(),
            enterTransition = { enter },
            exitTransition = { exit },
            popEnterTransition = { fadeIn(tween(260)) },
            popExitTransition = { fadeOut(tween(200)) + slideOutHorizontally(tween(300)) { it / 10 } },
        ) {
            composable("welcome") {
                WelcomeScreen(onCreate = { nav.navigate("auth?create=true") }, onSignIn = { nav.navigate("auth?create=false") }, onOffline = { openHome(ctx) })
            }
            composable("auth?create={create}") { b ->
                // signed in or signed up: straight to your dashboard
                AuthScreen(b.arguments?.getString("create") == "true", { home() }) { if (!nav.popBackStack()) openHome(ctx) }
            }
            composable("home") { Dashboard(nav) }
            composable("friends") { FriendsScreen(nav) }
            composable("races") { SessionsTab(nav) }
            composable("tracks") { TracksTab(nav) }
            composable("scan?watch={watch}") { b ->
                val watch = b.arguments?.getString("watch") == "true"
                ScanScreen({ code ->
                    scope.launch {
                        runCatching { api.join(code, watch) }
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
                    openHome(ctx)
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
