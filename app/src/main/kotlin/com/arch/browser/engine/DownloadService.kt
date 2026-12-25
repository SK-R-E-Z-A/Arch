package com.arch.browser.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.arch.browser.DownloadsActivity
import com.arch.browser.R
import com.arch.browser.util.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Shows progress and keeps Arch running while files download. Stops itself when none is left.
 * If Android kills or refuses it, nothing is lost: the downloads are listed as paused.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val downloads get() = ServiceLocator.downloads
    private var lastStart = 0

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            downloads.items.collect { items ->
                // Before the first onStartCommand there is nothing to stop or update yet.
                if (lastStart != 0 && !stopIfIdle()) manager(this@DownloadService).notify(PROGRESS, progress(items))
            }
        }
    }

    /** Every startForegroundService() must be answered with startForeground(), also when already running. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, PROGRESS, progress(downloads.items.value), type)
            stopIfIdle()
        } catch (e: IllegalStateException) { // today's time is used up (Android 15), or Arch is in the background
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** With the start id: a plain stopSelf() would also drop a start that is on its way, and Android then kills the app. */
    private fun stopIfIdle(): Boolean {
        val idle = downloads.items.value.none { it.active }
        if (idle) stopSelf(lastStart)
        return idle
    }

    /** Android 15 allows six hours a day in the background. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        downloads.pauseAll()
        manager(this).notify(TIMEOUT, note(this, getString(R.string.downloads_note_timeout)).setAutoCancel(true).build())
        stopSelf()
    }

    private fun progress(items: List<Downloads.Item>): Notification {
        val active = items.filter { it.active }
        val running = active.filter { it.state == Downloads.State.RUNNING }
        val total = running.sumOf { it.total }
        val known = running.isNotEmpty() && running.all { it.total > 0 }
        val percent = if (known) (running.sumOf { it.done } * 100 / total).toInt() else 0
        return note(this, active.singleOrNull()?.let { title(this, it) } ?: getString(R.string.downloading, active.size))
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(100, percent, !known).build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "downloads"
        private const val PROGRESS = 1
        private const val TIMEOUT = 2
        private const val RESULT = "result"

        /** Tell how a download ended. Works without the service, which may already be gone. */
        fun report(context: Context, item: Downloads.Item) {
            val text = if (item.state == Downloads.State.DONE) R.string.download_done else R.string.download_failed
            manager(context).notify(RESULT, item.id.toInt(), note(context, context.getString(text, title(context, item))).setAutoCancel(true).build())
        }

        fun forget(context: Context, id: Long) = manager(context).cancel(RESULT, id.toInt())

        /** Notifications outlive private tabs and show on the lock screen: no private file names there. */
        private fun title(context: Context, item: Downloads.Item) =
            if (item.private) context.getString(R.string.downloads_note_private) else item.name

        private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

        private fun note(context: Context, title: String): NotificationCompat.Builder {
            manager(context).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW)
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_arch)
                .setContentTitle(title)
                .setContentIntent(
                    PendingIntent.getActivity(context, 0, Intent(context, DownloadsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                )
        }
    }
}
