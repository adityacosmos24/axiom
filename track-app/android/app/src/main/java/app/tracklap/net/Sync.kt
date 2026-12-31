package app.tracklap.net

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.tracklap.Board
import app.tracklap.RecorderService
import app.tracklap.TrackMap
import app.tracklap.ui.Sessions
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Your recordings live on your Axiom account: signed in, every one made on this phone goes up (once), and every one on the account
 * comes down to a phone that does not have it (a new phone, after a reinstall). The server works each out with the same engine, keeps
 * the whole telemetry, and puts a recording made during a race into that race's results.
 */
object Sync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)

    /** Recordings the account has: shown as synced. */
    var onAccount by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Recordings someone else put on the account (the race's host), by whom. */
    var addedBy by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** What sync is doing, for the home screen; null when there is nothing to say. */
    var note by mutableStateOf<String?>(null)
        private set

    /** Start a sync, unless one is running or nobody is signed in. [onNew] runs if recordings came down from the account. */
    fun now(c: Context, onNew: () -> Unit = {}) {
        val api = Api.get(c)
        if (!api.signedIn || !busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (run(c.applicationContext, api)) onNew()
            } catch (e: Exception) {
                Log.w("Sync", "sync: ${e.message}")
                note = "Not synced: ${e.message}"
            } finally {
                busy.set(false)
            }
        }
    }

    /** True if anything came down. */
    private suspend fun run(c: Context, api: Api): Boolean {
        val there = api.recordings().objects().associateBy { it.getString("name") }
        onAccount = there.keys
        addedBy = there.filterValues { !it.isNull("addedBy") }.mapValues { it.value.getString("addedBy") }
        val dir = RecorderService.sessions(c).apply { mkdirs() }
        val recording = RecorderService.status.recording
        val mine =
            Sessions.all(c).filter { f ->
                // not the bundled demo runs, nor one still being written
                !Board.isDemo(f) && !(recording && System.currentTimeMillis() - f.lastModified() < 60_000)
            }
        val up = mine.filter { f -> there[f.nameWithoutExtension]?.optLong("bytes") != f.length() }
        val down = there.keys - mine.map { it.nameWithoutExtension }.toSet() - gone(c)
        var done = 0
        for (f in up) {
            note = "Saving to your account · ${++done} of ${up.size}"
            val track = Sessions.summary(f)?.track ?: Sessions.track(c, f)?.let(TrackMap::name)
            api.uploadRecording(f, track)
            onAccount = onAccount + f.nameWithoutExtension
        }
        done = 0
        for (n in down) {
            note = "Bringing back from your account · ${++done} of ${down.size}"
            api.downloadRecording(n, File(dir, "$n.trk"))
        }
        note = if (up.isEmpty() && down.isEmpty()) null else "All recordings saved to your account"
        return down.isNotEmpty()
    }

    /** Deleted on this phone: deleted on the account too, so it does not come back. */
    fun delete(c: Context, name: String) {
        forget(c, name)
        val api = Api.get(c)
        if (!api.signedIn) return
        scope.launch {
            runCatching { api.deleteRecording(name) }
                .onSuccess {
                    onAccount = onAccount - name
                    c.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().remove("gone:$name").apply()
                }
        }
    }

    /** Names deleted here whose delete has not reached the server yet: never brought back. */
    private fun gone(c: Context) =
        c.getSharedPreferences("sync", Context.MODE_PRIVATE).all.keys.filter { it.startsWith("gone:") }.map { it.removePrefix("gone:") }.toSet()

    private fun forget(c: Context, name: String) =
        c.getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putBoolean("gone:$name", true).apply()
}
