package axiom

import kotlinx.serialization.json.*

/** The small parts of the engine's corner, kerb and ideal-line results that go in a session's summary (the full report stays on disk). */
object Insight {
    private fun d(e: JsonElement?) = (e as? JsonPrimitive)?.doubleOrNull

    private fun r2(x: Double) = Math.round(x * 100) / 100.0

    /** Target lap, what the line is worth, and the corners where most of it is (largest first). */
    fun ideal(report: JsonObject): JsonElement {
        val i = report["ideal"] as? JsonObject ?: return JsonNull
        return buildJsonObject {
            listOf("best_lap", "best_time", "ideal_time", "gain").forEach { k -> i[k]?.let { put(k, it) } }
            put(
                "corners",
                JsonArray(
                    (i["corners"] as? JsonArray)
                        .orEmpty()
                        .map { it.jsonObject }
                        .filter { (d(it["gain"]) ?: 0.0) >= 0.05 }
                        .sortedByDescending { d(it["gain"]) }
                        .take(5)
                        .map { c ->
                            buildJsonObject {
                                put("corner", c["corner"]!!)
                                put("gain", r2(d(c["gain"])!!))
                                d(c["min_kmh"])?.let { put("min_kmh", r2(it)) }
                                d(c["ideal_min_kmh"])?.let { put("ideal_min_kmh", r2(it)) }
                            }
                        }
                ),
            )
        }
    }

    /** Kerb strikes per corner: how many, and how many on the inside (apex) kerb. */
    fun kerbs(report: JsonObject): JsonElement {
        val ks = (report["kerbs"] as? JsonArray).orEmpty().map { it.jsonObject }
        return JsonArray(
            ks.filter { it["corner"] is JsonPrimitive && it["corner"] !is JsonNull }
                .groupBy { it["corner"]!!.jsonPrimitive.int }
                .toSortedMap()
                .map { (c, list) ->
                    buildJsonObject {
                        put("corner", c)
                        put("hits", list.size)
                        put("inside", list.count { (it["inside"] as? JsonPrimitive)?.booleanOrNull == true })
                    }
                }
        )
    }

    /** How each corner went on the best lap: entry, slowest and exit speed, braking point, peak grip. */
    fun bestCorners(report: JsonObject): JsonElement {
        val best = (report["laps"] as? JsonArray).orEmpty().map { it.jsonObject }.firstOrNull { (it["best"] as? JsonPrimitive)?.booleanOrNull == true }
            ?: return JsonArray(emptyList())
        val n = best["number"]
        return JsonArray(
            (report["corner_drives"] as? JsonArray).orEmpty().map { it.jsonObject }.filter { it["lap"] == n }.map { c ->
                buildJsonObject {
                    put("corner", c["corner"]!!)
                    listOf("entry_kmh", "min_kmh", "exit_kmh", "brake_at", "brake_peak_g", "lateral_peak_g", "throttle_at", "coast_s").forEach { k ->
                        put(k, d(c[k])?.let { JsonPrimitive(r2(it)) } ?: JsonNull)
                    }
                }
            }
        )
    }
}
