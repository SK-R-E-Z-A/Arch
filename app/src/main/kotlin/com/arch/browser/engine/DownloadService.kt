package com.arch.browser.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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

/** Shows progress and keeps Arch running while files download. Stops itself when none is left. */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val downloads get() = ServiceLocator.downloads

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW)
        )
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, PROGRESS, progress(downloads.items.value), type)
        scope.launch {
            downloads.items.collect { items ->
                if (items.none { it.state == Downloads.State.RUNNING }) return@collect stopSelf()
                notify(PROGRESS, progress(items))
            }
        }
        scope.launch {
            downloads.finished.collect { notify(DONE + it.id.toInt(), note(getString(R.string.download_done, it.name)).setAutoCancel(true).build()) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    /** Android 15 allows six hours a day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        downloads.pauseAll()
        stopSelf()
    }

    private fun notify(id: Int, n: android.app.Notification) = getSystemService(NotificationManager::class.java).notify(id, n)

    private fun note(title: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_download)
        .setContentTitle(title)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, DownloadsActivity::class.java), PendingIntent.FLAG_IMMUTABLE))

    private fun progress(items: List<Downloads.Item>): android.app.Notification {
        val running = items.filter { it.state == Downloads.State.RUNNING }
        val total = running.sumOf { it.total }
        val known = running.isNotEmpty() && running.all { it.total > 0 }
        val percent = if (known) (running.sumOf { it.done } * 100 / total).toInt() else 0
        return note(running.singleOrNull()?.name ?: getString(R.string.downloading, running.size))
            .setOngoing(true).setOnlyAlertOnce(true).setProgress(100, percent, !known).build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        const val CHANNEL = "downloads"
        const val PROGRESS = 1
        const val DONE = 100
    }
}
