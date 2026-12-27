package app.tracklap

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** A track's centre line, ready for fast "where am I" questions. Metres east and north of [lat0], [lon0]. */
class LiveTrack(
    val x: DoubleArray,
    val y: DoubleArray,
    private val half: DoubleArray,
    private val lat0: Double,
    private val lon0: Double,
    sectors: List<Double>,
) {
    private val n = x.size
    private val at = DoubleArray(n + 1)
    private val heading = DoubleArray(n)
    private val bend = DoubleArray(n)
    val length: Double
    val lines: List<Double>

    init {
        for (i in 0 until n) at[i + 1] = at[i] + hypot(x[(i + 1) % n] - x[i], y[(i + 1) % n] - y[i])
        length = at[n]
        lines = sectors.filter { it > 1 && it < length - 1 }.sorted()
        val r = (3 / (length / n)).toInt().coerceAtLeast(1)
        for (i in 0 until n) {
            val a = (i - r + n) % n
            val b = (i + r) % n
            heading[i] = atan2(y[b] - y[a], x[b] - x[a])
        }
        for (i in 0 until n) bend[i] = turn(heading[(i + r) % n] - heading[(i - r + n) % n]) / (2 * r * length / n)
    }

    private val east: Double
    private val north: Double

    init {
        val s = sin(Math.toRadians(lat0))
        val w = 1 - 0.00669437999014 * s * s
        east = Math.toRadians(1.0) * 6378137 / sqrt(w) * cos(Math.toRadians(lat0))
        north = Math.toRadians(1.0) * 6378137 * (1 - 0.00669437999014) / (w * sqrt(w))
    }

    fun local(lat: Double, lon: Double) = (lon - lon0) * east to (lat - lat0) * north

    /** Distance round the lap, metres off the centre line beyond the edge, and speed along the track. */
    class Spot(val s: Double, val outside: Double, val rate: Double)

    /** Nearest place driven in the right direction; within [reach] metres of [near] when that is known. */
    fun find(px: Double, py: Double, vx: Double, vy: Double, near: Double? = null, reach: Double = 0.0): Spot? {
        var best = -1
        var d = 1e18
        val moving = hypot(vx, vy) > 2
        for (i in 0 until n) {
            if (near != null && abs(wrap(at[i] - near)) > reach) continue
            val q = (x[i] - px) * (x[i] - px) + (y[i] - py) * (y[i] - py)
            if (q < d && (!moving || vx * cos(heading[i]) + vy * sin(heading[i]) > 0)) {
                d = q
                best = i
            }
        }
        if (best < 0) return null
        val c = cos(heading[best])
        val s = sin(heading[best])
        val dx = px - x[best]
        val dy = py - y[best]
        val side = dy * c - dx * s
        val along = (dx * c + dy * s).coerceIn(-1.0, 1.0)
        return Spot(
            (at[best] + along + length) % length,
            sqrt(d) - half[best],
            (vx * c + vy * s) / (1 - bend[best] * side).coerceIn(0.5, 1.5),
        )
    }

    /** How much of a move of [dx] east, [dy] north lies along the track at [s] metres round. */
    fun along(s: Double, dx: Double, dy: Double): Double {
        val i = at.binarySearch(s.mod(length)).let { if (it < 0) -it - 2 else it }.coerceIn(0, n - 1)
        return dx * cos(heading[i]) + dy * sin(heading[i])
    }

    /** The shorter way round. */
    fun wrap(a: Double) = a - (a / length).roundToLong() * length

    private fun turn(a: Double) = a - (a / (2 * PI)).roundToLong() * 2 * PI
}

/**
 * Which way the driver is really going. Uses the GPS direction, unless there is none or it keeps disagreeing with the positions: some
 * receivers always say "north". Once that happens it is not trusted again in this session.
 */
class Course {
    private class Q(val t: Double, val x: Double, val y: Double)

    private val past = ArrayDeque<Q>()
    private var wrong = 0
    private var trust = true

    /** Speed east and north. [bearing] in radians clockwise from north, or null. Null when moving in an unknown direction. */
    fun fix(t: Double, x: Double, y: Double, speed: Double, bearing: Double?): Pair<Double, Double>? {
        while (past.isNotEmpty() && (t - past.first().t > 3 || past.size > 1 && t - past[1].t > 0.9)) past.removeFirst()
        val a = past.firstOrNull()?.takeIf { t - it.t > 0.7 }
        past.addLast(Q(t, x, y))
        if (speed < 2) return if (bearing != null && trust) speed * sin(bearing) to speed * cos(bearing) else 0.0 to 0.0
        val dx = if (a == null) 0.0 else x - a.x
        val dy = if (a == null) 0.0 else y - a.y
        val d = hypot(dx, dy)
        val clear = d > 5
        if (clear && bearing != null) {
            if (dx * sin(bearing) + dy * cos(bearing) < 0) wrong++ else wrong = 0
            if (wrong >= 3) trust = false
        }
        return if (bearing != null && trust) speed * sin(bearing) to speed * cos(bearing)
        else if (clear) speed * dx / d to speed * dy / d else null
    }
}

/**
 * Lap and sector times while driving, from GPS position and speed. Each line crossing is worked out from several fixes before it and those
 * in the [wait] seconds after it, so one bad fix does little harm. A constant GPS error cancels out, because every lap crosses the same
 * line. The engine works out better times after the session.
 */
class LiveTimer(val track: LiveTrack, private val wait: Double = 1.5) {
    /** [exact] once the engine has refined it. [gps] keeps the first estimate of the sectors, to compare like with like. */
    data class Lap(
        val number: Int,
        val start: Double,
        val time: Double,
        val sectors: List<Double>,
        val good: Boolean,
        val gps: List<Double> = sectors,
        val exact: Boolean = false,
    )

    sealed interface Event {
        val t: Double
    }

    data class Started(override val t: Double) : Event

    /** [gain] compares with the same sector of the best lap so far: negative is faster. */
    data class Sector(override val t: Double, val number: Int, val time: Double, val gain: Double?) : Event

    data class Finished(override val t: Double, val lap: Lap) : Event

    private class P(val t: Double, val s: Double, val rate: Double)

    private val points = ArrayDeque<P>()
    private var lost = 0
    private var goal = 0.0
    private var line = 0
    private var cuts = ArrayList<Double>()
    private var good = true
    private var profile = ArrayList<P>()
    private var base = 0.0

    private class Trace(val points: List<P>, val start: Double, val base: Double)

    private val traces = HashMap<Int, Trace>()
    val laps = ArrayList<Lap>()
    val best: Lap?
        get() = bestOf(laps)

    private fun bestOf(l: List<Lap>) = l.filter { it.good }.minByOrNull { it.time }

    /** Seconds slower (or, if negative, faster) than the best lap before it. */
    fun gain(lap: Lap) = if (!lap.good) null else bestOf(laps.filter { it.number < lap.number })?.let { lap.time - it.time }

    /** Replace a lap's times with the engine's better ones, unless they disagree so much that something went wrong. */
    fun refine(number: Int, time: Double, sectors: List<Double>): Boolean {
        val l = laps.getOrNull(number - 1) ?: return false
        if (abs(time - l.time) > 0.6 || sectors.size != l.sectors.size) return false
        laps[number - 1] = l.copy(time = time, sectors = sectors, exact = true)
        return true
    }

    /** When the current lap began, or null before the first crossing. */
    val lapStart: Double?
        get() = cuts.firstOrNull()

    /** Seconds ahead (negative) or behind the best lap at this place on the track. */
    var delta: Double? = null
        private set

    /** The kart's speed at the last fix, metres a second. */
    var speed = 0.0
        private set

    /** Metres round the lap and speed along the track at [t], carried on from the last fix; null after 3 s without one. */
    fun position(t: Double): Pair<Double, Double>? {
        val p = points.lastOrNull()?.takeIf { t - it.t in -1.0..3.0 } ?: return null
        return (p.s + p.rate * (t - p.t)).mod(track.length) to p.rate
    }

    fun fix(t: Double, px: Double, py: Double, vx: Double, vy: Double): List<Event> {
        val last = points.lastOrNull()
        if (last != null && t <= last.t + 0.01) return emptyList()
        val gap = if (last == null) 0.0 else t - last.t
        if (gap > 15) restart()
        val from = points.lastOrNull()
        val guess = from?.let { it.s + it.rate * gap }
        var spot = guess?.let { track.find(px, py, vx, vy, it, 20 + 8 * gap) }
        if (spot == null || spot.outside > 15) {
            if (from != null && ++lost < 4) return emptyList() // one stray fix, or a short trip across the grass
            spot = track.find(px, py, vx, vy)
            if (spot == null || spot.outside > 15) {
                restart()
                return emptyList()
            }
        }
        lost = 0
        speed = hypot(vx, vy)
        val s = if (guess == null) spot.s else guess + track.wrap(spot.s - guess)
        if (guess != null && abs(s - guess) > 40 + 5 * gap || gap > 4) good = false
        if (from == null) {
            goal = track.length
            line = 0
            base = 0.0
            cuts.clear()
        }
        val p = P(t, s, spot.rate)
        points += p
        if (cuts.isNotEmpty()) profile += p
        while (points.size > 3 && t - points[1].t > 12) points.removeFirst()
        updateDelta(p)
        return crossings(t)
    }

    private fun restart() {
        points.clear()
        cuts.clear()
        profile = ArrayList()
        lost = 0
        delta = null
        good = true
    }

    private fun crossings(now: Double): List<Event> {
        val out = ArrayList<Event>()
        while (true) {
            val t = crossing(goal, now) ?: return out
            val stops = track.lines
            if (line == 0) { // the finish line
                if (cuts.isEmpty()) out += Started(t)
                else {
                    cuts += t
                    val lap =
                        Lap(laps.size + 1, cuts[0], t - cuts[0], cuts.zipWithNext { a, b -> b - a }, good && cuts.size == stops.size + 2)
                    laps += lap
                    out += Finished(t, lap)
                    traces[lap.number] = Trace(profile, cuts[0], base)
                    val keep = best?.number
                    traces.keys.removeAll { it != keep && it < lap.number - 1 }
                }
                base = goal
                cuts = arrayListOf(t)
                profile = ArrayList(points.filter { it.s >= goal - 60 })
                good = true
            } else if (cuts.isNotEmpty()) {
                cuts += t
                val time = t - cuts[cuts.size - 2]
                out += Sector(t, line, time, if (good) best?.gps?.getOrNull(line - 1)?.let { time - it } else null)
            }
            line = (line + 1) % (stops.size + 1)
            goal = if (line == 0) base + track.length else (if (cuts.isEmpty()) goal else base) + stops[line - 1]
        }
    }

    /** The moment of passing [goal], once there are fixes at least [wait] seconds later. */
    private fun crossing(goal: Double, now: Double): Double? {
        val k = points.indexOfLast { it.s < goal }
        if (k < 0 || k == points.size - 1) return null
        val rough = points[k].t + (points[k + 1].t - points[k].t) * (goal - points[k].s) / (points[k + 1].s - points[k].s)
        if (now - rough < wait) return null
        if (points[k + 1].t - points[k].t > 4) good = false
        // distance from adding up speed, then one offset that fits the positions around the line
        val d = DoubleArray(points.size)
        for (i in 1 until points.size) d[i] = d[i - 1] + (points[i].rate + points[i - 1].rate) / 2 * (points[i].t - points[i - 1].t)
        var sum = 0.0
        var weight = 0.0
        for (i in points.indices) {
            val w = exp(-((points[i].t - rough) / 2.5).let { it * it } / 2)
            sum += w * (points[i].s - d[i])
            weight += w
        }
        val c = sum / weight
        for (i in 0 until points.size - 1) if (c + d[i] < goal && c + d[i + 1] >= goal) {
            val a = points[i]
            val b = points[i + 1]
            val h = b.t - a.t
            var lo = 0.0
            var hi = h
            repeat(40) {
                val m = (lo + hi) / 2
                if (c + d[i] + a.rate * m + (b.rate - a.rate) / h * m * m / 2 < goal) lo = m else hi = m
            }
            return a.t + lo
        }
        return rough
    }

    private fun updateDelta(p: P) {
        val start = cuts.firstOrNull()
        val where = p.s - base
        delta = null
        val b = best?.let { traces[it.number] }
        if (start == null || !good || b == null) return
        val i = b.points.indexOfLast { it.s - b.base <= where }
        if (i < 0 || i == b.points.size - 1) return
        val u = b.points[i]
        val v = b.points[i + 1]
        delta = p.t - start - (u.t + (v.t - u.t) * (where - (u.s - b.base)) / (v.s - u.s).coerceAtLeast(0.01) - b.start)
    }
}
