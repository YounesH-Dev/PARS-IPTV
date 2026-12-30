package com.parsiptv.app.update

import android.content.Context
import com.parsiptv.app.ParsIptvApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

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
            info.versionName ?: "3.1.0"
        } catch (_: Exception) {
            "3.1.0"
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
                        "ارتباط با گیت‌هاب برقرار نشد (کد ${resp.code})."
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
                    "نسخه جدید $tag در گیت‌هاب منتشر شده است! برای دانلود دکمه زیر را لمس کنید."
                } else {
                    "شما از آخرین نسخه برنامه ($current) استفاده می‌کنید."
                }
                UpdateCheckResult(hasNew, current, tag, apkUrl, msg)
            }
        } catch (e: Exception) {
            UpdateCheckResult(false, current, null, null, "خطا در بررسی به‌روزرسانی: ${e.localizedMessage ?: "اتصال اینترنت"}")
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
