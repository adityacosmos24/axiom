package app.tracklap

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Saves chunks on its own thread, so a slow disk never delays the sensors. */
class SessionFile(private val next: () -> Pair<File, ByteArray>, private val failed: (String) -> Unit) : Sink {
    private val io = Executors.newSingleThreadExecutor()
    private var out: FileOutputStream? = null
    private var unsaved = 0

    private fun run(work: () -> Unit) =
        io.execute {
            try {
                work()
            } catch (e: IOException) {
                runCatching { out?.close() }
                out = null
                failed(e.message ?: "The phone could not save the recording")
            }
        }

    /** [next] gives the new file and its first chunk (who, which phone). */
    override fun open() =
        next().let { (f, first) ->
            run {
                f.parentFile?.mkdirs()
                out =
                    FileOutputStream(f).also {
                        it.write(first)
                        it.fd.sync()
                    }
                unsaved = 0
            }
        }

    override fun write(chunk: ByteArray) = run {
        out?.let {
            it.write(chunk)
            if (++unsaved >= 5) {
                it.fd.sync()
                unsaved = 0
            }
        }
    }

    override fun close() = run {
        out?.let {
            it.fd.sync()
            it.close()
        }
        out = null
    }

    fun shutdown() {
        io.shutdown()
        io.awaitTermination(5, TimeUnit.SECONDS)
    }
}
