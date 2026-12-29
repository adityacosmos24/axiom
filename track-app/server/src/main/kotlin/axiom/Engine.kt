package axiom

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.*
import kotlinx.serialization.json.*

/** The Rust engine, run as a program: the same code as on the phone, so both give the same laps. */
class Engine(private val binary: String) {
    private fun run(args: List<String>, timeout: Long = 300): String {
        val p = ProcessBuilder(listOf(binary) + args).redirectErrorStream(false).start()
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        if (!p.waitFor(timeout, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            error("The engine took too long.")
        }
        if (p.exitValue() != 0) throw IllegalArgumentException(err.trim().ifEmpty { "The engine failed." })
        return out
    }

    /** A track file from KML, GPX, GeoJSON, CSV or a track file. Throws with a readable message. */
    fun import(file: File, name: String, width: Double?, clockwise: Boolean?): JsonObject =
        Json.parseToJsonElement(
                run(
                    listOf("--import", file.path, name) +
                        (width?.let { listOf("--width", "$it") } ?: emptyList()) +
                        (clockwise?.let { listOf(if (it) "--clockwise" else "--anticlockwise") } ?: emptyList())
                )
            )
            .jsonObject

    /** Full report for one recording on one track. */
    fun process(recording: File, track: File): JsonObject = Json.parseToJsonElement(run(listOf(recording.path, track.path))).jsonObject
}

/** Everything the 3D replay needs for a whole session: the track, the weather, and each racer on one shared clock. */
object Replay {
    private val COLORS = listOf("#FF6A3D", "#4FB3FF", "#3DDC97", "#F5C84B", "#C08CFF", "#FF5C8A", "#6EE7F0", "#E8EEF5")

    private fun r(v: Double, d: Int = 2): Double {
        val k = 10.0.pow(d)
        return round(v * k) / k
    }

    private fun arr(v: JsonElement?, d: Int = 2, every: Int = 1) =
        JsonArray((v as? JsonArray).orEmpty().filterIndexed { i, _ -> i % every == 0 }.map { JsonPrimitive(r(it.jsonPrimitive.double, d)) })

    /** Seconds since 1970 at the recording's own time zero, from its GPS clock pairs; null if it has none. */
    fun start(report: JsonObject): Double? =
        (report["clock"] as? JsonArray)?.firstOrNull()?.jsonArray?.let { it[1].jsonPrimitive.double / 1000 - it[0].jsonPrimitive.double }

    fun track(map: JsonObject, corners: JsonElement?, ideal: JsonElement? = null): JsonObject {
        val c = map["centre"]!!.jsonArray
        val h = map["half_width"]!!.jsonArray
        val step = max(1, c.size / 1500) // about 0.5 m apart: keep every 1–2 m
        return buildJsonObject {
            put("name", map["name"]!!)
            put("origin", map["origin"]!!)
            put("sectors", map["sectors"] ?: JsonArray(emptyList()))
            put(
                "centre",
                JsonArray(
                    c.filterIndexed { i, _ -> i % step == 0 }
                        .map { p -> JsonArray(p.jsonArray.map { JsonPrimitive(r(it.jsonPrimitive.double)) }) }
                ),
            )
            put("half", JsonArray(h.filterIndexed { i, _ -> i % step == 0 }.map { JsonPrimitive(r(it.jsonPrimitive.double)) }))
            (map["height"] as? JsonArray)?.let { z ->
                put("z", JsonArray(z.filterIndexed { i, _ -> i % step == 0 }.map { JsonPrimitive(r(it.jsonPrimitive.double)) }))
            }
            corners?.let { put("corners", it) }
            // the engine's ideal line, metres left of the centre: the engine resamples the map evenly, so its points are matched
            // to the map's by share of the lap (both start at the finish line), then thinned like the centre line
            (ideal as? JsonArray)?.takeIf { it.size > 10 }?.map { it.jsonPrimitive.double }?.let { o ->
                val at = { i: Int ->
                    val x = i.toDouble() * o.size / c.size
                    val a = x.toInt() % o.size
                    o[a] + (o[(a + 1) % o.size] - o[a]) * (x - x.toInt())
                }
                put("ideal", JsonArray(c.indices.filter { it % step == 0 }.map { JsonPrimitive(r(at(it))) }))
            }
        }
    }

    /** [riders]: (id, name, kart, engine report). */
    fun build(title: String, map: JsonObject, weather: JsonElement?, riders: List<Rider>): JsonObject {
        val starts = riders.map { start(it.report) }
        val zero = starts.filterNotNull().minOrNull()
        val racers =
            riders.mapIndexed { i, rd ->
                val tr = rd.report["trace"]!!.jsonObject
                val shift = if (zero != null && starts[i] != null) starts[i]!! - zero else 0.0
                val t = tr["t"]!!.jsonArray.map { JsonPrimitive(r(it.jsonPrimitive.double + shift)) }
                buildJsonObject {
                    put("id", rd.id)
                    put("name", rd.name)
                    put("kart", rd.kart)
                    put("color", COLORS[i % COLORS.size])
                    put(
                        "trace",
                        buildJsonObject {
                            put("t", JsonArray(t))
                            put("x", arr(tr["x"]))
                            put("y", arr(tr["y"]))
                            put("speed", arr(tr["speed"]))
                            put("course", arr(tr["course"], 3))
                            put("distance", arr(tr["distance"], 1))
                            put("steer", arr(tr["steer_est"], 3))
                            put("throttle", arr(tr["throttle_est"]))
                            put("brake", arr(tr["brake_est"]))
                            put("glat", arr(tr["side_accel"]))
                            put("glong", arr(tr["forward_accel"]))
                            put("sd", arr(tr["position_sd"]))
                        },
                    )
                    put(
                        "laps",
                        JsonArray(
                            (rd.report["laps"] as? JsonArray).orEmpty().map { l ->
                                buildJsonObject {
                                    l.jsonObject.forEach { (k, v) ->
                                        put(k, if (k == "start") JsonPrimitive(r(v.jsonPrimitive.double + shift)) else v)
                                    }
                                }
                            }
                        ),
                    )
                    put(
                        "calls",
                        JsonArray(
                            (rd.report["calls"] as? JsonArray).orEmpty().map { c ->
                                buildJsonObject {
                                    put("t", r(c.jsonObject["t"]!!.jsonPrimitive.double + shift))
                                    put("text", c.jsonObject["text"]!!)
                                }
                            }
                        ),
                    )
                    put("tips", rd.report["tips"] ?: JsonArray(emptyList()))
                    put(
                        "kerbs",
                        JsonArray(
                            (rd.report["kerbs"] as? JsonArray).orEmpty().map { k ->
                                buildJsonObject {
                                    k.jsonObject.forEach { (key, v) -> put(key, if (key == "t") JsonPrimitive(r(v.jsonPrimitive.double + shift)) else v) }
                                }
                            }
                        ),
                    )
                }
            }
        val first = riders.firstOrNull()?.report
        return buildJsonObject {
            put("version", 2)
            put("title", title)
            put("t0", zero?.let { JsonPrimitive(it) } ?: JsonNull)
            put("track", track(map, first?.get("corners"), (first?.get("ideal") as? JsonObject)?.get("offset")))
            put("weather", weather ?: JsonNull)
            put("racers", JsonArray(racers))
        }
    }

    data class Rider(val id: String, val name: String, val kart: String, val report: JsonObject)

    /** Where the sun is: elevation and azimuth in degrees (azimuth clockwise from north). NOAA's short formula, good to about a degree. */
    fun sun(lat: Double, lon: Double, unixSeconds: Double): Pair<Double, Double> {
        val d = unixSeconds / 86400.0 + 2440587.5 - 2451545.0
        val g = Math.toRadians((357.529 + 0.98560028 * d) % 360)
        val q = (280.459 + 0.98564736 * d) % 360
        val l = Math.toRadians(q + 1.915 * sin(g) + 0.020 * sin(2 * g))
        val e = Math.toRadians(23.439 - 0.00000036 * d)
        val ra = atan2(cos(e) * sin(l), cos(l))
        val dec = asin(sin(e) * sin(l))
        val gmst = (18.697374558 + 24.06570982441908 * d) % 24
        val ha = Math.toRadians(gmst * 15 + lon) - ra
        val la = Math.toRadians(lat)
        val el = asin(sin(la) * sin(dec) + cos(la) * cos(dec) * cos(ha))
        val az = atan2(-sin(ha), tan(dec) * cos(la) - sin(la) * cos(ha))
        return Math.toDegrees(el) to (Math.toDegrees(az) + 360) % 360
    }
}
