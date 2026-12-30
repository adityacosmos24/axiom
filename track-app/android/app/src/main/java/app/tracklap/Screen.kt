package app.tracklap

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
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
            if (size >= 20f) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (size >= 26f) letterSpacing = -0.01f
        }

    /** Frosted glass: a see-through fill, a bright hairline edge, round corners. */
    protected fun glass(radius: Int = 22, fill: IntArray = intArrayOf(0x1FFFFFFF, 0x0AFFFFFF), edge: Int = 0x33FFFFFF) =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, fill).apply {
            cornerRadius = dp(radius).toFloat()
            setStroke(dp(1), edge)
        }

    /** A glass button; [primary] makes it the warm ember gradient used for the one main action on a screen. */
    protected fun button(label: String, primary: Boolean = false, click: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            minHeight = dp(52)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            stateListAnimator = null
            elevation = 0f
            val face =
                if (primary)
                    GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(AMBER, Color.rgb(255, 181, 71))).apply {
                        cornerRadius = dp(18).toFloat()
                    }
                else glass(18)
            background = InsetDrawable(RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), face, null), dp(3), dp(5), dp(3), dp(5))
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { click() }
        }

    /** Groups [v] on one glass card. */
    protected fun card(vararg v: View) =
        column(*v).apply {
            background = glass()
            setPadding(dp(18), dp(14), dp(18), dp(16))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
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
                isVerticalScrollBarEnabled = false
            }
        window.setBackgroundDrawable(Aurora())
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

/** The backdrop behind every screen: deep ink with soft ember, violet and sky glows for the glass to catch. */
class Aurora : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(c: Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        c.drawColor(Color.rgb(11, 14, 19))
        fun blob(color: Int, alpha: Int, x: Float, y: Float, r: Float) {
            paint.shader = RadialGradient(x, y, r, Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r, paint)
        }
        blob(Screen.AMBER, 80, w * .9f, h * .05f, w * .85f)
        blob(Color.rgb(139, 92, 246), 56, w * .1f, h * .45f, w * .9f)
        blob(Color.rgb(96, 165, 250), 40, w * .8f, h * .95f, w * .95f)
    }

    override fun setAlpha(a: Int) {}

    override fun setColorFilter(f: ColorFilter?) {}

    @Deprecated("Needed by Android")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/** Minutes, seconds and hundredths. */
fun lapTime(s: Double): String {
    val c = Math.round(s * 100)
    return "%d:%02d.%02d".format(Locale.US, c / 6000, c / 100 % 60, c % 100)
}
