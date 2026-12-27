package app.tracklap

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** What to say. Tenths of a second: live times are not accurate enough for more. */
object Words {
    private fun tenths(s: Double) = "%.1f".format(Locale.US, s)

    fun time(s: Double): String {
        val t = (s * 10).roundToInt()
        val m = t / 600
        return if (m == 0) tenths(t / 10.0) else "$m minute${if (m > 1) "s" else ""} ${tenths((t % 600) / 10.0)}"
    }

    fun lap(l: LiveTimer.Lap, gain: Double?): String =
        "Lap ${l.number}. " +
            when {
                !l.good -> "Not timed, G P S was lost"
                gain == null -> time(l.time)
                abs(gain) < 0.05 -> "${time(l.time)}. Same as your best"
                gain < 0 -> "${time(l.time)}. Best lap, by ${time(-gain)}"
                else -> "${time(l.time)}. ${time(gain)} slower"
            }

    fun sector(n: Int, time: Double, gain: Double?) =
        "Sector $n. " +
            if (gain == null) time(time) else if (abs(gain) < 0.05) "Level" else time(abs(gain)) + if (gain < 0) " faster" else " slower"
}

/** Speaks over music, through whatever the phone's sound goes to: a helmet headset, earphones or its speaker. */
class Announcer(context: Context, private val state: (String?) -> Unit = {}) {
    enum class Mode(val label: String) {
        OFF("Voice: off"),
        LAPS("Voice: laps"),
        ALL("Voice: laps and sectors"),
    }

    companion object {
        private fun saved(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)

        fun mode(c: Context) = Mode.entries[saved(c).getInt("voice", Mode.ALL.ordinal).coerceIn(0, 2)]

        fun mode(c: Context, m: Mode) = saved(c).edit().putInt("voice", m.ordinal).apply()

        /** Turn calls on or off. Separate from [mode]: some drivers want calls but no times, or the other way round. */
        fun calls(c: Context) = saved(c).getBoolean("calls", true)

        fun calls(c: Context, on: Boolean) = saved(c).edit().putBoolean("calls", on).apply()
    }

    private val sound = context.getSystemService(AudioManager::class.java)
    private var ready = false
    private var first: String? = null
    private val how =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(how).build()
    private val voice: TextToSpeech = TextToSpeech(context.applicationContext) { ok -> started(ok) }

    private fun started(ok: Int) {
        if (ok != TextToSpeech.SUCCESS || voice.setLanguage(Locale.US) < TextToSpeech.LANG_AVAILABLE) {
            state("This phone has no English voice. Install one in Android's text-to-speech settings.")
            return
        }
        voice.setAudioAttributes(how)
        voice.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    now = texts[id]?.let { it to id!! }
                }

                override fun onDone(id: String?) {
                    texts.remove(id)
                    if (id == now?.second) now = null
                    if (!voice.isSpeaking) sound.abandonAudioFocusRequest(focus)
                }

                @Deprecated("Needed by Android")
                override fun onError(id: String?) {
                    onDone(id)
                }

                override fun onStop(id: String?, interrupted: Boolean) {
                    onDone(id)
                }
            }
        )
        ready = true
        state(null)
        first?.let(::say)
    }

    // words being spoken and their id; ids start "call" or "time"
    @Volatile private var now: Pair<String, String>? = null
    private val texts = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var count = 0

    private fun speak(words: String, queue: Int, kind: String) {
        val id = kind + count++
        texts[id] = words
        if (queue == TextToSpeech.QUEUE_FLUSH) now = words to id
        voice.speak(words, queue, null, id)
    }

    /**
     * A time. New times replace old ones: a late sector time is worth less than the lap time that follows it. A turn call being spoken is
     * never cut: the time waits until it ends.
     */
    fun say(words: String) {
        if (!ready) {
            first = words
            return
        }
        sound.requestAudioFocus(focus)
        if (now?.second?.startsWith("call") == true) speak(words, TextToSpeech.QUEUE_ADD, "time")
        else speak(words, TextToSpeech.QUEUE_FLUSH, "time")
    }

    /** A turn call. It cuts off anything else at once; a time it cut is said again straight after. */
    fun call(words: String) {
        if (!ready) return
        sound.requestAudioFocus(focus)
        val cut = now?.takeIf { it.second.startsWith("time") }?.first
        speak(words, TextToSpeech.QUEUE_FLUSH, "call")
        cut?.let { speak(it, TextToSpeech.QUEUE_ADD, "time") }
    }

    fun close() {
        voice.stop()
        voice.shutdown()
        sound.abandonAudioFocusRequest(focus)
    }
}
