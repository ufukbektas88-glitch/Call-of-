package com.ailefilmi.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.media3.common.util.UnstableApi

/**
 * İşlemleri ön plan servisinde çalıştırır: ekran kapansa ya da uygulama arka plana geçse de
 * tarama ve film üretimi devam eder (bildirimde ilerleme görünür).
 */
@UnstableApi
class FilmService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var ticking = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        startForeground(NOTIF_ID, notification("Hazırlanıyor…", -1), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (wake == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ailefilmi:job").apply { acquire(6 * 60 * 60 * 1000L) }
        }
        val pipeline = JobState.pipeline ?: Pipeline(this).also { JobState.pipeline = it }
        when (intent?.action) {
            ACTION_SCAN -> pipeline.scanAndPlan(JobState.settings)
            ACTION_RENDER -> pipeline.render()
            ACTION_CANCEL -> pipeline.cancel()
        }
        if (!ticking) {
            ticking = true
            handler.post(tick)
        }
        return START_NOT_STICKY
    }

    private val tick = object : Runnable {
        override fun run() {
            if (JobState.working) {
                getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(JobState.message, JobState.progress))
                handler.postDelayed(this, 1500)
            } else if (JobState.autoRender && JobState.phase == JobState.Phase.READY) {
                JobState.autoRender = false
                (JobState.pipeline ?: Pipeline(this@FilmService).also { JobState.pipeline = it }).render()
                handler.postDelayed(this, 1500)
            } else {
                JobState.autoRender = false
                finishUp()
            }
        }
    }

    private fun finishUp() {
        ticking = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        val nm = getSystemService(NotificationManager::class.java)
        val text = when (JobState.phase) {
            JobState.Phase.DONE -> "Filmin hazır! Movies/AileFilmi klasöründe."
            JobState.Phase.READY -> "Film planın hazır. Uygulamayı açıp filmi oluşturabilirsin."
            JobState.Phase.ERROR -> JobState.message
            else -> null
        }
        if (text != null) nm.notify(DONE_ID, notification(text, -1, ongoing = false))
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Film hazırlama", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun notification(text: String, progress: Int, ongoing: Boolean = true): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Aile Filmi")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
        if (ongoing) b.setProgress(100, progress.coerceAtLeast(0), progress < 0)
        else b.setAutoCancel(true)
        return b.build()
    }

    companion object {
        const val ACTION_SCAN = "ailefilmi.SCAN"
        const val ACTION_RENDER = "ailefilmi.RENDER"
        const val ACTION_CANCEL = "ailefilmi.CANCEL"
        private const val CHANNEL = "film"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2

        fun start(ctx: Context, action: String) {
            ctx.startForegroundService(Intent(ctx, FilmService::class.java).setAction(action))
        }
    }
}
