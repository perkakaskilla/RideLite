# RideLite - komputer sepeda Android (mirip Edge 530)

## Fitur
- Layar data: kecepatan, jarak, waktu, rata-rata, maks, tanjakan, ketinggian
- Peta offline (.mbtiles / .sqlite / .zip / .gemf) + jejak rute + ikuti posisi
- GNSS multi-konstelasi (GPS, GLONASS, Galileo, BeiDou, QZSS) + info satelit
- Banyak sensor BLE sekaligus: detak jantung, speed/cadence (CSC), power meter
- Rekam aktivitas (foreground service, autosave tiap 60 dtk) -> GPX dengan hr/cad/power
  di Android/data/id.ridelite/files/rides/ (bisa diunggah ke Strava / Garmin Connect)

## Tambahan di versi ini
- Impor rute GPX (tab Peta > "Impor rute"): rute tampil oranye, banner menampilkan sisa jarak
  dan peringatan KELUAR JALUR bila > 50 m dari rute (dihitung dari titik rute terdekat).
- Tab Riwayat: daftar aktivitas, ringkasan jarak/waktu/rata-rata, bagikan GPX, jadikan rute, hapus.

## Mendapatkan APK (tanpa Android Studio)
1. Buat repo baru di github.com, unggah seluruh isi folder ini (termasuk folder .github).
2. Buka tab Actions > "Build APK" > Run workflow (atau otomatis saat push ke main).
3. Setelah hijau (~5 menit), unduh artifact "RideLite-APK" > ekstrak > app-debug.apk.
4. Salin ke HP, buka, izinkan "Instal dari sumber tidak dikenal".

## Build
1. Buka folder ini di Android Studio (Koala atau lebih baru), tunggu Gradle sync.
2. Colok HP (USB debugging) lalu Run.
3. Izinkan lokasi, Bluetooth, notifikasi.

## Peta offline
Buat dengan Mobile Atlas Creator (MOBAC): pilih sumber OpenStreetMap, area, zoom 10-17,
format "MBTiles" (tile PNG). Salin ke:
  Android/data/id.ridelite/files/maps/
Buka ulang app. Tanpa file, app memakai peta online sebagai cadangan.

## Catatan
- Keliling roda: ubah `wheelCircM` di Ble.kt (default 2.105 m = 700x25c).
- Receiver GNSS eksternal Bluetooth: pasangkan lewat app "Bluetooth GNSS" + mock location.
