package com.reel.tv.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.reel.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Checks your GitHub repo's latest release on start-up. If its build number is newer than this
 * app's, it offers to download the APK and hands it to Android's installer (installs over the top,
 * settings kept, because every build is signed with the same key).
 */
object Updater {
    data class Update(val version: String, val code: Int, val apkUrl: String, val sizeBytes: Long, val notes: String)

    val available = MutableStateFlow<Update?>(null)
    val progress = MutableStateFlow<Float?>(null)
    val status = MutableStateFlow<String?>(null)
    private var checkedOnStart = false

    val currentVersion: String get() = BuildConfig.VERSION_NAME
    val repo: String get() = BuildConfig.GITHUB_REPO

    suspend fun checkOnStart() {
        if (checkedOnStart) return
        checkedOnStart = true
        runCatching { check() }
    }

    /** Returns a short message for Settings ("You're up to date", "Update available…"). */
    suspend fun check(): String {
        if (repo.isBlank()) return "Updates aren't set up for this build"
        val o = Http.getJson("https://api.github.com/repos/$repo/releases/latest", mapOf("Accept" to "application/vnd.github+json"), 15_000)
        val tag = o.optString("tag_name")
        val code = tag.substringAfterLast('.').toIntOrNull() ?: return "Couldn't read the latest version ($tag)"
        if (code <= BuildConfig.VERSION_CODE) return "You're up to date (DebridReel $currentVersion)"
        val asset = o.optJSONArray("assets")?.objects()?.firstOrNull { it.optString("name").endsWith(".apk") }
            ?: return "The latest release has no APK yet"
        available.value = Update(
            version = tag.removePrefix("v").split('.').take(3).joinToString("."),
            code = code,
            apkUrl = asset.getString("browser_download_url"),
            sizeBytes = asset.optLong("size"),
            notes = o.optString("body").lines().filter { it.isNotBlank() && !it.startsWith("**Full Changelog") }.take(8).joinToString("\n"),
        )
        return "Update available: DebridReel ${available.value?.version}"
    }

    fun dismiss() {
        available.value = null
        progress.value = null
        status.value = null
    }

    suspend fun downloadAndInstall(ctx: Context) {
        val u = available.value ?: return
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            status.value = "Allow DebridReel to install apps on the next screen, then press Update now again"
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        status.value = "Downloading…"
        val file = try {
            download(ctx, u)
        } catch (e: Exception) {
            status.value = "Download failed: ${e.message}"
            progress.value = null
            return
        }
        status.value = "Installing…"
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private suspend fun download(ctx: Context, u: Update): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "reel-${u.version}.apk")
        dir.listFiles()?.filter { it != out }?.forEach { it.delete() }
        val req = Request.Builder().url(u.apkUrl).header("User-Agent", Http.UA).build()
        Http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body ?: throw IOException("empty download")
            val total = body.contentLength().takeIf { it > 0 } ?: u.sizeBytes
            var done = 0L
            body.byteStream().use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) progress.value = (done.toFloat() / total).coerceIn(0f, 1f)
                    }
                }
            }
        }
        out
    }
}
