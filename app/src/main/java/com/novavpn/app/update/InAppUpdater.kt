package com.novavpn.app.update

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.novavpn.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Downloads an APK directly inside NovaVPN with a live progress dialog
 * and opens Android's native Package Installer — no browser or GitHub UI shown to users.
 */
object InAppUpdater {

    private var activeJob: Job? = null

    fun downloadAndInstall(
        activity: Activity,
        scope: CoroutineScope,
        apkUrl: String,
        versionLabel: String
    ) {
        if (apkUrl.isBlank()) {
            Toast.makeText(activity, "Update package is not ready yet.", Toast.LENGTH_SHORT).show()
            return
        }

        // Android 8+: verify permission to launch unknown-app installer
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            Toast.makeText(
                activity,
                "Allow NovaVPN to install updates, then tap Update again.",
                Toast.LENGTH_LONG
            ).show()
            runCatching {
                activity.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                )
            }
            return
        }

        activeJob?.cancel()

        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val tvMessage = TextView(activity).apply {
            text = "Preparing download…"
            textSize = 14f
            setTextColor(activity.getColor(R.color.nova_text_primary))
        }
        val progressBar = LinearProgressIndicator(activity).apply {
            isIndeterminate = true
            setIndicatorColor(activity.getColor(R.color.nova_primary))
            trackColor = activity.getColor(R.color.nova_outline)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * activity.resources.displayMetrics.density).toInt() }
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(tvMessage)
            addView(progressBar)
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Updating NovaVPN v$versionLabel")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ ->
                activeJob?.cancel()
            }
            .create()
        dialog.show()

        activeJob = scope.launch {
            val outDir = File(activity.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(outDir, "novavpn-update.apk")
            if (outFile.exists()) outFile.delete()

            try {
                downloadFile(apkUrl, outFile) { downloaded, total ->
                    launch(Dispatchers.Main) {
                        if (activity.isFinishing || activity.isDestroyed) return@launch
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            progressBar.isIndeterminate = false
                            progressBar.setProgressCompat(pct, true)
                            val dlMb = downloaded / (1024.0 * 1024.0)
                            val totMb = total / (1024.0 * 1024.0)
                            tvMessage.text = String.format(
                                Locale.US,
                                "Downloading… %d%% (%.1f / %.1f MB)",
                                pct,
                                dlMb,
                                totMb
                            )
                        } else {
                            val dlMb = downloaded / (1024.0 * 1024.0)
                            tvMessage.text = String.format(Locale.US, "Downloading… %.1f MB", dlMb)
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    if (dialog.isShowing) dialog.dismiss()
                    launchInstaller(activity, outFile)
                }
            } catch (_: CancellationException) {
                outFile.delete()
                withContext(Dispatchers.Main) {
                    if (dialog.isShowing) dialog.dismiss()
                }
            } catch (e: Exception) {
                outFile.delete()
                withContext(Dispatchers.Main) {
                    if (dialog.isShowing) dialog.dismiss()
                    Toast.makeText(
                        activity,
                        "Update download failed: ${e.message ?: "network error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private suspend fun downloadFile(
        initialUrl: String,
        dest: File,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        var currentUrl = initialUrl
        var conn: HttpURLConnection? = null
        try {
            // Follow redirects cleanly (GitHub Releases uses 302 to object storage)
            repeat(6) {
                conn?.disconnect()
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "NovaVPN-Updater/1.0")
                }
                val code = conn!!.responseCode
                if (code in 301..308) {
                    val loc = conn!!.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect missing location")
                    currentUrl = loc
                } else if (code in 200..299) {
                    val total = conn!!.contentLengthLong
                    var downloaded = 0L
                    var lastEmitMs = 0L
                    conn!!.inputStream.use { input ->
                        FileOutputStream(dest).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmitMs >= 150L || (total > 0L && downloaded == total)) {
                                    lastEmitMs = now
                                    onProgress(downloaded, total)
                                }
                            }
                            output.flush()
                        }
                    }
                    if (downloaded < 100_000L) {
                        throw IllegalStateException("Downloaded file is too small")
                    }
                    return@withContext
                } else {
                    throw IllegalStateException("HTTP $code")
                }
            }
            throw IllegalStateException("Too many redirects")
        } finally {
            conn?.disconnect()
        }
    }

    private fun launchInstaller(activity: Activity, apkFile: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        }.onFailure { err ->
            Toast.makeText(
                activity,
                "Could not open installer: ${err.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
