package com.bench.tanaw.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.bench.tanaw.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub Releases for a newer APK and installs it, the same way the
 * BlueTimpla app does: read releases/latest, compare versionName, download the
 * .apk asset, then fire the install intent.
 */
class Updater(private val context: Context) {
    private val http = OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.MINUTES)
        .build()

    data class Release(val tag: String, val apkUrl: String, val notes: String)

    /** Returns a newer release, or null if up to date / unavailable. */
    fun check(): Release? {
        val req = Request.Builder()
            .url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "TanawPC-Android/${BuildConfig.VERSION_NAME}")
            .build()
        val body = http.newCall(req).execute().use { r -> if (!r.isSuccessful) return null; r.body?.string() } ?: return null
        val json = JSONObject(body)
        val tag = json.optString("tag_name").removePrefix("v")
        if (!isNewer(tag, BuildConfig.VERSION_NAME)) return null
        val assets = json.optJSONArray("assets") ?: return null
        var url: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk", true)) { url = a.optString("browser_download_url"); break }
        }
        return url?.let { Release(json.optString("tag_name"), it, json.optString("body")) }
    }

    /** Downloads the APK via DownloadManager and launches the installer when done. */
    fun download(release: Release, onReady: (File) -> Unit) {
        val dir = File(context.getExternalFilesDir(null), "updates").apply { mkdirs() }
        val file = File(dir, "TanawPC-${release.tag}.apk")
        if (file.exists()) file.delete()
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val req = DownloadManager.Request(Uri.parse(release.apkUrl))
            .setTitle("TanawPC ${release.tag}")
            .setDestinationUri(Uri.fromFile(file))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        val id = dm.enqueue(req)
        // Poll until done (caller runs this off the main thread).
        while (true) {
            val c = dm.query(DownloadManager.Query().setFilterById(id)) ?: break
            c.use {
                if (it.moveToFirst()) {
                    val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    if (status == DownloadManager.STATUS_SUCCESSFUL) { onReady(file); return }
                    if (status == DownloadManager.STATUS_FAILED) return
                }
            }
            Thread.sleep(400)
        }
    }

    fun install(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    companion object {
        fun isNewer(tag: String, cur: String): Boolean {
            fun parts(s: String) = s.trim().removePrefix("v").substringBefore('-').split(".")
                .map { it.toIntOrNull() ?: 0 }
            val a = parts(tag); val b = parts(cur)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}
