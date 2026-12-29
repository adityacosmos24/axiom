package app.tracklap

import android.content.Context
import java.io.File

/**
 * Track maps that come with the app (assets/tracks, copied from the server's seed at build time), so practice works at those tracks
 * with no server and no walk round. Each version is installed once: a map the user deleted stays deleted until the app brings a new one.
 */
object Bundled {
    @Volatile private var done = false

    fun install(c: Context, dir: File) {
        if (done) return
        synchronized(this) {
            if (done) return
            done = true
            runCatching {
                val prefs = c.getSharedPreferences("bundled-tracks", Context.MODE_PRIVATE)
                for (name in c.assets.list("tracks").orEmpty().filter { it.endsWith(".json") }) {
                    val bytes = c.assets.open("tracks/$name").use { it.readBytes() }
                    val key = "${bytes.size}:${bytes.contentHashCode()}"
                    if (prefs.getString(name, null) == key) continue
                    dir.mkdirs()
                    val tmp = File(dir, "$name.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(File(dir, name))) tmp.delete() else prefs.edit().putString(name, key).apply()
                }
            }
        }
    }
}
