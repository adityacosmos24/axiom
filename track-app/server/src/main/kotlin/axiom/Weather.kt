package axiom

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.*

/**
 * The weather at the track when a session ran, from Open-Meteo (free, no key), for the 3D replay's sky, light, wet road and wind. Only the
 * track's position and the hour are sent. If it cannot be reached, the replay shows a clear day.
 */
class Weather(private val base: String = "https://api.open-meteo.com/v1/forecast") {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    fun at(lat: Double, lon: Double, time: Instant): JsonObject {
        val hour = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:00").withZone(ZoneOffset.UTC).format(time)
        val (el, az) = Replay.sun(lat, lon, time.epochSecond.toDouble())
        val sun = buildJsonObject {
            put("elevation", Math.round(el * 10) / 10.0)
            put("azimuth", Math.round(az * 10) / 10.0)
        }
        val got =
            runCatching {
                    val day = hour.take(10)
                    val url =
                        "$base?latitude=%.4f&longitude=%.4f&hourly=temperature_2m,cloud_cover,precipitation,wind_speed_10m,wind_direction_10m,weather_code&timezone=UTC&start_date=$day&end_date=$day&wind_speed_unit=ms"
                            .format(lat, lon)
                    val res =
                        http.send(
                            HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(8)).GET().build(),
                            HttpResponse.BodyHandlers.ofString(),
                        )
                    check(res.statusCode() == 200) { "weather ${res.statusCode()}" }
                    val h = Json.parseToJsonElement(res.body()).jsonObject["hourly"]!!.jsonObject
                    val i = h["time"]!!.jsonArray.indexOfFirst { it.jsonPrimitive.content == hour }.coerceAtLeast(0)
                    fun v(k: String) = h[k]!!.jsonArray[i].jsonPrimitive.doubleOrNull ?: 0.0
                    buildJsonObject {
                        put("source", "open-meteo")
                        put("temp_c", v("temperature_2m"))
                        put("cloud", v("cloud_cover") / 100)
                        put("rain_mm", v("precipitation"))
                        put("wind_ms", v("wind_speed_10m"))
                        put("wind_dir", v("wind_direction_10m"))
                        put("condition", condition(v("weather_code").toInt()))
                    }
                }
                .getOrNull()
        return buildJsonObject {
            (got ?: clear()).forEach { (k, x) -> put(k, x) }
            put("time", time.toString())
            put("sun", sun)
        }
    }

    companion object {
        fun clear() = buildJsonObject {
            put("source", "default")
            put("temp_c", 28.0)
            put("cloud", 0.15)
            put("rain_mm", 0.0)
            put("wind_ms", 2.0)
            put("wind_dir", 240.0)
            put("condition", "clear")
        }

        /** WMO weather codes, in plain words. */
        fun condition(code: Int) =
            when (code) {
                0 -> "clear"
                1,
                2 -> "partly cloudy"
                3 -> "overcast"
                45,
                48 -> "fog"
                in 51..57 -> "drizzle"
                in 61..67,
                in 80..82 -> "rain"
                in 71..77,
                85,
                86 -> "snow"
                in 95..99 -> "thunderstorm"
                else -> "clear"
            }
    }
}
