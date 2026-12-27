package app.tracklap

/**
 * Turn calls, like a rally co-driver: "Right 3, long, into left 2". Each call starts early enough that its words end [ready] seconds before
 * the corner. Fixed rules only, never an LLM: a late or invented call is dangerous. [length] is the lap length the corner positions were
 * measured on.
 */
class Codriver(val corners: List<Corner>, val length: Double, private val ready: Double = 1.6) {
    data class Corner(val number: Int, val start: Double, val call: String) {
        /** Seconds the words take: about 0.35 s a word, as the engine assumes. */
        val talk = 0.35 * call.replace(",", "").split(" ").count { it.isNotBlank() } + 0.2
    }

    // a corner straight after one whose call ends "into …" was already called with it
    private val chained =
        corners.indices.filter { corners[it].call.contains(", into ") }.map { corners[(it + 1) % corners.size].number }.toSet()
    private val said = HashMap<Int, Double>()
    // this driver's speed every BIN metres round the lap, learned as they drive: karts speed up out of one corner towards the next
    // [solved]: places the engine has worked out from every sensor; until then, straight lines between GPS fixes, which miss the braking
    private var profile = DoubleArray(0)
    private var solved = BooleanArray(0)
    private var last: Pair<Double, Double>? = null
    private var pace = 1.0

    private fun size(lap: Double) {
        val n = (lap / BIN).toInt().coerceAtLeast(1)
        if (profile.size != n) {
            profile = DoubleArray(n)
            solved = BooleanArray(n)
            last = null
        }
    }

    private fun put(i: Int, v: Double) {
        profile[i] = if (profile[i] == 0.0) v else 0.6 * profile[i] + 0.4 * v
    }

    /** A fix: [s] metres round a lap of [lap] metres at [speed] m/s. Fills in the speed profile from the last fix to this one. */
    fun learn(s: Double, speed: Double, lap: Double = length) {
        size(lap)
        val n = profile.size
        val here = (s.mod(lap) / BIN).toInt() % n
        // this lap's pace against the profile, compared at the same place: a speed carried on from an older fix would not be
        if (solved[here] && profile[here] > 1 && speed > 1) pace = (0.7 * pace + 0.3 * speed / profile[here]).coerceIn(0.8, 1.25)
        val (s0, v0) = last ?: (s to speed)
        last = s to speed
        val ds = (s - s0).mod(lap)
        if (ds > 60 || speed < 1) return // a gap or a stop: start again
        var d = 0.0
        while (d <= ds) {
            val i = ((s0 + d).mod(lap) / BIN).toInt() % n
            if (!solved[i]) put(i, v0 + (speed - v0) * (if (ds > 0) d / ds else 1.0))
            d += BIN
        }
    }

    /** The engine's speed after a lap: (metres round the lap, m/s) every 0.1 s. Trusted over the GPS fixes. */
    fun learn(points: List<Pair<Double, Double>>, lap: Double = length) {
        size(lap)
        val n = profile.size
        val sum = DoubleArray(n)
        val count = IntArray(n)
        for ((s, v) in points) {
            val i = (s.mod(lap) / BIN).toInt() % n
            sum[i] += v
            count[i]++
        }
        for (i in 0 until n) if (count[i] > 0) {
            if (!solved[i]) profile[i] = 0.0
            solved[i] = true
            put(i, sum[i] / count[i])
        }
    }

    /** Seconds to drive [gap] metres from [s] at [speed] now: by the learned profile, scaled to this lap's pace, where it is known. */
    private fun eta(s: Double, gap: Double, speed: Double, lap: Double): Double {
        val n = profile.size
        if (n == 0) return gap / speed
        var t = 0.0
        var d = 0.0
        while (d < gap) {
            val step = minOf(BIN, gap - d)
            val v = profile[((s + d).mod(lap) / BIN).toInt() % n]
            t += step / (if (v > 1) v * pace else speed)
            d += step
        }
        return t
    }

    /** The call to start now, if any. [s]: metres round the lap on a lap of [lap] metres; [speed]: metres a second now. */
    fun at(t: Double, s: Double, speed: Double, lap: Double = length): Corner? {
        if (speed < 4) return null
        for (c in corners) {
            if (c.number in chained || t - (said[c.number] ?: -1e9) < 10) continue
            val gap = (c.start * lap / length - s).mod(lap)
            if (gap > speed * (c.talk + ready) * 2 || gap > lap / 2) continue
            val left = eta(s, gap, speed, lap)
            // too close to finish the words with half a second to spare: say nothing rather than talk into the corner
            if (left <= c.talk + ready) {
                said[c.number] = t
                if (left > c.talk + 0.5) return c
            }
        }
        return null
    }

    /** For the log: share of the lap the engine's profile covers, and the predicted seconds to [c] from [s]. */
    fun explain(c: Corner, s: Double, speed: Double, lap: Double = length) =
        "solved=${solved.count { it }}/${solved.size} eta=${"%.2f".format(eta(s, (c.start * lap / length - s).mod(lap), speed, lap))}"

    fun reset() {
        said.clear()
        profile = DoubleArray(0)
        solved = BooleanArray(0)
        last = null
        pace = 1.0
    }

    private companion object {
        const val BIN = 2.0
    }
}
