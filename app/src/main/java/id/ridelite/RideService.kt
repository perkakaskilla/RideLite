package id.ridelite

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Foreground service: menjaga GPS & BLE tetap hidup saat layar mati / app di background. */
class RideService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ride", "Ride", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "ride")
            .setContentTitle("RideLite aktif").setContentText("GPS & sensor berjalan")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentIntent(pi).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(1, n)
        RideEngine.init(this)
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        RideEngine.init(this)
        return START_STICKY
    }
}
