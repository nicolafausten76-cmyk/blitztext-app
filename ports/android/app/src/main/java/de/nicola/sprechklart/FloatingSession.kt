package de.nicola.sprechklart

import android.annotation.TargetApi
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Started explicitly while the settings activity is visible; never restarted after process death. */
@TargetApi(33)
class FloatingSession : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            stopSelf()
            return START_NOT_STICKY
        }
        val channel = "floating_dictation"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Schwebender Mikrofonknopf", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(this, 0,
            Intent(this, FloatingSession::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Sprechklar · Mikrofonknopf")
            .setContentText("Antippen zum Diktieren ist aktiviert.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Ausschalten", stop).build())
            .build()
        try {
            startForeground(23, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            val service = FloatingDictation.connected
            if (service != null) service.showButton() else stopSelf()
        } catch (_: SecurityException) {
            android.widget.Toast.makeText(this, "Mikrofonfreigabe prüfen und in Sprechklar erneut einschalten.", android.widget.Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        FloatingDictation.connected?.hideButton()
        super.onDestroy()
    }
}
