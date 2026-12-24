package com.arch.browser.engine

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil

/** Hands downloads to the system DownloadManager, so no bytes ever pass through Arch's process. */
class Downloader(private val context: Context) {

    private val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /** Downloads started by this Activity, id -> file name. */
    private val pending = HashMap<Long, String>()

    /** Queue [url]; returns the file name, or null if DownloadManager can't fetch it (blob:, data:, …). */
    fun start(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?): String? {
        if (!URLUtil.isNetworkUrl(url)) return null
        val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
        return try {
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setMimeType(mimeType)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            userAgent?.let { request.addRequestHeader("User-Agent", it) }
            CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            } else {
                // ponytail: Android 8-9 need a storage permission for the public folder; the app's own
                // folder needs none. Request WRITE_EXTERNAL_STORAGE there if users miss the files.
                request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, name)
            }
            pending[manager.enqueue(request)] = name
            name
        } catch (e: Exception) { // DownloadManager disabled, storage unavailable, …
            null
        }
    }

    /** File name for a finished download of ours, or null for anyone else's id. */
    fun finish(id: Long): String? = pending.remove(id)

    /** Blocking. Intent to view a completed download, or null if it failed. */
    fun openIntent(id: Long): Intent? {
        val ok = manager.query(DownloadManager.Query().setFilterById(id)).use { c ->
            c.moveToFirst() &&
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
        }
        val uri = (if (ok) manager.getUriForDownloadedFile(id) else null) ?: return null
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, manager.getMimeTypeForDownloadedFile(id))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
