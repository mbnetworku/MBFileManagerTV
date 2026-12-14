package com.mbclone.tvfm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Does nothing by itself: while a long copy runs it keeps the app process "foreground" so Android does
 * not kill it, and holds the CPU awake so the copy does not stall when the TV screen turns off.
 */
class OpService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("ops", "File operations", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "ops") else Notification.Builder(this)
        val n = b.setContentTitle("MB File Manager").setContentText(intent?.getStringExtra("text") ?: "Working on files…")
            .setSmallIcon(android.R.drawable.stat_sys_download).setContentIntent(open).setOngoing(true).build()
        try { startForeground(7, n) } catch (_: Throwable) { }
        if (lock == null) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mbfm:ops").apply { acquire(6 * 60 * 60 * 1000L) }
            } catch (_: Throwable) { }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { lock?.takeIf { it.isHeld }?.release() } catch (_: Throwable) { }
        super.onDestroy()
    }
}
