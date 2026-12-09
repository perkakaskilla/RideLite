package id.ridelite

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private fun uuid16(s: Int): UUID = UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", s))

private class Csc { var wRev = -1L; var wT = -1; var cRev = -1; var cT = -1 }

/** Banyak sensor BLE sekaligus: detak jantung, speed/cadence (CSC), power meter. */
@SuppressLint("MissingPermission")
class BleSensors(private val ctx: Context) {
    companion object {
        val HR_S = uuid16(0x180D); val HR_C = uuid16(0x2A37)
        val CSC_S = uuid16(0x1816); val CSC_C = uuid16(0x2A5B)
        val PWR_S = uuid16(0x1818); val PWR_C = uuid16(0x2A63)
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    /** Keliling roda dalam meter (700x25c ≈ 2.105). Ubah sesuai ban Anda. */
    var wheelCircM = 2.105

    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private val handler = Handler(Looper.getMainLooper())
    private val found = linkedMapOf<String, SensorInfo>()
    private val gatts = ConcurrentHashMap<String, BluetoothGatt>()
    private val live = ConcurrentHashMap.newKeySet<String>()
    private val wanted = ConcurrentHashMap.newKeySet<String>()
    private val queues = ConcurrentHashMap<String, ArrayDeque<BluetoothGattCharacteristic>>()
    private val csc = ConcurrentHashMap<String, Csc>()

    @Synchronized private fun publish() {
        RideEngine.state.update { s -> s.copy(sensors = found.values.map { it.copy(connected = it.address in live) }) }
    }

    fun scan() = runCatching {
        val sc = adapter?.bluetoothLeScanner ?: return@runCatching
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                val u = r.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()
                val t = buildList {
                    if (HR_S in u) add("Detak jantung")
                    if (CSC_S in u) add("Speed/Cadence")
                    if (PWR_S in u) add("Power")
                }.joinToString(" + ")
                val a = r.device.address
                synchronized(this@BleSensors) {
                    found[a] = SensorInfo(r.device.name ?: a, a, t, r.rssi, a in live)
                }
                publish()
            }
        }
        val filters = listOf(HR_S, CSC_S, PWR_S).map { ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build() }
        sc.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        handler.postDelayed({ runCatching { sc.stopScan(cb) } }, 10_000)
    }

    fun connect(addr: String) = runCatching {
        val dev = adapter?.getRemoteDevice(addr) ?: return@runCatching
        wanted.add(addr)
        gatts[addr] = dev.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect(addr: String) {
        wanted.remove(addr)
        gatts[addr]?.disconnect()
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val a = g.device.address
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                live.add(a); publish(); g.discoverServices()
            } else {
                live.remove(a); publish()
                if (a in wanted) g.connect()            // sambung ulang otomatis
                else { g.close(); gatts.remove(a) }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val q = ArrayDeque<BluetoothGattCharacteristic>()
            for ((s, c) in listOf(HR_S to HR_C, CSC_S to CSC_C, PWR_S to PWR_C))
                g.getService(s)?.getCharacteristic(c)?.let { q.add(it) }
            queues[g.device.address] = q
            next(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = next(g)

        @Deprecated("dipakai di semua versi Android")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            val d = ch.value ?: return
            when (ch.uuid) {
                HR_C -> parseHr(d)
                CSC_C -> parseCsc(g.device.address, d)
                PWR_C -> parsePower(d)
            }
        }
    }

    private fun next(g: BluetoothGatt) {
        val ch = queues[g.device.address]?.removeFirstOrNull() ?: return
        g.setCharacteristicNotification(ch, true)
        val d = ch.getDescriptor(CCCD) ?: return next(g)
        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        g.writeDescriptor(d)
    }

    private fun u16(d: ByteArray, o: Int) = (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(d: ByteArray, o: Int) = u16(d, o).toLong() or (u16(d, o + 2).toLong() shl 16)

    private fun parseHr(d: ByteArray) {
        val v = if ((d[0].toInt() and 1) == 0) d[1].toInt() and 0xFF else u16(d, 1)
        RideEngine.onHr(v)
    }

    private fun parsePower(d: ByteArray) {
        if (d.size < 4) return
        RideEngine.onPower((d[3].toInt() shl 8) or (d[2].toInt() and 0xFF))   // sint16 watt
    }

    private fun parseCsc(addr: String, d: ByteArray) {
        val st = csc.getOrPut(addr) { Csc() }
        val f = d[0].toInt()
        var i = 1
        if ((f and 1) != 0) {                       // data roda
            val rev = u32(d, i); val t = u16(d, i + 4); i += 6
            if (st.wRev >= 0 && t != st.wT) {
                val dr = (rev - st.wRev) and 0xFFFFFFFFL
                val dt = ((t - st.wT) and 0xFFFF) / 1024.0
                if (dt > 0 && dr < 100) RideEngine.onSensorSpeed(dr * wheelCircM / dt * 3.6)
            }
            st.wRev = rev; st.wT = t
        }
        if ((f and 2) != 0) {                       // data crank
            val rev = u16(d, i); val t = u16(d, i + 2)
            if (st.cRev >= 0 && t != st.cT) {
                val dr = (rev - st.cRev) and 0xFFFF
                val dt = ((t - st.cT) and 0xFFFF) / 1024.0
                if (dt > 0) RideEngine.onCad((dr / dt * 60).toInt())
            }
            st.cRev = rev; st.cT = t
        }
    }
}
