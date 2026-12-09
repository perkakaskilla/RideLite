package id.ridelite

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** GPX 1.1 + ekstensi Garmin (hr, cad) dan power; bisa diunggah ke Strava / Garmin Connect. */
object GpxWriter {
    fun write(f: File, pts: List<TrackPt>) {
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
        f.parentFile?.mkdirs()
        f.bufferedWriter().use { w ->
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            w.write("<gpx version=\"1.1\" creator=\"RideLite\" xmlns=\"http://www.topografix.com/GPX/1/1\" " +
                "xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v1\">\n")
            w.write("<trk><name>${f.nameWithoutExtension}</name><type>cycling</type><trkseg>\n")
            for (p in pts) {
                w.write("<trkpt lat=\"${p.lat}\" lon=\"${p.lon}\"><ele>${String.format(Locale.US, "%.1f", p.ele)}</ele>")
                w.write("<time>${iso.format(Date(p.t))}</time>")
                if (p.hr != null || p.cad != null || p.pw != null) {
                    w.write("<extensions>")
                    if (p.pw != null) w.write("<power>${p.pw}</power>")
                    if (p.hr != null || p.cad != null) {
                        w.write("<gpxtpx:TrackPointExtension>")
                        if (p.hr != null) w.write("<gpxtpx:hr>${p.hr}</gpxtpx:hr>")
                        if (p.cad != null) w.write("<gpxtpx:cad>${p.cad}</gpxtpx:cad>")
                        w.write("</gpxtpx:TrackPointExtension>")
                    }
                    w.write("</extensions>")
                }
                w.write("</trkpt>\n")
            }
            w.write("</trkseg></trk></gpx>\n")
        }
    }
}

fun haversineM(a1: Double, o1: Double, a2: Double, o2: Double): Double {
    val dA = Math.toRadians(a2 - a1); val dO = Math.toRadians(o2 - o1)
    val s1 = Math.sin(dA / 2); val s2 = Math.sin(dO / 2)
    val h = s1 * s1 + Math.cos(Math.toRadians(a1)) * Math.cos(Math.toRadians(a2)) * s2 * s2
    return 2 * 6371000.0 * Math.asin(Math.sqrt(h))
}

object GpxReader {
    class P(val lat: Double, val lon: Double, val t: Long?)
    class Summary(val km: Double, val sec: Long, val avgKmh: Double)

    /** Membaca titik <trkpt> dan <rtept> dari file GPX. */
    fun read(input: java.io.InputStream): List<P> {
        val x = android.util.Xml.newPullParser()
        x.setInput(input, null)
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val out = ArrayList<P>()
        var lat = 0.0; var lon = 0.0; var t: Long? = null; var inPt = false
        var ev = x.eventType
        while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (ev == org.xmlpull.v1.XmlPullParser.START_TAG) {
                when (x.name) {
                    "trkpt", "rtept" -> {
                        lat = x.getAttributeValue(null, "lat").toDouble()
                        lon = x.getAttributeValue(null, "lon").toDouble()
                        t = null; inPt = true
                    }
                    "time" -> if (inPt) t = runCatching { iso.parse(x.nextText().take(19))!!.time }.getOrNull()
                }
            } else if (ev == org.xmlpull.v1.XmlPullParser.END_TAG && (x.name == "trkpt" || x.name == "rtept")) {
                out.add(P(lat, lon, t)); inPt = false
            }
            ev = x.next()
        }
        return out
    }

    fun summary(f: File): Summary = try {
        val p = f.inputStream().use { read(it) }
        var m = 0.0
        for (i in 1 until p.size) m += haversineM(p[i - 1].lat, p[i - 1].lon, p[i].lat, p[i].lon)
        val a = p.firstOrNull()?.t; val b = p.lastOrNull()?.t
        val sec = if (a != null && b != null) (b - a) / 1000 else 0L
        Summary(m / 1000, sec, if (sec > 0) m / 1000 / (sec / 3600.0) else 0.0)
    } catch (e: Exception) { Summary(0.0, 0, 0.0) }
}
