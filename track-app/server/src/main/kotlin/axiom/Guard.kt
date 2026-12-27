package axiom

import io.ktor.http.HttpStatusCode
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** Slows down password guessing: after [limit] wrong passwords for one email within [window] ms, sign-in waits until the window passes. */
class SignInGuard(
    private val limit: Int = 8,
    private val window: Long = 15 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val failures = ConcurrentHashMap<String, ArrayDeque<Long>>()

    private fun recent(email: String): ArrayDeque<Long> =
        failures
            .getOrPut(email) { ArrayDeque() }
            .also { q -> synchronized(q) { while (q.isNotEmpty() && now() - q.first() > window) q.removeFirst() } }

    /** Throws when this email is locked out for now. */
    fun check(email: String) {
        val q = recent(email)
        synchronized(q) {
            if (q.size >= limit) {
                val minutes = (window - (now() - q.first()) + 59_999) / 60_000 // rounded up
                throw ApiError(
                    HttpStatusCode.TooManyRequests,
                    "Too many wrong passwords. Try again in $minutes minute${if (minutes == 1L) "" else "s"}.",
                )
            }
        }
    }

    fun failed(email: String) = recent(email).let { q -> synchronized(q) { q.addLast(now()) } }

    fun succeeded(email: String) {
        failures.remove(email)
    }
}

/** Copies at most [max] bytes into [to]; a bigger upload is refused and the partial file removed. */
fun InputStream.saveAtMost(to: File, max: Long, what: String) {
    to.outputStream().use { out ->
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = read(buf)
            if (n < 0) break
            total += n
            if (total > max) {
                out.close()
                to.delete()
                bad("The $what is too big (over ${max / 1_000_000} MB).")
            }
            out.write(buf, 0, n)
        }
    }
}

/** Refuses to run in production with settings that are only safe on a developer's computer. */
fun Config.checkForProduction() {
    if (!production) return
    require(jwtSecret != "dev-only-secret-change-me" && jwtSecret.length >= 32) {
        "Set JWT_SECRET to a random value of at least 32 characters."
    }
    require(!seed) { "Turn off SEED in production: it creates test accounts with known passwords." }
}
