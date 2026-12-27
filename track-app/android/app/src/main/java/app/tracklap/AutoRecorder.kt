package app.tracklap

/** Where chunks go once driving starts. Calls must return quickly. */
interface Sink {
    fun open()

    fun write(chunk: ByteArray)

    fun close()
}

/**
 * Decides when a session starts and ends. While waiting, it keeps the last [KEEP] chunks, so a session always includes the half minute
 * before the kart moved off: the engine uses that stillness to measure the gyroscope's error.
 */
class AutoRecorder(private val sink: Sink) {
    enum class State {
        WAITING,
        RECORDING,
    }

    var state = State.WAITING
        private set

    private val before = ArrayDeque<ByteArray>()
    private var fastSince = 0L
    private var lastFast = 0L
    private var lastFix = 0L
    private var now = 0L
    private var waitingSince = 0L
    private var manual = false
    private var limit = 0L

    fun chunk(b: ByteArray) {
        if (state == State.RECORDING) sink.write(b)
        else {
            before.addLast(b)
            while (before.size > KEEP) before.removeFirst()
        }
    }

    /** [limit] keeps a track survey going at walking speed: it only ends by hand, or after that long. */
    fun start(byHand: Boolean, limit: Long = 0) {
        if (state == State.RECORDING) return
        state = State.RECORDING
        manual = byHand
        this.limit = limit
        lastFast = now
        lastFix = now
        sink.open()
        before.forEach(sink::write)
        before.clear()
    }

    fun finish() {
        if (state == State.RECORDING) {
            state = State.WAITING
            limit = 0
            waitingSince = now
            fastSince = 0
            sink.close()
        }
    }

    /** A GPS fix good enough to trust its speed. */
    fun fix(t: Long, speed: Float) {
        time(t)
        lastFix = t
        if (speed > MOVING) {
            if (fastSince == 0L) fastSince = t
            if (limit == 0L) lastFast = t
        } else if (speed < MOVING / 2) fastSince = 0
        if (state == State.WAITING && fastSince != 0L && t - fastSince >= 3 * SECOND) start(false)
    }

    /** Call about once a second. Returns false when nothing has happened for so long that recording should switch off. */
    fun time(t: Long): Boolean {
        if (t > now) now = t
        if (waitingSince == 0L) waitingSince = now
        if (state == State.WAITING) return now - waitingSince < GIVE_UP
        if (limit > 0) {
            if (now - lastFast > limit) finish()
            return true
        }
        val quiet = now - lastFast
        val lost = now - lastFix > 30 * SECOND
        // Without GPS we cannot tell "parked" from "in a tunnel", so wait much longer. By hand also waits longer.
        if (quiet > if (lost || manual) 15 * MINUTE else 3 * MINUTE) finish()
        return true
    }

    companion object {
        const val SECOND = 1_000_000_000L
        const val MINUTE = 60 * SECOND
        const val KEEP = 30
        const val MOVING = 4f
        const val GIVE_UP = 60 * MINUTE
    }
}
