package id.ridelite

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

data class TrackPt(val lat: Double, val lon: Double, val ele: Double, val t: Long,
                   val hr: Int?, val cad: Int?, val pw: Int?)

data class SensorInfo(val name: String, val address: String, val type: String,
                      val rssi: Int, val connected: Boolean)

data class Snapshot(
    val recording: Boolean = false, val paused: Boolean = false,
    val lat: Double? = null, val lon: Double? = null, val accuracy: Float = 0f,
    val altitude: Double = 0.0, val speedKmh: Double = 0.0, val maxKmh: Double = 0.0,
    val avgKmh: Double = 0.0, val distanceKm: Double = 0.0, val ascentM: Double = 0.0,
    val elapsedSec: Long = 0, val movingSec: Long = 0,
    val hr: Int? = null, val cadence: Int? = null, val power: Int? = null,
    val sats: Map<String, Int> = emptyMap(), val satsUsed: Int = 0,
    val sensors: List<SensorInfo> = emptyList(), val lastFile: String? = null,
    val routeKm: Double = 0.0, val routeRemainKm: Double? = null, val offRouteM: Double? = null
)

private class Loc(val cb: (Location) -> Unit) : LocationListener {
    override fun onLocationChanged(l: Location) = cb(l)
    override fun onProviderEnabled(p: String) {}
    override fun onProviderDisabled(p: String) {}
    @Deprecated("old API") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
}

/** Satu-satunya pusat data: GNSS multi-konstelasi, sensor BLE, perekaman. */
@SuppressLint("MissingPermission")
object RideEngine {
    val state = MutableStateFlow(Snapshot())
    val points: MutableList<TrackPt> = Collections.synchronizedList(mutableListOf())
    lateinit var ble: BleSensors
    private lateinit var app: Context
    private lateinit var lm: LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var lastLoc: Location? = null
    private var lastLocAt = 0L
    private var lastGpsAt = 0L
    private var emaAlt: Double? = null
    private var file: File? = null
    private var lastSaveAt = 0L

    private var hr: Int? = null; private var hrAt = 0L
    private var cad: Int? = null; private var cadAt = 0L
    private var pw: Int? = null; private var pwAt = 0L
    private var sSpd = 0.0; private var sSpdAt = 0L

    private fun now() = System.currentTimeMillis()
    private fun fresh(v: Int?, at: Long) = if (now() - at < 5000) v else null

    // ---- rute & navigasi ----
    class Route(val lat: DoubleArray, val lon: DoubleArray, val cum: DoubleArray)
    @Volatile var route: Route? = null

    fun loadRoute(f: File) {
        val pts = f.inputStream().use { GpxReader.read(it) }
        require(pts.size >= 2)
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size)
            cum[i] = cum[i - 1] + haversineM(pts[i - 1].lat, pts[i - 1].lon, pts[i].lat, pts[i].lon)
        route = Route(DoubleArray(pts.size) { pts[it].lat }, DoubleArray(pts.size) { pts[it].lon }, cum)
        state.update { it.copy(routeKm = cum.last() / 1000.0, routeRemainKm = null, offRouteM = null) }
    }

    fun importRoute(input: InputStream): Boolean = try {
        val dst = File(app.filesDir, "route.gpx")
        input.use { i -> dst.outputStream().use { o -> i.copyTo(o) } }
        loadRoute(dst); true
    } catch (e: Exception) { false }

    fun clearRoute() {
        route = null
        File(app.filesDir, "route.gpx").delete()
        state.update { it.copy(routeKm = 0.0, routeRemainKm = null, offRouteM = null) }
    }

    /** (sisa jarak km, jarak ke jalur m) berdasarkan titik rute terdekat. */
    private fun routeProgress(la: Double, lo: Double): Pair<Double?, Double?> {
        val r = route ?: return Pair(null, null)
        var best = Double.MAX_VALUE; var bi = 0
        for (i in r.lat.indices) {
            val d = haversineM(la, lo, r.lat[i], r.lon[i])
            if (d < best) { best = d; bi = i }
        }
        return Pair((r.cum.last() - r.cum[bi]) / 1000.0, best)
    }

    // ---- dipanggil BleSensors ----
    fun onHr(v: Int) { hr = v; hrAt = now() }
    fun onCad(v: Int) { cad = v; cadAt = now() }
    fun onPower(v: Int) { pw = v; pwAt = now() }
    fun onSensorSpeed(kmh: Double) { sSpd = kmh; sSpdAt = now() }

    private val locListener = Loc { onLocation(it) }

    private val gnss = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            val m = linkedMapOf<String, Int>()
            var used = 0
            for (i in 0 until s.satelliteCount) {
                if (!s.usedInFix(i)) continue
                used++
                val n = when (s.getConstellationType(i)) {
                    GnssStatus.CONSTELLATION_GPS -> "GPS"
                    GnssStatus.CONSTELLATION_GLONASS -> "GLO"
                    GnssStatus.CONSTELLATION_GALILEO -> "GAL"
                    GnssStatus.CONSTELLATION_BEIDOU -> "BDS"
                    GnssStatus.CONSTELLATION_QZSS -> "QZS"
                    else -> "Lain"
                }
                m[n] = (m[n] ?: 0) + 1
            }
            state.update { it.copy(sats = m, satsUsed = used) }
        }
    }

    fun init(c: Context) {
        if (started) return
        try {
            app = c.applicationContext
            lm = app.getSystemService(LocationManager::class.java)
            ble = BleSensors(app)
            File(app.filesDir, "route.gpx").takeIf { it.exists() }?.let { runCatching { loadRoute(it) } }
            // GPS_PROVIDER sudah multi-GNSS (GPS+GLONASS+Galileo+BeiDou) di HP modern.
            // Receiver GNSS eksternal (Bluetooth) yang dipasang sebagai mock location
            // juga masuk lewat provider ini. NETWORK hanya cadangan saat GPS hilang.
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, locListener)
            if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER))
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000, 0f, locListener)
            lm.registerGnssStatusCallback(gnss, handler)
            started = true
            handler.post(tick)
        } catch (e: SecurityException) { /* izin belum diberikan */ }
    }

    private fun onLocation(loc: Location) {
        val t = now()
        if (loc.provider == LocationManager.GPS_PROVIDER) lastGpsAt = t
        else if (t - lastGpsAt < 10_000) return            // jaringan hanya cadangan
        if (loc.hasAccuracy() && loc.accuracy > 30f) return  // buang fix jelek
        lastLocAt = t
        val prev = lastLoc
        lastLoc = loc

        val gpsKmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        val kmh = if (t - sSpdAt < 4000) sSpd else gpsKmh   // utamakan sensor kecepatan roda
        val moving = kmh > 1.5
        val dKm = if (prev != null && moving) prev.distanceTo(loc) / 1000.0 else 0.0

        var up = 0.0
        if (loc.hasAltitude()) {
            val e = emaAlt
            val n = if (e == null) loc.altitude else e + 0.2 * (loc.altitude - e)
            if (e != null && n > e) up = n - e
            emaAlt = n
        }

        val s0 = state.value
        val rec = s0.recording && !s0.paused
        if (rec) points.add(TrackPt(loc.latitude, loc.longitude, emaAlt ?: 0.0, loc.time,
            fresh(hr, hrAt), fresh(cad, cadAt), fresh(pw, pwAt)))

        val (remain, off) = routeProgress(loc.latitude, loc.longitude)
        state.update { s ->
            s.copy(routeRemainKm = remain, offRouteM = off, lat = loc.latitude, lon = loc.longitude, accuracy = loc.accuracy,
                altitude = emaAlt ?: s.altitude, speedKmh = kmh,
                distanceKm = if (rec) s.distanceKm + dKm else s.distanceKm,
                ascentM = if (rec) s.ascentM + up else s.ascentM,
                maxKmh = if (rec && kmh > s.maxKmh) kmh else s.maxKmh)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = state.value
            val rec = s.recording && !s.paused
            val stale = now() - lastLocAt > 5000
            state.update { c ->
                val mv = if (rec && c.speedKmh > 1.5) c.movingSec + 1 else c.movingSec
                c.copy(
                    elapsedSec = if (rec) c.elapsedSec + 1 else c.elapsedSec,
                    movingSec = mv,
                    avgKmh = if (mv > 0) c.distanceKm / (mv / 3600.0) else 0.0,
                    speedKmh = if (stale) 0.0 else c.speedKmh,
                    hr = fresh(hr, hrAt), cadence = fresh(cad, cadAt), power = fresh(pw, pwAt))
            }
            if (rec && now() - lastSaveAt > 60_000) { save(); lastSaveAt = now() }  // autosave
            handler.postDelayed(this, 1000)
        }
    }

    // ---- kontrol rekaman ----
    fun startRide() {
        points.clear()
        val name = "ride_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".gpx"
        file = File(app.getExternalFilesDir("rides"), name)
        lastSaveAt = now()
        state.update { it.copy(recording = true, paused = false, elapsedSec = 0, movingSec = 0,
            distanceKm = 0.0, ascentM = 0.0, maxKmh = 0.0, avgKmh = 0.0, lastFile = null) }
    }

    fun togglePause() = state.update { it.copy(paused = !it.paused) }

    fun stopRide() {
        save()
        state.update { it.copy(recording = false, paused = false, lastFile = file?.name) }
    }

    private fun save() {
        val f = file ?: return
        GpxWriter.write(f, synchronized(points) { points.toList() })
    }
}
