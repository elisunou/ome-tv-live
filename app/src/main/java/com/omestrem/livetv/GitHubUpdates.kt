package com.omestrem.livetv

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

internal object GitHubUpdates {
    private const val manifest =
        "https://raw.githubusercontent.com/elisunou/ome-tv-live/main/update.json"
    private val allowedAsset = Regex(
        "https://github\\.com/elisunou/ome-tv-live/releases/download/v[0-9.]+/[A-Za-z0-9._-]+\\.apk"
    )

    data class Update(val version: String, val url: String)

    fun check(context: Context): Update? {
        val television = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            || (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)
                ?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val connection = URL("$manifest?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val payload = connection.inputStream.buffered().use { stream ->
                val data = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (data.size() + read > 128 * 1024) return null
                    data.write(buffer, 0, read)
                }
                data.toString("UTF-8")
            }
            val entry = JSONObject(payload).optJSONObject(if (television) "tv" else "phone")
                ?: return null
            if (entry.optInt("versionCode") <= BuildConfig.VERSION_CODE) return null
            val apks = entry.optJSONObject("apks") ?: return null
            val url = Build.SUPPORTED_ABIS.asSequence()
                .map { apks.optString(it) }
                .firstOrNull { allowedAsset.matches(it) } ?: return null
            Update(entry.optString("versionName"), url)
        } finally {
            connection.disconnect()
        }
    }

    fun show(activity: Activity, update: Update) {
        if (activity.isFinishing || activity.isDestroyed) return
        AlertDialog.Builder(activity)
            .setTitle("Actualizare disponibilă")
            .setMessage("OME TV Live ${update.version} este disponibil.")
            .setNegativeButton("Mai târziu", null)
            .setPositiveButton("Actualizare") { _, _ ->
                download(activity, update)
            }.show()
    }

    private fun download(activity: Activity, update: Update) {
        val manager = activity.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return
        val id = try {
            manager.enqueue(DownloadManager.Request(Uri.parse(update.url))
                .setTitle("OME TV Live")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS,
                    "ome-tv-live-${System.currentTimeMillis()}.apk"))
        } catch (_: RuntimeException) {
            AlertDialog.Builder(activity).setMessage("Descărcarea nu a putut porni.")
                .setPositiveButton("OK", null).show()
            return
        }
        val status = TextView(activity).apply { text = "Se inițializează descărcarea…" }
        val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
            addView(status)
            addView(progress, LinearLayout.LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Descărcare actualizare")
            .setView(panel).setNegativeButton("În fundal", null).show()
        val handler = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() {
                if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return
                val complete = try {
                    manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use false
                        fun column(name: String) = cursor.getLong(cursor.getColumnIndexOrThrow(name))
                        val state = column(DownloadManager.COLUMN_STATUS).toInt()
                        if (state == DownloadManager.STATUS_FAILED) throw IllegalStateException()
                        val total = column(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                        val done = column(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        progress.isIndeterminate = total <= 0
                        if (total > 0) progress.progress = (done * 100 / total).toInt().coerceIn(0, 100)
                        status.text = when {
                            state == DownloadManager.STATUS_PAUSED -> "Descărcare în pauză…"
                            total > 0 -> "Descărcare: ${progress.progress}%"
                            else -> "Se descarcă APK-ul…"
                        }
                        state == DownloadManager.STATUS_SUCCESSFUL
                    } ?: false
                } catch (_: RuntimeException) {
                    progress.isIndeterminate = false
                    status.text = "Descărcarea a eșuat. Închide și încearcă din nou."
                    return
                }
                if (!complete) { handler.postDelayed(this, 500); return }
                dialog.dismiss()
                AlertDialog.Builder(activity).setMessage("APK descărcat.")
                    .setNegativeButton("Mai târziu", null)
                    .setPositiveButton("Instalează") { _, _ ->
                        val uri = manager.getUriForDownloadedFile(id) ?: return@setPositiveButton
                        try {
                            activity.startActivity(Intent(Intent.ACTION_VIEW)
                                .setDataAndType(uri, "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        } catch (_: RuntimeException) {
                            AlertDialog.Builder(activity)
                                .setMessage("Android nu a putut deschide instalatorul.")
                                .setPositiveButton("OK", null).show()
                        }
                    }.show()
            }
        }
        dialog.setOnDismissListener { handler.removeCallbacks(tick) }
        handler.post(tick)
    }
}
