package app.tracklap

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import kotlin.concurrent.thread

/** NMEA sentences from a GPS receiver: RMC gives time, speed and direction; GGA gives the fix quality. */
object Nmea {
    data class Fix(
        val lat: Double,
        val lon: Double,
        val speed: Double?,
        val bearing: Double?,
        val utcMillisOfDay: Long,
        val hdop: Double? = null,
        val alt: Double? = null,
    )

    private fun ok(line: String): Boolean {
        val star = line.lastIndexOf('*')
        if (!line.startsWith("$") || star < 0 || star + 3 > line.length) return false
        val sum = line.substring(1, star).fold(0) { a, c -> a xor c.code }
        return line.substring(star + 1, star + 3).toIntOrNull(16) == sum
    }

    private fun deg(v: String, hemi: String): Double? {
        if (v.length < 4) return null
        val dot = v.indexOf('.').let { if (it < 0) v.length else it }
        val d = v.substring(0, dot - 2).toDoubleOrNull() ?: return null
        val m = v.substring(dot - 2).toDoubleOrNull() ?: return null
        return (d + m / 60) * if (hemi == "S" || hemi == "W") -1 else 1
    }

    private fun time(v: String): Long? {
        if (v.length < 6) return null
        val h = v.substring(0, 2).toIntOrNull() ?: return null
        val m = v.substring(2, 4).toIntOrNull() ?: return null
        val s = v.substring(4).toDoubleOrNull() ?: return null
        return ((h * 3600 + m * 60) * 1000 + s * 1000).toLong()
    }

    /** A position from RMC (any talker: GP, GN, GL…), or null for other sentences, bad checksums and no-fix reports. */
    fun rmc(line: String): Fix? {
        if (!ok(line)) return null
        val f = line.substringBefore('*').split(',')
        if (f.size < 9 || !f[0].endsWith("RMC") || f[2] != "A") return null
        return Fix(
            deg(f[3], f[4]) ?: return null,
            deg(f[5], f[6]) ?: return null,
            f[7].toDoubleOrNull()?.times(0.514444),
            f[8].toDoubleOrNull(),
            time(f[1]) ?: return null,
        )
    }

    /** HDOP and height from GGA, keyed by its time, to go with the RMC of the same moment. */
    fun gga(line: String): Triple<Long, Double, Double?>? {
        if (!ok(line)) return null
        val f = line.substringBefore('*').split(',')
        if (f.size < 10 || !f[0].endsWith("GGA") || (f[6].toIntOrNull() ?: 0) == 0) return null
        return Triple(time(f[1]) ?: return null, f[8].toDoubleOrNull() ?: return null, f[9].toDoubleOrNull())
    }
}

/**
 * A 10–25 Hz GPS receiver over Bluetooth (serial profile, NMEA), chosen in Settings. Its fixes go into the recording in place of the
 * phone's own GPS: the best accuracy upgrade there is. Receivers that only speak their own Bluetooth LE protocol need their maker's app to
 * share NMEA, or a driver of their own here.
 */
class ExternalGps(private val c: Context, private val onFix: (Location) -> Unit, private val onProblem: (String?) -> Unit) {
    companion object {
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        private fun prefs(c: Context) = c.getSharedPreferences("app", Context.MODE_PRIVATE)

        fun chosen(c: Context): String? = prefs(c).getString("gps_device", null)

        fun choose(c: Context, address: String?) = prefs(c).edit().putString("gps_device", address).apply()

        /** Paired devices that may be GPS receivers: (name, address). Empty without Bluetooth permission. */
        @SuppressLint("MissingPermission")
        fun paired(c: Context): List<Pair<String, String>> =
            runCatching {
                    c.getSystemService(BluetoothManager::class.java)
                        .adapter
                        ?.bondedDevices
                        ?.map { (it.name ?: it.address) to it.address }
                        ?.sortedBy { it.first } ?: emptyList()
                }
                .getOrElse { emptyList() }
    }

    @Volatile private var running = false
    private var socket: BluetoothSocket? = null
    @Volatile
    var lastFix = 0L
        private set

    @SuppressLint("MissingPermission")
    fun start() {
        val address = chosen(c) ?: return
        running = true
        thread(name = "external-gps", isDaemon = true) {
            while (running) {
                runCatching {
                        val dev = c.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address)
                        socket = dev.createRfcommSocketToServiceRecord(SPP).also { it.connect() }
                        onProblem(null)
                        val quality = HashMap<Long, Pair<Double, Double?>>()
                        socket!!.inputStream.bufferedReader().lineSequence().forEach { line ->
                            if (!running) return@forEach
                            Nmea.gga(line)?.let { (t, h, a) ->
                                quality[t] = h to a
                                if (quality.size > 50) quality.keys.min().let(quality::remove)
                            }
                            Nmea.rmc(line)?.let { f ->
                                val q = quality[f.utcMillisOfDay]
                                onFix(
                                    Location("external").apply {
                                        latitude = f.lat
                                        longitude = f.lon
                                        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                                        time = System.currentTimeMillis()
                                        f.speed?.let { speed = it.toFloat() }
                                        f.bearing?.let { bearing = it.toFloat() }
                                        accuracy = ((q?.first ?: 1.0) * 2.5).toFloat().coerceIn(.5f, 50f)
                                        q?.second?.let { altitude = it }
                                    }
                                )
                                lastFix = SystemClock.elapsedRealtimeNanos()
                            }
                        }
                    }
                    .onFailure {
                        if (running) {
                            Log.w("ExternalGps", "${it.message}")
                            onProblem("The GPS receiver is not connected. Using the phone's GPS.")
                            SystemClock.sleep(3000)
                        }
                    }
                runCatching { socket?.close() }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
    }

    /** True while the receiver is delivering: the phone's own fixes are then left out. */
    fun active() = SystemClock.elapsedRealtimeNanos() - lastFix < 2_000_000_000L
}
