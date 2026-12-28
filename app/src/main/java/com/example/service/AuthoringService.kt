package com.example.service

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
import androidx.core.app.NotificationCompat
import com.example.DvdAuthorApplication
import com.example.MainActivity
import com.example.R

class AuthoringService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        activeInstance = this
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        foregroundStarted = false
        pendingForegroundStart = false
        releaseWakeLock()
        cancelNotificationSafe(this)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        when (intent?.action) {
            ACTION_STOP -> {
                stopRequested = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !foregroundStarted) {
                    runCatching {
                        startForeground(NOTIF_ID, buildNotification(getString(R.string.app_name), "Finishing...", 100))
                    }
                }
                shutdownService()
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                stopRequested = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !foregroundStarted) {
                    runCatching {
                        startForeground(NOTIF_ID, buildNotification(getString(R.string.app_name), "Cancelling...", 0))
                    }
                }
                runCatching {
                    (application as? DvdAuthorApplication)?.container?.cancelActiveBuild()
                }
                shutdownService()
                return START_NOT_STICKY
            }
            else -> {
                pendingForegroundStart = false
                activeInstance = this
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.app_name)
                if (stopRequested) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !foregroundStarted) {
                        runCatching {
                            startForeground(NOTIF_ID, buildNotification(title, "Cancelling...", 0))
                        }
                    }
                    shutdownService()
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Authoring disc..."
                val pct = intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0
                runCatching {
                    startForeground(NOTIF_ID, buildNotification(title, text, pct))
                    foregroundStarted = true
                }
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun shutdownService() {
        if (activeInstance === this) activeInstance = null
        foregroundStarted = false
        pendingForegroundStart = false
        releaseWakeLock()
        runCatching { stopForeground(true) }
        cancelNotificationSafe(this)
        runCatching { stopSelf() }
    }

    private fun acquireWakeLock() {
        val current = wakeLock
        if (current != null && current.isHeld) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DvdAuthor::BuildWakeLock").apply {
            setReferenceCounted(false)
            acquire(4L * 3600L * 1000L)
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        runCatching {
            if (wl.isHeld) wl.release()
        }
        wakeLock = null
    }

    private fun buildNotification(title: String, text: String, progress: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = Intent(this, AuthoringService::class.java).apply { action = ACTION_CANCEL }
        val cancelPi = PendingIntent.getService(
            this, 1, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, getString(R.string.notif_channel_id))
            .setSmallIcon(R.drawable.ic_disc)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, progress.coerceIn(0, 100), progress == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, getString(R.string.btn_cancel), cancelPi)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                getString(R.string.notif_channel_id),
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            runCatching { nm.createNotificationChannel(channel) }
        }
    }

    companion object {
        const val NOTIF_ID = 48601
        const val ACTION_START = "com.csj486.dvdauthorstudio.action.START"
        const val ACTION_CANCEL = "com.csj486.dvdauthorstudio.action.CANCEL"
        const val ACTION_STOP = "com.csj486.dvdauthorstudio.action.STOP"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_PROGRESS = "extra_progress"

        @Volatile
        private var activeInstance: AuthoringService? = null
        @Volatile
        private var foregroundStarted: Boolean = false
        @Volatile
        private var pendingForegroundStart: Boolean = false
        @Volatile
        private var stopRequested: Boolean = false

        fun beginSession() {
            stopRequested = false
        }

        private fun cancelNotificationSafe(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching { nm.cancel(NOTIF_ID) }
        }

        fun updateProgress(context: Context, title: String, text: String, progress: Int) {
            if (stopRequested) return
            val running = activeInstance
            if (running != null && foregroundStarted) {
                val nm = running.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                if (nm != null) {
                    runCatching {
                        nm.notify(NOTIF_ID, running.buildNotification(title, text, progress))
                    }
                    return
                }
            }
            if (pendingForegroundStart) return
            pendingForegroundStart = true
            val intent = Intent(context, AuthoringService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_PROGRESS, progress)
            }
            val launched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { context.startForegroundService(intent) }.isSuccess
            } else {
                runCatching { context.startService(intent) }.isSuccess
            }
            if (!launched) pendingForegroundStart = false
        }

        fun stop(context: Context) {
            stopRequested = true
            cancelNotificationSafe(context)
            if (activeInstance != null || pendingForegroundStart) {
                runCatching { context.stopService(Intent(context, AuthoringService::class.java)) }
            }
        }
    }
}
