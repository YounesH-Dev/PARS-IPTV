package com.parsiptv.app.update

import android.content.Context
import com.parsiptv.app.ParsIptvApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class UpdateCheckResult(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestVersion: String?,
    val apkDownloadUrl: String?,
    val message: String
)

object UpdateChecker {

    const val RELEASES_PAGE_URL = "https://github.com/YounesH-Dev/PARS-IPTV/releases"
    private const val LATEST_API_URL = "https://api.github.com/repos/YounesH-Dev/PARS-IPTV/releases/latest"

    fun getCurrentVersionName(context: Context): String {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "5.0.1"
        } catch (_: Exception) {
            "5.0.1"
        }
    }

    suspend fun checkForUpdates(context: Context): UpdateCheckResult = withContext(Dispatchers.IO) {
        val current = getCurrentVersionName(context)
        try {
            val req = Request.Builder()
                .url(LATEST_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "PARS-IPTV-Android/$current")
                .build()

            ParsIptvApp.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckResult(
                        false, current, null, null,
                        "ارتباط با سرور به‌روزرسانی برقرار نشد (کد ${resp.code})."
                    )
                }
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val tag = json.optString("tag_name").trim().trimStart('v', 'V')
                var apkUrl: String? = null
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val name = a.optString("name")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url")
                            break
                        }
                    }
                }
                val hasNew = compareVersions(tag, current) > 0
                val msg = if (hasNew) {
                    "نسخه جدید $tag آماده دانلود و نصب است! برای دریافت دکمه زیر را لمس کنید."
                } else {
                    "شما از آخرین نسخه برنامه ($current) استفاده می‌کنید."
                }
                UpdateCheckResult(hasNew, current, tag, apkUrl, msg)
            }
        } catch (_: Exception) {
            UpdateCheckResult(false, current, null, null, "خطا در بررسی به‌روزرسانی. لطفاً اتصال اینترنت را بررسی کنید.")
        }
    }

    /**
     * Downloads the APK inside the app cache so the source URL is never exposed in a browser.
     */
    suspend fun downloadApk(
        context: Context,
        url: String,
        onProgress: (Int) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "PARS-IPTV-Android-Updater/4.0")
                .build()

            ParsIptvApp.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body ?: return@withContext null
                val total = body.contentLength()
                val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
                val outFile = File(updatesDir, "PARS-IPTV-update.apk")

                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var readTotal = 0L
                        var lastPct = -1
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            output.write(buf, 0, r)
                            readTotal += r
                            if (total > 0) {
                                val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) { onProgress(100) }
                outFile
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val max = maxOf(pa.size, pb.size)
        for (i in 0 until max) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
