package app.tracklap

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors

/** Shared look and helpers for every screen. */
abstract class Screen : Activity() {
    protected val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()

    protected fun dp(x: Int) = (x * resources.displayMetrics.density).toInt()

    protected fun text(size: Float, color: Int = Color.WHITE, words: String = "") =
        TextView(this).apply {
            textSize = size
            setTextColor(color)
            text = words
            setPadding(0, dp(4), 0, dp(4))
        }

    protected fun button(label: String, click: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            minHeight = dp(48)
            setOnClickListener { click() }
        }

    protected fun row(vararg v: View) = LinearLayout(this).apply { v.forEach(::addView) }

    protected fun column(vararg v: View) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            v.forEach(::addView)
        }

    protected fun page(vararg v: View) {
        val scroll =
            ScrollView(this).apply {
                addView(column(*v).apply { setPadding(dp(20), dp(16), dp(20), dp(24)) })
                clipToPadding = false
            }
        scroll.setOnApplyWindowInsetsListener { w, i ->
            if (Build.VERSION.SDK_INT >= 30) {
                val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                w.setPadding(s.left, s.top, s.right, s.bottom)
            } else @Suppress("DEPRECATION") w.setPadding(0, i.systemWindowInsetTop, 0, i.systemWindowInsetBottom)
            i
        }
        setContentView(scroll)
    }

    private var wanted: String? = null

    /** Tell the recorder what to do, asking for location first if needed. */
    protected fun record(action: String) {
        val need = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (action == RecorderService.STOP || allowed()) RecorderService.send(this, action)
        else {
            wanted = action
            requestPermissions(need.toTypedArray(), 1)
        }
    }

    protected fun allowed() = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        if (allowed()) wanted?.let { RecorderService.send(this, it) }
        else say("Lap times and maps need your precise location. Allow it in the app's settings.")
        wanted = null
    }

    protected fun say(message: String) {
        if (!isFinishing && !isDestroyed)
            AlertDialog.Builder(this).setMessage(message.replaceFirstChar { it.uppercase() }).setPositiveButton("OK", null).show()
    }

    protected fun confirm(message: String, yes: String, no: String, action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message).setNegativeButton(no, null).setPositiveButton(yes) { _, _ -> action() }.show()
    }

    /** Slow work off the screen's thread; [done] gets the result back on it, unless the screen has closed. */
    protected fun <T> later(job: () -> T, done: (Result<T>) -> Unit) {
        work.execute {
            val r = runCatching(job)
            main.post { if (!isDestroyed) done(r) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        work.shutdown()
    }

    companion object {
        val GREY = Color.rgb(140, 150, 165)
        val AMBER = Color.rgb(255, 95, 46) // Axiom fog and ember
    }
}

/** Minutes, seconds and hundredths. */
fun lapTime(s: Double): String {
    val c = Math.round(s * 100)
    return "%d:%02d.%02d".format(Locale.US, c / 6000, c / 100 % 60, c % 100)
}
