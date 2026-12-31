package app.tracklap.net

import android.content.Context
import app.tracklap.BuildConfig
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class ApiException(val code: Int, message: String) : Exception(message)

/** The signed-in person, as the server describes them. */
data class Me(val id: String, val email: String, val name: String, val role: String, val kart: String = "", val colour: Int = 0) {
    val owner
        get() = role == "owner"
}

/** Talks to the Axiom server. One instance for the app; the sign-in survives restarts. */
class Api(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)
    var server: String
        get() = prefs.getString("server", BuildConfig.SERVER)!!
        set(v) = prefs.edit().putString("server", v.trimEnd('/')).apply()

    private var token: String?
        get() = prefs.getString("token", null)
        set(v) = prefs.edit().putString("token", v).apply()

    var me: Me? = prefs.getString("me", null)?.let { parseMe(JSONObject(it)) }
        private set

    val signedIn
        get() = token != null && me != null

    private fun parseMe(j: JSONObject) =
        Me(j.getString("id"), j.getString("email"), j.getString("name"), j.getString("role"), j.optString("kart"), j.optInt("colour"))

    /** Saves the driver profile on the server, so it is the same on every phone you sign in on. */
    suspend fun updateMe(name: String, kart: String, colour: Int) {
        val u = JSONObject(call("PUT", "/api/me", JSONObject().put("name", name).put("kart", kart).put("colour", colour).toString()))
        prefs.edit().putString("me", u.toString()).apply()
        me = parseMe(u)
    }

    private fun keep(j: JSONObject) {
        token = j.getString("token")
        val u = j.getJSONObject("user")
        prefs.edit().putString("me", u.toString()).apply()
        me = parseMe(u)
    }

    fun signOut() {
        prefs.edit().remove("token").remove("me").apply()
        me = null
    }

    private suspend fun call(method: String, path: String, body: Any? = null, type: String = "application/json"): String =
        withContext(Dispatchers.IO) {
            val c =
                (URL(server + path).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = 8000
                    readTimeout = 60000
                    token?.let { setRequestProperty("Authorization", "Bearer $it") }
                    if (body != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", type)
                    }
                }
            try {
                when (body) {
                    is JSONObject -> c.outputStream.use { it.write(body.toString().toByteArray()) }
                    is File -> {
                        c.setFixedLengthStreamingMode(body.length())
                        c.outputStream.use { o -> body.inputStream().use { it.copyTo(o) } }
                    }
                    is ByteArray -> c.outputStream.use { it.write(body) }
                }
                val ok = c.responseCode in 200..299
                val text = (if (ok) c.inputStream else c.errorStream)?.use(InputStream::readBytes)?.decodeToString() ?: ""
                if (!ok) {
                    if (c.responseCode == 401 && path != "/api/auth/login") signOut()
                    throw ApiException(
                        c.responseCode,
                        runCatching { JSONObject(text).getString("error") }.getOrElse { "The server said ${c.responseCode}." },
                    )
                }
                text
            } catch (e: java.io.IOException) {
                throw ApiException(0, "Can't reach Axiom. Check your internet connection.")
            } finally {
                c.disconnect()
            }
        }

    private suspend fun obj(method: String, path: String, body: Any? = null) = JSONObject(call(method, path, body))

    private suspend fun arr(path: String) = JSONArray(call("GET", path))

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")

    suspend fun login(email: String, password: String) =
        keep(obj("POST", "/api/auth/login", JSONObject().put("email", email).put("password", password)))

    suspend fun register(email: String, password: String, name: String) =
        keep(
            obj(
                "POST",
                "/api/auth/register",
                JSONObject().put("email", email).put("password", password).put("name", name).put("role", "rider"),
            )
        )

    suspend fun tracks() = arr("/api/tracks")

    suspend fun trackMap(id: String) = call("GET", "/api/tracks/$id/map")

    suspend fun trackSessions(id: String) = arr("/api/tracks/$id/sessions")

    suspend fun leaderboard(id: String) = arr("/api/tracks/$id/leaderboard")

    suspend fun importTrack(name: String, city: String, data: ByteArray, width: Double?, clockwise: Boolean?) =
        obj(
            "POST",
            "/api/tracks/import?name=${q(name)}&city=${q(city)}" +
                (width?.let { "&width=$it" } ?: "") +
                (clockwise?.let { "&direction=" + if (it) "clockwise" else "anticlockwise" } ?: ""),
            data,
        )

    suspend fun sessions() = arr("/api/sessions")

    suspend fun session(id: String) = obj("GET", "/api/sessions/$id")

    suspend fun createSession(trackId: String, title: String, roomId: String? = null, driving: Boolean = true) =
        obj(
            "POST",
            "/api/sessions",
            JSONObject().put("trackId", trackId).put("title", title).put("driving", driving).apply { roomId?.let { put("roomId", it) } },
        )

    suspend fun join(code: String, watch: Boolean = false) = obj("POST", "/api/sessions/join", JSONObject().put("code", code).put("watch", watch))

    /** Join a session you can already see (one in your room), to drive or to watch. */
    suspend fun joinById(id: String, watch: Boolean) = obj("POST", "/api/sessions/join", JSONObject().put("id", id).put("watch", watch))

    /** Everyone's latest live timing: rider id -> lap, speed, best, last, delta, along, running and age in ms. */
    suspend fun liveTiming(id: String) = obj("GET", "/api/sessions/$id/live")

    /** Friends: who you race with. Added by email or from the people you have raced with; both ways. */
    suspend fun friends() = arr("/api/friends")

    suspend fun friendSuggestions() = arr("/api/friends/suggestions")

    suspend fun addFriend(email: String? = null, userId: String? = null) =
        obj("POST", "/api/friends", JSONObject().apply { email?.let { put("email", it) }; userId?.let { put("userId", it) } })

    suspend fun removeFriend(id: String) = call("DELETE", "/api/friends/$id")

    /** The host puts friends on the race's grid. */
    suspend fun invite(id: String, userIds: List<String>) =
        obj("POST", "/api/sessions/$id/riders", JSONObject().put("userIds", org.json.JSONArray(userIds)))

    /** Off the grid before the start: the host removes someone, or you leave. */
    suspend fun leave(id: String, user: String) = call("DELETE", "/api/sessions/$id/riders/$user")

    /** On the grid: armed and waiting for the start, or not. */
    suspend fun ready(id: String, ready: Boolean) = obj("POST", "/api/sessions/$id/ready", JSONObject().put("ready", ready))

    suspend fun addRider(id: String, email: String) = obj("POST", "/api/sessions/$id/riders", JSONObject().put("email", email))

    suspend fun start(id: String) = obj("POST", "/api/sessions/$id/start")

    suspend fun end(id: String) = obj("POST", "/api/sessions/$id/end")

    suspend fun live(id: String, data: JSONObject) = call("POST", "/api/sessions/$id/live", data)

    suspend fun upload(id: String, recording: File) = obj("PUT", "/api/sessions/$id/recording", recording)

    suspend fun replay(id: String) = call("GET", "/api/sessions/$id/replay")

    suspend fun coach(id: String) = obj("GET", "/api/sessions/$id/coach")

    suspend fun report(id: String, user: String) = obj("GET", "/api/sessions/$id/riders/$user/report")

    // --- recordings: every one kept on your account, with its telemetry ---

    suspend fun recordings() = arr("/api/recordings")

    /** Upload [f] (once: the server ignores the same file again), timed on the track named [track]. */
    suspend fun uploadRecording(f: File, track: String?) =
        obj("PUT", "/api/recordings/${q(f.nameWithoutExtension)}" + (track?.let { "?track=${q(it)}" } ?: ""), f)

    /** The host's upload of [user]'s recording [f] for race [id]: it goes onto their account, as their laps in this race. */
    suspend fun addRiderRecording(id: String, user: String, f: File) =
        obj("PUT", "/api/sessions/$id/riders/$user/recording?name=${q(f.nameWithoutExtension)}", f)

    suspend fun deleteRecording(name: String) = call("DELETE", "/api/recordings/${q(name)}")

    /** A recording from your account to [to], written whole or not at all. */
    suspend fun downloadRecording(name: String, to: File) =
        withContext(Dispatchers.IO) {
            val c =
                (URL("$server/api/recordings/${q(name)}/file").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 60000
                    token?.let { setRequestProperty("Authorization", "Bearer $it") }
                }
            try {
                if (c.responseCode !in 200..299) throw ApiException(c.responseCode, "The server said ${c.responseCode}.")
                val part = File(to.path + ".part")
                c.inputStream.use { i -> part.outputStream().use { i.copyTo(it) } }
                if (!part.renameTo(to)) throw ApiException(0, "Could not save $name.")
            } catch (e: java.io.IOException) {
                throw ApiException(0, "Can't reach Axiom. Check your internet connection.")
            } finally {
                c.disconnect()
            }
        }

    suspend fun rooms() = arr("/api/rooms")

    suspend fun room(id: String) = obj("GET", "/api/rooms/$id")

    suspend fun createRoom(name: String) = obj("POST", "/api/rooms", JSONObject().put("name", name))

    suspend fun joinRoom(code: String) = obj("POST", "/api/rooms/join", JSONObject().put("code", code))

    companion object {
        @Volatile private var one: Api? = null

        fun get(c: Context) = one ?: synchronized(this) { one ?: Api(c.applicationContext).also { one = it } }
    }
}

/** JSON arrays as lists, for Compose. */
fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

fun JSONObject.text(k: String) = if (isNull(k)) null else optString(k).takeIf { it.isNotEmpty() }

fun JSONObject.num(k: String) = if (isNull(k) || !has(k)) null else optDouble(k).takeIf { !it.isNaN() }
