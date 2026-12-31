package com.parsiptv.app.data

import com.parsiptv.app.ParsIptvApp
import com.parsiptv.app.model.Channel
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object IransedaResolver {

    private data class CacheEntry(val expiresAtMs: Long, val urls: List<String>)

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val ogVideoRegex = Regex(
        """property=["']og:video(?::url)?["']\s+content=["'](https?://[^"']+\.m3u8[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val anyM3u8Regex = Regex(
        """https?://[^"'\s<>]+\.m3u8(?:\?[^"'\s<>]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val telewebionRadioSlugs = mapOf(
        "IRIBRadioIran.ir" to "radioiran",
        "IRIBRadioJavan.ir" to "radiojavan",
        "IRIBRadioPayam.ir" to "radiopayam",
        "IRIBRadioVarzesh.ir" to "radiovarzesh",
        "IRIBRadioAva.ir" to "radioava",
        "IRIBRadioNamayesh.ir" to "radionamayesh",
        "IRIBRadioFarhang.ir" to "radiofarhang",
        "IRIBRadioEghtesad.ir" to "radioeghtesad",
        "IRIBRadioGoftego.ir" to "radiogoftego",
        "IRIBRadioSaba.ir" to "radiosaba",
        "IRIBRadioTehran.ir" to "radiotehran",
        "IRIBRadioMaaref.ir" to "radiomaaref",
        "IRIBRadioQuran.ir" to "radioquran",
        "IRIBRadioSalamat.ir" to "radiosalamat",
        "IRIBRadioZiarat.ir" to "radioziarat",
        "IRIBRadioTelavat.ir" to "radiotelavat",
        "IRIBRadioTartil.ir" to "radiotartil"
    )

    fun resolveStreamCandidates(channel: Channel): List<String> {
        val key = channel.iransedaCh.ifBlank { channel.tvgId }
        val now = System.currentTimeMillis()
        if (key.isNotBlank()) {
            cache[key]?.let { entry ->
                if (entry.expiresAtMs > now && entry.urls.isNotEmpty()) {
                    return entry.urls
                }
            }
        }

        val result = ArrayList<String>()
        fun addUnique(raw: String?) {
            if (raw.isNullOrBlank()) return
            val clean = raw.trim().replace("&amp;", "&")
            if (result.none { it.equals(clean, ignoreCase = true) }) {
                result.add(clean)
            }
        }

        if (channel.iransedaCh.isNotBlank()) {
            val encoded = URLEncoder.encode(channel.iransedaCh, "UTF-8")
            val fromPlayer = fetchM3u8FromPage("https://player.iranseda.ir/live-player/?VALID=TRUE&CH=$encoded")
            fromPlayer.filter { it.startsWith("https://", ignoreCase = true) }.forEach(::addUnique)
            fromPlayer.forEach(::addUnique)

            if (result.isEmpty()) {
                val fromRadio = fetchM3u8FromPage("https://radio.iranseda.ir/live/?VALID=TRUE&ch=$encoded")
                fromRadio.filter { it.startsWith("https://", ignoreCase = true) }.forEach(::addUnique)
                fromRadio.forEach(::addUnique)
            }
        }

        addUnique(channel.streamUrl)
        if (channel.streamUrl.contains("s1cdn3.iranseda.ir/", ignoreCase = true)) {
            addUnique(
                channel.streamUrl.replace(
                    "https://s1cdn3.iranseda.ir/",
                    "http://s1.cdn1.iranseda.ir:1935/",
                    ignoreCase = true
                )
            )
        }

        telewebionRadioSlugs[channel.tvgId]?.let { slug ->
            addUnique("https://ncdn.telewebion.ir/$slug/live/playlist.m3u8")
        }

        if (key.isNotBlank() && result.isNotEmpty()) {
            cache[key] = CacheEntry(now + TimeUnit.MINUTES.toMillis(15), result.toList())
        }
        return result
    }

    private fun fetchM3u8FromPage(url: String): List<String> {
        val found = ArrayList<String>()
        try {
            val client = ParsIptvApp.sharedOkHttpClient.newBuilder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .header("Referer", "https://radio.iranseda.ir/")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return found
                val html = resp.body?.string().orEmpty()
                ogVideoRegex.findAll(html).forEach { m ->
                    val u = m.groupValues[1].trim()
                    if (found.none { it.equals(u, ignoreCase = true) }) found.add(u)
                }
                anyM3u8Regex.findAll(html).forEach { m ->
                    val u = m.value.trim()
                    if (found.none { it.equals(u, ignoreCase = true) }) found.add(u)
                }
            }
        } catch (_: Throwable) {
        }
        return found
    }
}
