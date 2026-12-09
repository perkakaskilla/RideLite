package id.ridelite

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.io.FileInputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Configuration.getInstance().apply {
            load(applicationContext, getSharedPreferences("osm", MODE_PRIVATE))
            userAgentValue = packageName
            osmdroidBasePath = File(filesDir, "osm")
            osmdroidTileCache = File(filesDir, "osm/tiles")
        }
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { RideApp() } }
    }
}

private fun perms(): Array<String> {
    val l = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= 31) { l += Manifest.permission.BLUETOOTH_SCAN; l += Manifest.permission.BLUETOOTH_CONNECT }
    if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
    return l.toTypedArray()
}

private fun f1(d: Double) = String.format("%.1f", d)
private fun fmtTime(s: Long) = String.format("%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)

@Composable
fun RideApp() {
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            RideEngine.init(ctx)
            ContextCompat.startForegroundService(ctx, Intent(ctx, RideService::class.java))
        }
    }
    LaunchedEffect(Unit) { launcher.launch(perms()) }

    val s by RideEngine.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Data", "Peta", "Sensor", "Riwayat")

    Scaffold(bottomBar = {
        Column {
            Controls(s)
            NavigationBar {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i },
                        icon = { Text(listOf("📊", "🗺", "📡", "🕘")[i]) }, label = { Text(t) })
                }
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) { 0 -> DataScreen(s); 1 -> MapScreen(s); 2 -> SensorScreen(s); else -> HistoryScreen(s) }
        }
    }
}

@Composable
fun Controls(s: Snapshot) {
    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!s.recording) {
            Button({ RideEngine.startRide() }, Modifier.weight(1f)) { Text("MULAI") }
            s.lastFile?.let { Text("Tersimpan: $it", fontSize = 11.sp, modifier = Modifier.weight(1f).align(Alignment.CenterVertically)) }
        } else {
            Button({ RideEngine.togglePause() }, Modifier.weight(1f)) { Text(if (s.paused) "LANJUT" else "JEDA") }
            Button({ RideEngine.stopRide() }, Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("SELESAI") }
        }
    }
}

@Composable
fun Metric(label: String, value: String, modifier: Modifier = Modifier, size: Int = 36) {
    Column(modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = size.sp)
    }
}

@Composable
fun DataScreen(s: Snapshot) {
    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.SpaceEvenly) {
        Row(Modifier.fillMaxWidth()) {
            Metric("KECEPATAN km/j", f1(s.speedKmh), Modifier.weight(1f), 64)
            Metric("JARAK km", String.format("%.2f", s.distanceKm), Modifier.weight(1f), 64)
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("WAKTU", fmtTime(s.elapsedSec), Modifier.weight(1f))
            Metric("RATA-RATA km/j", f1(s.avgKmh), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("DETAK bpm", s.hr?.toString() ?: "--", Modifier.weight(1f))
            Metric("KADENS rpm", s.cadence?.toString() ?: "--", Modifier.weight(1f))
            Metric("POWER W", s.power?.toString() ?: "--", Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth()) {
            Metric("TANJAKAN m", s.ascentM.toInt().toString(), Modifier.weight(1f), 28)
            Metric("KETINGGIAN m", s.altitude.toInt().toString(), Modifier.weight(1f), 28)
            Metric("MAKS km/j", f1(s.maxKmh), Modifier.weight(1f), 28)
        }
        NavLine(s, Modifier.align(Alignment.CenterHorizontally))
        val g = if (s.satsUsed == 0) "Mencari satelit..." else
            "GNSS: ${s.satsUsed} sat dipakai (" + s.sats.entries.joinToString(" · ") { "${it.key} ${it.value}" } +
                ") ±${s.accuracy.toInt()} m"
        Text(g, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

private fun offlineFiles(c: Context): List<File> =
    c.getExternalFilesDir("maps")?.listFiles()
        ?.filter { it.extension.lowercase() in setOf("mbtiles", "sqlite", "zip", "gemf") } ?: emptyList()

@Composable
fun MapScreen(s: Snapshot) {
    val ctx = LocalContext.current
    val offline = remember { offlineFiles(ctx) }
    var follow by remember { mutableStateOf(true) }
    val routePts = remember(s.routeKm) {
        RideEngine.route?.let { r -> r.lat.indices.map { GeoPoint(r.lat[it], r.lon[it]) } } ?: emptyList()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ok = ctx.contentResolver.openInputStream(uri)?.let { RideEngine.importRoute(it) } ?: false
            if (!ok) android.widget.Toast.makeText(ctx, "File GPX tidak valid", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
            MapView(c).apply {
                setMultiTouchControls(true)
                controller.setZoom(16.0)
                if (offline.isNotEmpty()) {
                    setTileProvider(OfflineTileProvider(SimpleRegisterReceiver(c), offline.toTypedArray()))
                    setTileSource(XYTileSource("mbtiles", 0, 18, 256, ".png", arrayOf("")))
                    setUseDataConnection(false)
                } else setTileSource(TileSourceFactory.MAPNIK)
                overlays.add(Polyline().apply { outlinePaint.color = 0xFFFF9800.toInt(); outlinePaint.strokeWidth = 14f })  // rute
                overlays.add(Polyline().apply { outlinePaint.color = 0xFF2196F3.toInt(); outlinePaint.strokeWidth = 10f })  // jejak
                overlays.add(Marker(this).apply { setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER) })
            }
        }, update = { m ->
            val rl = m.overlays[0] as Polyline
            if (rl.actualPoints.size != routePts.size) rl.setPoints(routePts)
            val line = m.overlays[1] as Polyline
            line.setPoints(synchronized(RideEngine.points) { RideEngine.points.map { GeoPoint(it.lat, it.lon) } })
            val la = s.lat; val lo = s.lon
            if (la != null && lo != null) {
                val p = GeoPoint(la, lo)
                (m.overlays[2] as Marker).position = p
                if (follow) m.controller.animateTo(p)
            }
            m.invalidate()
        })
        Row(Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button({ picker.launch(arrayOf("*/*")) }) { Text("Impor rute") }
            if (s.routeKm > 0) Button({ RideEngine.clearRoute() }) { Text("Hapus rute") }
        }
        Button({ follow = !follow }, Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            Text(if (follow) "Ikuti: ON" else "Ikuti: OFF")
        }
        if (s.routeKm > 0) NavLine(s, Modifier.align(Alignment.TopCenter).padding(top = 56.dp).background(Color.Black.copy(alpha = 0.65f)).padding(6.dp))
        if (offline.isEmpty()) Text(
            "Peta offline belum ada. Taruh file .mbtiles di:\n${ctx.getExternalFilesDir("maps")}\n(sementara memakai peta online)",
            fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomStart).padding(8.dp))
    }
}

@Composable
fun SensorScreen(s: Snapshot) {
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Button({ RideEngine.ble.scan() }) { Text("Cari sensor (10 dtk)") }
        Spacer(Modifier.height(8.dp))
        LazyColumn {
            items(s.sensors) { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name, fontSize = 16.sp)
                        Text("${d.type} · ${d.rssi} dBm", fontSize = 12.sp)
                    }
                    Button({ if (d.connected) RideEngine.ble.disconnect(d.address) else RideEngine.ble.connect(d.address) }) {
                        Text(if (d.connected) "Putus" else "Hubungkan")
                    }
                }
            }
        }
    }
}

@Composable
fun NavLine(s: Snapshot, modifier: Modifier = Modifier) {
    if (s.routeKm <= 0) return
    val rem = s.routeRemainKm
    val off = s.offRouteM
    val lost = off != null && off > 50
    val t = if (rem == null) "Rute ${f1(s.routeKm)} km dimuat - menunggu GPS"
            else "Sisa rute ${f1(rem)} km" + (if (lost) " · KELUAR JALUR ${off!!.toInt()} m" else " · di jalur")
    Text(t, fontSize = 14.sp, modifier = modifier,
        color = if (lost) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
}

@Composable
fun HistoryScreen(s: Snapshot) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val files = remember(s.lastFile, tick) {
        ctx.getExternalFilesDir("rides")?.listFiles()?.filter { it.extension == "gpx" }?.sortedByDescending { it.name } ?: emptyList()
    }
    val sums = remember(files) { files.associateWith { GpxReader.summary(it) } }
    if (files.isEmpty()) {
        Text("Belum ada aktivitas. Tekan MULAI untuk merekam.", Modifier.padding(16.dp)); return
    }
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        items(files) { f ->
            val m = sums[f]
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Text(f.nameWithoutExtension.removePrefix("ride_"), fontSize = 16.sp)
                if (m != null) Text("${String.format("%.2f", m.km)} km · ${fmtTime(m.sec)} · ${f1(m.avgKmh)} km/j", fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton({
                        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                        val i = Intent(Intent.ACTION_SEND).apply {
                            type = "application/gpx+xml"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        ctx.startActivity(Intent.createChooser(i, "Bagikan GPX"))
                    }) { Text("Bagikan") }
                    TextButton({ RideEngine.importRoute(FileInputStream(f)) }) { Text("Jadikan rute") }
                    TextButton({ f.delete(); tick++ }) { Text("Hapus") }
                }
            }
            HorizontalDivider()
        }
    }
}
