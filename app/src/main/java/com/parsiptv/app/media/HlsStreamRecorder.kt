package com.parsiptv.app.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.parsiptv.app.ParsIptvApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HlsStreamRecorder(private val context: Context) {

    data class RecordingResult(
        val success: Boolean,
        val displayName: String,
        val bytesWritten: Long,
        val isRadio: Boolean = false,
        val errorMessage: String? = null
    )

    private var recordJob: Job? = null
    private var outputUri: Uri? = null
    private var outputStream: OutputStream? = null
    private var displayName: String = ""

    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    var bytesWritten: Long = 0L
        private set

    @Volatile
    var startedAtMillis: Long = 0L
        private set

    fun start(
        scope: CoroutineScope,
        streamUrl: String,
        channelName: String,
        isRadio: Boolean = false,
        onProgress: (elapsedSec: Long, bytes: Long) -> Unit,
        onStopped: (RecordingResult) -> Unit
    ) {
        if (isRecording) return
        isRecording = true
        bytesWritten = 0L
        startedAtMillis = System.currentTimeMillis()

        val safeName = channelName
            .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
            .trim('_')
            .take(28)
            .ifEmpty { if (isRadio) "Radio" else "Channel" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        displayName = if (isRadio) {
            "PARS_Radio_${safeName}_$stamp.mp3"
        } else {
            "PARS_IPTV_${safeName}_$stamp.ts"
        }

        recordJob = scope.launch(Dispatchers.IO) {
            var errorMsg: String? = null
            try {
                val values = if (isRadio) {
                    ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                        put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/PARS-IPTV")
                        put(MediaStore.Audio.Media.IS_PENDING, 1)
                    }
                } else {
                    ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp2t")
                        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/PARS-IPTV")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                }

                val resolver = context.contentResolver
                val collectionUri = if (isRadio) {
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                }
                val uri = resolver.insert(collectionUri, values)
                    ?: throw IllegalStateException("خطا در ایجاد فایل ضبط")
                outputUri = uri
                outputStream = resolver.openOutputStream(uri)
                    ?: throw IllegalStateException("خطا در باز کردن مسیر ذخیره")

                if (streamUrl.contains(".m3u8", ignoreCase = true)) {
                    recordHlsLoop(streamUrl, onProgress)
                } else {
                    recordDirectStream(streamUrl, onProgress)
                }
            } catch (_: CancellationException) {
                // Normal stop by user
            } catch (t: Throwable) {
                errorMsg = t.message ?: "خطا در ضبط استریم"
            } finally {
                finalizeFile(errorMsg != null && bytesWritten == 0L)
                val finalBytes = bytesWritten
                val finalName = displayName
                isRecording = false
                withContext(Dispatchers.Main) {
                    onStopped(
                        RecordingResult(
                            success = finalBytes > 0L,
                            displayName = finalName,
                            bytesWritten = finalBytes,
                            isRadio = isRadio,
                            errorMessage = if (finalBytes == 0L) (errorMsg ?: "داده‌ای ضبط نشد") else null
                        )
                    )
                }
            }
        }
    }

    fun stop() {
        recordJob?.cancel()
        recordJob = null
    }

    private suspend fun recordHlsLoop(
        initialUrl: String,
        onProgress: (elapsedSec: Long, bytes: Long) -> Unit
    ) {
        var mediaPlaylistUrl = resolveVariantIfMaster(initialUrl) ?: initialUrl
        val seenSegments = LinkedHashSet<String>()
        val client = ParsIptvApp.sharedOkHttpClient

        while (isRecording && recordJob?.isActive == true) {
            val playlistText = fetchText(mediaPlaylistUrl)
            if (playlistText == null) {
                delay(1500)
                continue
            }

            if (playlistText.contains("#EXT-X-STREAM-INF")) {
                mediaPlaylistUrl = pickBestVariantUrl(mediaPlaylistUrl, playlistText) ?: mediaPlaylistUrl
                continue
            }

            val baseHttpUrl = mediaPlaylistUrl.toHttpUrlOrNull()
            val lines = playlistText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            var targetDurationSec = 4L
            val segmentUrls = mutableListOf<String>()

            for (line in lines) {
                if (line.startsWith("#EXT-X-TARGETDURATION:")) {
                    targetDurationSec = line.substringAfter(":").trim().toLongOrNull()?.coerceIn(2L, 12L) ?: 4L
                } else if (!line.startsWith("#")) {
                    val resolved = resolveUrl(baseHttpUrl, line) ?: continue
                    segmentUrls.add(resolved)
                }
            }

            // On first playlist fetch, start from the last 2 segments so recording starts immediately
            val toDownload = if (seenSegments.isEmpty() && segmentUrls.size > 2) {
                segmentUrls.takeLast(2)
            } else {
                segmentUrls
            }

            var downloadedAny = false
            for (segUrl in toDownload) {
                if (!isRecording || recordJob?.isActive != true) break
                if (!seenSegments.add(segUrl)) continue
                if (seenSegments.size > 200) {
                    val iter = seenSegments.iterator()
                    if (iter.hasNext()) {
                        iter.next()
                        iter.remove()
                    }
                }

                val req = Request.Builder().url(segUrl).build()
                try {
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            resp.body?.byteStream()?.use { input ->
                                val buffer = ByteArray(16 * 1024)
                                while (isRecording && recordJob?.isActive == true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    outputStream?.write(buffer, 0, read)
                                    bytesWritten += read
                                    downloadedAny = true
                                }
                                outputStream?.flush()
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // Skip broken segment and continue
                }

                val elapsed = (System.currentTimeMillis() - startedAtMillis) / 1000L
                withContext(Dispatchers.Main) {
                    onProgress(elapsed, bytesWritten)
                }
            }

            val elapsed = (System.currentTimeMillis() - startedAtMillis) / 1000L
            withContext(Dispatchers.Main) {
                onProgress(elapsed, bytesWritten)
            }

            delay(if (downloadedAny) (targetDurationSec * 500L).coerceIn(1000L, 4000L) else 1500L)
        }
    }

    private suspend fun recordDirectStream(
        streamUrl: String,
        onProgress: (elapsedSec: Long, bytes: Long) -> Unit
    ) {
        val req = Request.Builder().url(streamUrl).build()
        ParsIptvApp.sharedOkHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("کد خطای سرور: ${resp.code}")
            resp.body?.byteStream()?.use { input ->
                val buffer = ByteArray(16 * 1024)
                var lastUiUpdate = 0L
                while (isRecording && recordJob?.isActive == true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    outputStream?.write(buffer, 0, read)
                    bytesWritten += read
                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdate > 500L) {
                        lastUiUpdate = now
                        val elapsed = (now - startedAtMillis) / 1000L
                        withContext(Dispatchers.Main) {
                            onProgress(elapsed, bytesWritten)
                        }
                    }
                }
                outputStream?.flush()
            }
        }
    }

    private fun resolveVariantIfMaster(url: String): String? {
        val text = fetchText(url) ?: return null
        return if (text.contains("#EXT-X-STREAM-INF")) {
            pickBestVariantUrl(url, text)
        } else {
            url
        }
    }

    private fun pickBestVariantUrl(masterUrl: String, text: String): String? {
        val base = masterUrl.toHttpUrlOrNull()
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var bestBandwidth = -1L
        var bestUrl: String? = null
        var pendingBandwidth = 0L

        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val match = Regex("BANDWIDTH=(\\d+)").find(line)
                pendingBandwidth = match?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            } else if (!line.startsWith("#")) {
                val resolved = resolveUrl(base, line)
                if (resolved != null && pendingBandwidth >= bestBandwidth) {
                    bestBandwidth = pendingBandwidth
                    bestUrl = resolved
                }
                pendingBandwidth = 0L
            }
        }
        return bestUrl
    }

    private fun resolveUrl(base: okhttp3.HttpUrl?, raw: String): String? {
        if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) return raw
        return base?.resolve(raw)?.toString()
    }

    private fun fetchText(url: String): String? {
        return try {
            val req = Request.Builder().url(url).build()
            ParsIptvApp.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun finalizeFile(deleteEmpty: Boolean) {
        try {
            outputStream?.flush()
            outputStream?.close()
        } catch (_: Throwable) {
        }
        outputStream = null

        val uri = outputUri
        outputUri = null
        if (uri != null) {
            try {
                if (deleteEmpty) {
                    context.contentResolver.delete(uri, null, null)
                } else {
                    val done = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    context.contentResolver.update(uri, done, null, null)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
