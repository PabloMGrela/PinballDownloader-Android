package io.github.pablomgrela.pinballdl.dl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.pablomgrela.pinballdl.catalog.CatalogRepo
import io.github.pablomgrela.pinballdl.net.CancelledError
import io.github.pablomgrela.pinballdl.net.Reporter
import io.github.pablomgrela.pinballdl.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Runs the download queue in the foreground so it survives leaving the app. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: kotlinx.coroutines.Job? = null
    private var lastNotify = 0L

    companion object {
        const val CHANNEL = "downloads"
        const val CHANNEL_DONE = "downloads_done"
        private const val NOTIF_ID = 1

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))
        }

        fun createChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Descargas en curso", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Descargas terminadas", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).putExtra("tab", 1).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun progressNotification(title: String, text: String, progress: Float?): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp())
            .setProgress(100, ((progress ?: 0f) * 100).toInt(), progress == null)
            .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(
                NOTIF_ID, progressNotification("Pinball Downloader", "Preparando descarga...", null),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: Exception) {
            // Android may refuse a restart from the background; the queue resumes when the app opens.
            stopSelf()
            return START_NOT_STICKY
        }
        if (worker?.isActive != true) worker = scope.launch { runQueue() }
        // If the system kills the process, recreate the service and resume the saved queue.
        return START_STICKY
    }

    private fun runQueue() {
        val wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pinballdl:download")
        @Suppress("DEPRECATION")
        val wifi = (applicationContext.getSystemService(WifiManager::class.java))
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pinballdl:download")
        wake.acquire(6 * 60 * 60 * 1000L)
        wifi.acquire()
        try {
            while (true) {
                val job = Jobs.next() ?: break
                runJob(job)
            }
        } finally {
            if (wifi.isHeld) wifi.release()
            if (wake.isHeld) wake.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun runJob(job: Job) {
        val id = job.id
        val release = Jobs.release(id) ?: run {
            // Resumed after the app was killed: find the table again in the cached catalog.
            CatalogRepo.loadCached(this)
            CatalogRepo.releases.find { it.fileId == job.fileId }
        }
        if (release == null) {
            Jobs.update(id) { it.copy(state = JobState.FAILED, error = "La mesa ya no está en el catálogo") }
            return
        }
        Jobs.update(id) { it.copy(state = JobState.RUNNING, status = "Conectando...", progress = null, attempts = it.attempts + 1) }
        Jobs.save()
        notify(job.title, "Conectando...", null, force = true)
        val rep = Reporter(
            log = { m ->
                Jobs.update(id) { it.copy(status = m) }
                notify(job.title, m, null)
            },
            progress = { label, done, total ->
                val p = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
                val text = if (total > 0) "%s: %.1f / %.1f MB".format(label, done / 1048576.0, total / 1048576.0)
                else "%s: %.1f MB".format(label, done / 1048576.0)
                val now = System.currentTimeMillis()
                if (now - lastProgress > 200 || done == total) {
                    lastProgress = now
                    Jobs.update(id) { it.copy(status = text, progress = p) }
                }
                notify(job.title, text, p)
            },
            cancelled = { Jobs.isCancelled(id) },
        )
        try {
            val res = Installer.run(this, release, rep)
            Jobs.update(id) {
                it.copy(state = JobState.DONE, progress = 1f, status = res.summary, files = res.files, warnings = res.warnings)
            }
            done(id, job.title, "Descargada" + if (res.warnings.isNotEmpty()) " (con avisos)" else "", true)
        } catch (e: CancelledError) {
            Jobs.update(id) { it.copy(state = JobState.CANCELLED, status = "Cancelada", progress = null) }
        } catch (e: Exception) {
            Jobs.update(id) { it.copy(state = JobState.FAILED, error = e.message ?: e.toString(), progress = null) }
            done(id, job.title, "No se pudo descargar: ${e.message}", false)
        }
        Jobs.save()
    }

    private var lastProgress = 0L

    private fun notify(title: String, text: String, progress: Float?, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotify < 700) return
        lastNotify = now
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, progressNotification(title, text, progress))
    }

    private fun done(id: Long, title: String, text: String, ok: Boolean) {
        val n = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(if (ok) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify((id % Int.MAX_VALUE).toInt() + 10, n) }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
