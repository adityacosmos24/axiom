package app.tracklap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import java.io.File
import kotlin.math.hypot
import kotlin.math.min
import org.json.JSONObject

/** A saved track map (made by the engine). Positions are metres east and north. */
class TrackMap(val file: File) {
    val name: String
    val x: FloatArray
    val y: FloatArray
    val half: FloatArray
    val length: Double
    val width: Double
    val live: LiveTrack

    init {
        val j = JSONObject(file.readText())
        val c = j.getJSONArray("centre")
        val w = j.getJSONArray("half_width")
        name = j.getString("name")
        x = FloatArray(c.length()) { c.getJSONArray(it).getDouble(0).toFloat() }
        y = FloatArray(c.length()) { c.getJSONArray(it).getDouble(1).toFloat() }
        half = FloatArray(w.length()) { w.getDouble(it).toFloat() }
        length = x.indices.sumOf { hypot((x[(it + 1) % x.size] - x[it]).toDouble(), (y[(it + 1) % x.size] - y[it]).toDouble()) }
        width = 2.0 * half.average()
        val o = j.getJSONArray("origin")
        val lines = j.optJSONArray("sectors")
        live =
            LiveTrack(
                DoubleArray(x.size) { c.getJSONArray(it).getDouble(0) },
                DoubleArray(x.size) { c.getJSONArray(it).getDouble(1) },
                DoubleArray(half.size) { w.getDouble(it) },
                o.getDouble(0),
                o.getDouble(1),
                List(lines?.length() ?: 0) { lines!!.getDouble(it) },
            )
    }

    /** Point [side] metres left of the centre line. */
    fun edge(i: Int, side: Float): Pair<Float, Float> {
        val n = x.size
        val a = (i + n - 2) % n
        val b = (i + 2) % n
        val dx = x[b] - x[a]
        val dy = y[b] - y[a]
        val l = hypot(dx, dy).coerceAtLeast(1e-6f)
        return x[i % n] - dy / l * side to y[i % n] + dx / l * side
    }

    companion object {
        fun all(c: Context) = files(c).mapNotNull { runCatching { TrackMap(it) }.getOrNull() }

        /**
         * The phone's track files, one per track: a race's copy of a track (session-*.json, fetched from the server) is left out when the
         * phone already has that track under its own name.
         */
        fun files(c: Context): List<File> {
            val all = RecorderService.tracks(c).listFiles { f -> f.extension == "json" }?.sorted().orEmpty()
            val (race, own) = all.partition { it.name.startsWith("session-") }
            val names = own.mapNotNull { name(it) }.toSet()
            return own + race.filter { name(it) !in names }
        }

        /** The name inside a track file, read without loading the whole map. */
        fun name(f: File): String? =
            runCatching { Regex("\"name\"\\s*:\\s*\"([^\"]*)\"").find(f.bufferedReader().use { r -> CharArray(4096).let { String(it, 0, r.read(it).coerceAtLeast(0)) } })?.groupValues?.get(1) }
                .getOrNull()
    }
}

/** Draws the track, the finish line, and a driven line if there is one. */
class MapView(
    c: Context,
    private val map: TrackMap,
    private val lineX: FloatArray = FloatArray(0),
    private val lineY: FloatArray = FloatArray(0),
) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }

    init {
        contentDescription = "Map of ${map.name}"
    }

    override fun onMeasure(w: Int, h: Int) {
        val s = MeasureSpec.getSize(w)
        setMeasuredDimension(s, s * 3 / 4)
    }

    override fun onDraw(g: Canvas) {
        val pad = 12 * resources.displayMetrics.density
        val x0 = map.x.min()
        val x1 = map.x.max()
        val y0 = map.y.min()
        val y1 = map.y.max()
        val k = min((width - 2 * pad) / (x1 - x0 + 10), (height - 2 * pad) / (y1 - y0 + 10))
        fun sx(x: Float) = width / 2 + (x - (x0 + x1) / 2) * k
        fun sy(y: Float) = height / 2 - (y - (y0 + y1) / 2) * k
        val road = Path().apply { fillType = Path.FillType.EVEN_ODD }
        for (side in listOf(1f, -1f)) {
            for (i in map.x.indices) {
                val (x, y) = map.edge(i, side * map.half[i])
                if (i == 0) road.moveTo(sx(x), sy(y)) else road.lineTo(sx(x), sy(y))
            }
            road.close()
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(58, 64, 74)
        g.drawPath(road, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = pad / 8
        paint.color = Color.rgb(170, 178, 189)
        g.drawPath(road, paint)
        if (lineX.size > 1) {
            val p = Path()
            for (i in lineX.indices) if (i == 0) p.moveTo(sx(lineX[i]), sy(lineY[i])) else p.lineTo(sx(lineX[i]), sy(lineY[i]))
            paint.color = Screen.AMBER
            paint.strokeWidth = pad / 5
            g.drawPath(p, paint)
        }
        val (a, b) = map.edge(0, map.half[0] + 2) to map.edge(0, -map.half[0] - 2)
        paint.color = Color.WHITE
        paint.strokeWidth = pad / 3
        g.drawLine(sx(a.first), sy(a.second), sx(b.first), sy(b.second), paint)
    }
}
