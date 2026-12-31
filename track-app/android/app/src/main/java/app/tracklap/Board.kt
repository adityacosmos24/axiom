package app.tracklap

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.Inflater
import org.json.JSONArray
import org.json.JSONObject

/**
 * The leaderboard, kept on the phone with no server: your own results go in when you open a recording's laps, friends' results arrive by
 * scanning the QR code on their phone, and a whole board can be passed on as a file. Every result has a key (driver and recording), so
 * scanning or importing the same thing twice changes nothing.
 */
object Board {
    data class Driver(val id: String, val name: String, val kart: String = "", val colour: Int = 0, /** shown beside the name, like Admin */ val badge: String = "")

    /** The app's own driver: the demo runs that come with the app are his, and a profile named kqubit is him. */
    val ADMIN = Driver("kqubit", "kqubit", "", 1, "Admin")

    /** Recordings that come with the app, to show new drivers what their results will look like. */
    fun isDemo(recording: File) = recording.nameWithoutExtension.endsWith("_demo-kqubit")

    data class Lap(val time: Double, val sectors: List<Double>, val off: Boolean = false)

    data class Result(
        val driver: Driver,
        /** the recording's name: with the driver's id, what makes a result unique */
        val session: String,
        val track: String,
        /** yyyy-mm-dd, the day it was driven */
        val day: String,
        val laps: List<Lap>,
        val ideal: Double? = null,
        val kerbs: Int = 0,
    ) {
        val key get() = driver.id + "/" + session
        /** the fastest lap, as the engine reports it; a lap marked possibly off track still counts, and shows its flag */
        val best get() = laps.minByOrNull { it.time }
    }

    /** One driver's day at a track, for the standings. */
    data class Row(
        val driver: Driver,
        val best: Double,
        val laps: Int,
        /** sum of this driver's best sectors that day: the lap they had in them */
        val possible: Double?,
        val bestSectors: List<Double>,
        val ideal: Double?,
        val results: List<Result>,
    )

    data class Day(val day: String, val rows: List<Row>, /** for each sector, the driver who was fastest in it and their time */ val sectorKings: List<Pair<Driver, Double>>)

    data class AllTime(val driver: Driver, val best: Double, val day: String)

    const val QR_PREFIX = "AXR1:"
    private const val MAX_QR = 2000

    // ---- results as text: compact JSON, deflated, base64 for a QR code ----

    fun toJson(r: Result): JSONObject =
        JSONObject()
            .put("d", JSONObject().put("i", r.driver.id).put("n", r.driver.name).put("k", r.driver.kart).put("c", r.driver.colour).apply { if (r.driver.badge.isNotEmpty()) put("b", r.driver.badge) })
            .put("s", r.session)
            .put("t", r.track)
            .put("y", r.day)
            .put("l", JSONArray().apply {
                for (l in r.laps)
                    put(JSONArray().put(cs(l.time)).put(JSONArray().apply { l.sectors.forEach { put(cs(it)) } }).put(if (l.off) 1 else 0))
            })
            .apply {
                r.ideal?.let { put("i", cs(it)) }
                put("k", r.kerbs)
            }

    fun fromJson(j: JSONObject): Result {
        val d = j.getJSONObject("d")
        val laps = j.getJSONArray("l")
        return Result(
            Driver(d.getString("i"), d.getString("n"), d.optString("k"), d.optInt("c"), d.optString("b")),
            j.getString("s"),
            j.getString("t"),
            j.getString("y"),
            List(laps.length()) { n ->
                val l = laps.getJSONArray(n)
                val s = l.getJSONArray(1)
                Lap(l.getInt(0) / 100.0, List(s.length()) { s.getInt(it) / 100.0 }, l.optInt(2) == 1)
            },
            if (j.has("i")) j.getInt("i") / 100.0 else null,
            j.optInt("k"),
        )
    }

    /** The text for a results QR code. A very long session keeps its fastest laps, so the code stays readable. */
    fun encode(r: Result): String {
        var keep = r
        while (true) {
            val s = QR_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(deflate(toJson(keep).toString().toByteArray()))
            if (s.length <= MAX_QR || keep.laps.size <= 5) return s
            val fast = keep.laps.sortedBy { it.time }.take(keep.laps.size * 3 / 4).toSet()
            keep = keep.copy(laps = keep.laps.filter { it in fast })
        }
    }

    fun decode(text: String): Result? =
        if (!text.startsWith(QR_PREFIX)) null
        else runCatching { fromJson(JSONObject(String(inflate(Base64.getUrlDecoder().decode(text.removePrefix(QR_PREFIX)))))) }.getOrNull()

    /** A whole board as a file another phone can add to its own. */
    fun export(all: Collection<Result>): String =
        JSONObject().put("axiom_board", 1).put("results", JSONArray().apply { all.forEach { put(toJson(it)) } }).toString()

    fun import(text: String): List<Result> {
        val j = JSONObject(text)
        require(j.has("axiom_board")) { "This is not an Axiom leaderboard file" }
        val a = j.getJSONArray("results")
        return List(a.length()) { fromJson(a.getJSONObject(it)) }
    }

    /** Adds [new] to [old]: a result already there is replaced, and a driver's newest name and kart are used everywhere. */
    fun merge(old: Collection<Result>, new: Collection<Result>): List<Result> {
        val m = LinkedHashMap<String, Result>()
        for (r in old) m[r.key] = r
        for (r in new) m[r.key] = r
        val names = HashMap<String, Driver>()
        for (r in new) names[r.driver.id] = r.driver
        return m.values.map { r -> names[r.driver.id]?.let { r.copy(driver = it) } ?: r }
    }

    // ---- standings ----

    fun tracks(all: Collection<Result>) = all.groupingBy { it.track }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    /** Each day at [track], newest first, drivers by their best lap. */
    fun days(all: Collection<Result>, track: String): List<Day> =
        all.filter { it.track == track && it.best != null }
            .groupBy { it.day }
            .toSortedMap(reverseOrder())
            .map { (day, rs) ->
                val rows =
                    rs.groupBy { it.driver.id }.values.map { mine ->
                        val laps = mine.flatMap { it.laps }
                        val clean = laps
                        val n = clean.maxOf { it.sectors.size }
                        val bests = (0 until n).map { i -> clean.mapNotNull { it.sectors.getOrNull(i) }.min() }
                        Row(
                            mine.maxBy { it.session }.driver,
                            clean.minOf { it.time },
                            laps.size,
                            if (n > 0 && clean.all { it.sectors.size == n }) bests.sum() else null,
                            bests,
                            mine.mapNotNull { it.ideal }.minOrNull(),
                            mine.sortedBy { it.session },
                        )
                    }.sortedBy { it.best }
                val n = rows.maxOfOrNull { it.bestSectors.size } ?: 0
                val kings = (0 until n).mapNotNull { i -> rows.filter { it.bestSectors.size > i }.minByOrNull { it.bestSectors[i] }?.let { it.driver to it.bestSectors[i] } }
                Day(day, rows, kings)
            }

    /** Everyone's fastest lap ever at [track]. */
    fun allTime(all: Collection<Result>, track: String): List<AllTime> =
        all.filter { it.track == track && it.best != null }
            .groupBy { it.driver.id }
            .values
            .map { rs ->
                val r = rs.minBy { it.best!!.time }
                AllTime(rs.maxBy { it.day + it.session }.driver, r.best!!.time, r.day)
            }
            .sortedBy { it.best }

    // ---- on the phone ----

    private fun file(c: Context) = File(c.filesDir, "board.json")

    fun load(c: Context): List<Result> = runCatching { import(file(c).readText()) }.getOrDefault(emptyList())

    fun save(c: Context, all: Collection<Result>) {
        val f = file(c)
        val tmp = File(f.path + ".tmp")
        tmp.writeText(export(all))
        tmp.renameTo(f)
    }

    /** Adds results, returning how many were new. */
    @Synchronized
    fun add(c: Context, new: Collection<Result>): Int {
        val old = load(c)
        val keys = old.map { it.key }.toSet()
        save(c, merge(old, new))
        return new.count { it.key !in keys }
    }

    @Synchronized
    fun remove(c: Context, r: Result) = save(c, load(c).filter { it.key != r.key })

    private fun prefs(c: Context) = c.getSharedPreferences("profile", Context.MODE_PRIVATE)

    /** You, as other phones will see you. Null until you have set a name. */
    fun me(c: Context): Driver? {
        // signed in: your account is your driver, kept on the server
        val api = app.tracklap.net.Api.get(c)
        val acct = api.me?.takeIf { api.signedIn }
        if (acct != null) {
            val id = if (acct.name.equals(ADMIN.name, true)) ADMIN.id else acct.id
            val p = prefs(c)
            if (p.getString("id", null) != id || p.getString("name", null) != acct.name || p.getString("kart", "") != acct.kart || p.getInt("colour", -1) != acct.colour)
                return setMe(c, acct.name, acct.kart, acct.colour, id)
            return Driver(id, acct.name, acct.kart, acct.colour, if (id == ADMIN.id) ADMIN.badge else "")
        }
        val p = prefs(c)
        val name = p.getString("name", null) ?: return null
        val id = p.getString("id", null)!!
        val kart = p.getString("kart", "")!!
        val colour = p.getInt("colour", 0)
        if (name.equals(ADMIN.name, true) && id != ADMIN.id) return setMe(c, name, kart, colour) // made before the admin existed
        return Driver(id, name, kart, colour, if (id == ADMIN.id) ADMIN.badge else "")
    }

    @Synchronized
    fun setMe(c: Context, name: String, kart: String, colour: Int, account: String? = null): Driver {
        val p = prefs(c)
        val old = p.getString("id", null)
        val id = account ?: if (name.trim().equals(ADMIN.name, true)) ADMIN.id else if (old == null || old == ADMIN.id) UUID.randomUUID().toString().take(12) else old
        p.edit().putString("id", id).putString("name", name.trim()).putString("kart", kart.trim()).putInt("colour", colour).apply()
        val me = Driver(id, name.trim(), kart.trim(), colour, if (id == ADMIN.id) ADMIN.badge else "")
        // your own results carry your newest name, and follow you if your id changed
        val all = load(c)
        if (all.any { it.driver.id == id || it.driver.id == old })
            save(c, all.map { if (it.driver.id == id || it.driver.id == old) it.copy(driver = me) else it }.let { merge(emptyList(), it) })
        return me
    }

    /** Your result for one recording, from the engine's report; also put on your board. Null without a profile or full laps. */
    fun own(c: Context, recording: File, track: String, q: LapReport): Result? {
        val me = if (isDemo(recording)) me(c)?.takeIf { it.id == ADMIN.id } ?: ADMIN else me(c) ?: return null
        if (q.laps.none { !it.pit }) return null
        val r =
            Result(
                me,
                recording.nameWithoutExtension,
                track,
                recording.name.take(10),
                q.laps.filter { !it.pit }.map { Lap(it.time, it.sectors, it.off) }, // a pit lap is not a racing lap
                q.ideal?.time,
                q.kerbs.values.sum(),
            )
        add(c, listOf(r))
        return r
    }

    private fun cs(s: Double) = Math.round(s * 100).toInt()

    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION, true)
        d.setInput(b)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun inflate(b: ByteArray): ByteArray {
        val i = Inflater(true)
        i.setInput(b)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!i.finished()) {
            val n = i.inflate(buf)
            if (n == 0 && (i.needsInput() || i.needsDictionary())) break
            out.write(buf, 0, n)
        }
        i.end()
        require(out.size() < 1_000_000)
        return out.toByteArray()
    }
}
