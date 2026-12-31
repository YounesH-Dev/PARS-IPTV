package com.parsiptv.app.data

import com.parsiptv.app.ParsIptvApp
import com.parsiptv.app.model.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object IransedaResolver {

    private data class CacheEntry(val expiresAtMs: Long, val urls: List<String>)
    private data class ProvSlug(val edgeSlug: String, val smilSlug: String, val twSlug: String)

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val ogVideoRegex1 = Regex(
        """property=["']og:video(?::url)?["']\s+content=["'](https?://[^"']+\.m3u8[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val ogVideoRegex2 = Regex(
        """content=["'](https?://[^"']+\.m3u8[^"']*)["']\s+property=["']og:video(?::url)?["']""",
        RegexOption.IGNORE_CASE
    )
    private val anyM3u8Regex = Regex(
        """https?://[^"'\s<>\]+\.m3u8(?:\?[^"'\s<>\]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val nationalDirectUrls = mapOf(
        "IRIBRadioIran.ir" to listOf("https://ncdn.telewebion.ir/radioiran/live/playlist.m3u8"),
        "IRIBRadioJavan.ir" to listOf("https://ncdn.telewebion.ir/radiojavan/live/playlist.m3u8"),
        "IRIBRadioPayam.ir" to listOf("https://ncdn.telewebion.ir/radiopayam/live/playlist.m3u8"),
        "IRIBRadioVarzesh.ir" to listOf("https://ncdn.telewebion.ir/radiovarzesh/live/playlist.m3u8"),
        "IRIBRadioAva.ir" to listOf("https://ncdn.telewebion.ir/radioava/live/playlist.m3u8"),
        "IRIBRadioNamayesh.ir" to listOf("https://ncdn.telewebion.ir/radionamayesh/live/playlist.m3u8"),
        "IRIBRadioFarhang.ir" to listOf("https://ncdn.telewebion.ir/radiofarhang/live/playlist.m3u8"),
        "IRIBRadioEghtesad.ir" to listOf("https://ncdn.telewebion.ir/radioeghtesad/live/playlist.m3u8"),
        "IRIBRadioGoftego.ir" to listOf(
            "https://ncdn.telewebion.ir/radiogoftogo/live/playlist.m3u8",
            "https://ncdn.telewebion.ir/radiogoftego/live/playlist.m3u8"
        ),
        "IRIBRadioSaba.ir" to listOf("https://ncdn.telewebion.ir/radiosaba/live/playlist.m3u8"),
        "IRIBRadioTehran.ir" to listOf("https://ncdn.telewebion.ir/radiotehran/live/playlist.m3u8"),
        "IRIBRadioMaaref.ir" to listOf("https://ncdn.telewebion.ir/radiomaaref/live/playlist.m3u8"),
        "IRIBRadioQuran.ir" to listOf("https://ncdn.telewebion.ir/radioquran/live/playlist.m3u8"),
        "IRIBRadioSalamat.ir" to listOf("https://ncdn.telewebion.ir/radiosalamat/live/playlist.m3u8"),
        "IRIBRadioZiarat.ir" to listOf("https://ncdn.telewebion.ir/radioziarat/live/playlist.m3u8"),
        "IRIBRadioTelavat.ir" to listOf("https://ncdn.telewebion.ir/radiotelavat/live/playlist.m3u8"),
        "IRIBRadioTartil.ir" to listOf("https://ncdn.telewebion.ir/radiotartil/live/playlist.m3u8"),
        "IRIBRadioEnglish.ir" to listOf(
            "https://live4.presstv.ir/irib/irib8/playlist.m3u8",
            "http://stream.parstoday.com:1935/ws/irib8/playlist.m3u8"
        )
    )

    private val provincialSlugs = mapOf(
        "IRIBRadioEsfahan.ir" to ProvSlug("radio-esfahan", "r-esfahan", "radioesfahan"),
        "IRIBRadioFars.ir" to ProvSlug("radio-fars", "r-fars", "radiofars"),
        "IRIBRadioKhorasanRazavi.ir" to ProvSlug("radio-khorasanrazavi", "r-khorasanrazavi", "radiokhorasanrazavi"),
        "IRIBRadioAzarbayjanSharghi.ir" to ProvSlug("radio-azarbayjansharghi", "r-tabriz", "radiotabriz"),
        "IRIBRadioAzarbayjanGharbi.ir" to ProvSlug("radio-azarbayjangharbi", "r-azgharbi", "radioazarbayjangharbi"),
        "IRIBRadioGilan.ir" to ProvSlug("radio-gilan", "r-rasht", "radiogilan"),
        "IRIBRadioMazandaran.ir" to ProvSlug("radio-mazandaran", "r-sari", "radiomazandaran"),
        "IRIBRadioKhoozestan.ir" to ProvSlug("radio-khoozestan", "r-khoozestan", "radiokhoozestan"),
        "IRIBRadioKermanshah.ir" to ProvSlug("radio-kermanshah", "r-kermanshah", "radiokermanshah"),
        "IRIBRadioKerman.ir" to ProvSlug("radio-kerman", "r-kerman", "radiokerman"),
        "IRIBRadioYazd.ir" to ProvSlug("radio-yazd", "r-yazd", "radioyazd"),
        "IRIBRadioHamedan.ir" to ProvSlug("radio-hamedan", "r-hamedan", "radiohamedan"),
        "IRIBRadioKordestan.ir" to ProvSlug("radio-kordestan", "r-kordestan", "radiokordestan"),
        "IRIBRadioLorestan.ir" to ProvSlug("radio-lorestan", "r-lorestan", "radiolorestan"),
        "IRIBRadioBushehr.ir" to ProvSlug("radio-bushehr", "r-bushehr", "radiobushehr"),
        "IRIBRadioHormozgan.ir" to ProvSlug("radio-hormozgan", "r-bandarabas", "radiokhalijefars"),
        "IRIBRadioQazvin.ir" to ProvSlug("radio-qazvin", "r-qazvin", "radioqazvin"),
        "IRIBRadioSemnan.ir" to ProvSlug("radio-semnan", "r-semnan", "radiosemnan"),
        "IRIBRadioZanjan.ir" to ProvSlug("radio-zanjan", "r-zanjan", "radiozanjan"),
        "IRIBRadioArdebil.ir" to ProvSlug("radio-ardebil", "r-ardebil", "radioardebil"),
        "IRIBRadioAlborz.ir" to ProvSlug("radio-alborz", "r-alborz", "radioalborz"),
        "IRIBRadioQom.ir" to ProvSlug("radio-qom", "r-qom", "radioqom"),
        "IRIBRadioMarkazi.ir" to ProvSlug("radio-markazi", "r-markazi", "radiomarkazi"),
        "IRIBRadioIlam.ir" to ProvSlug("radio-ilam", "r-ilam", "radioilam"),
        "IRIBRadioGolestan.ir" to ProvSlug("radio-golestan", "r-gorgan", "radiogolestan"),
        "IRIBRadioSistan.ir" to ProvSlug("radio-sistan", "r-zahedan", "radiosistan"),
        "IRIBRadioChaharmahal.ir" to ProvSlug("radio-chaharmahal", "r-shahrekord", "radiochaharmahal"),
        "IRIBRadioKohgiluyeh.ir" to ProvSlug("radio-kohgiluyeh", "r-yasuj", "radiokohgiluyeh"),
        "IRIBRadioKhorasanShomali.ir" to ProvSlug("radio-khorasanshomali", "r-khorsanshomali", "radiokhorasanshomali"),
        "IRIBRadioKhorasanJonoobi.ir" to ProvSlug("radio-khorasanjonoobi", "r-khorasanjonoobi", "radiokhorasanjonoobi"),
        "IRIBRadioKish.ir" to ProvSlug("radio-kish", "r-kish", "radiokish")
    )

    suspend fun resolveStreamCandidates(channel: Channel): List<String> = coroutineScope {
        val key = channel.tvgId.ifBlank { channel.iransedaCh }
        val now = System.currentTimeMillis()
        if (key.isNotBlank()) {
            cache[key]?.let { entry ->
                if (entry.expiresAtMs > now && entry.urls.isNotEmpty()) {
                    return@coroutineScope entry.urls
                }
            }
        }

        // Fast path for all 18 national IRIB radios (Telewebion CDN + PressTV English)
        nationalDirectUrls[channel.tvgId]?.let { direct ->
            val fast = ArrayList(direct)
            if (channel.streamUrl.isNotBlank() && fast.none { it.equals(channel.streamUrl, ignoreCase = true) }) {
                fast.add(channel.streamUrl)
            }
            if (key.isNotBlank()) cache[key] = CacheEntry(now + TimeUnit.MINUTES.toMillis(15), fast.toList())
            return@coroutineScope fast
        }

        val rawCandidates = ArrayList<String>()
        fun addUnique(raw: String?) {
            if (raw.isNullOrBlank()) return
            val clean = raw.trim().replace("&amp;", "&")
            if (rawCandidates.none { it.equals(clean, ignoreCase = true) }) {
                rawCandidates.add(clean)
            }
        }

        // 1) Scrape live URLs from player.iranseda.ir & radio.iranseda.ir in parallel
        if (channel.iransedaCh.isNotBlank()) {
            val encoded = URLEncoder.encode(channel.iransedaCh, "UTF-8")
            val d1 = async(Dispatchers.IO) { fetchM3u8FromPage("https://player.iranseda.ir/live-player/?VALID=TRUE&CH=$encoded") }
            val d2 = async(Dispatchers.IO) { fetchM3u8FromPage("https://radio.iranseda.ir/live/?VALID=TRUE&ch=$encoded") }
            val scraped = listOf(d1.await(), d2.await())
            scraped.forEach { list ->
                list.filter { it.startsWith("https://", ignoreCase = true) }.forEach(::addUnique)
                list.forEach(::addUnique)
            }
        }

        // 2) Add all provincial CDN hosts & exact IRIB r-* slugs
        provincialSlugs[channel.tvgId]?.let { p ->
            addUnique("https://s1cdn3.iranseda.ir/liveedge/${p.edgeSlug}/playlist.m3u8")
            addUnique("https://s2cdn3.iranseda.ir/liveedge/${p.edgeSlug}/playlist.m3u8")
            addUnique("http://altcdn.iranseda.ir:1935/channel-live/smil:${p.smilSlug}/playlist.m3u8")
            addUnique("http://cdn1.live.irib.ir:1935/channel-live/smil:${p.smilSlug}/playlist.m3u8")
            addUnique("http://s1.cdn1.iranseda.ir:1935/liveedge/${p.edgeSlug}/playlist.m3u8")
            addUnique("https://ncdn.telewebion.ir/${p.twSlug}/live/playlist.m3u8")
            addUnique("https://ncdn.telewebion.ir/rn-${p.smilSlug.removePrefix("r-")}/live/playlist.m3u8")
        }
        addUnique(channel.streamUrl)

        // 3) Parallel live probe (3.5s max) so the FIRST alive #EXTM3U stream plays immediately
        val probeResults = rawCandidates.map { url ->
            async(Dispatchers.IO) { url to isAliveHls(url) }
        }.awaitAll()

        val ordered = ArrayList<String>(probeResults.size)
        probeResults.filter { it.second }.forEach { ordered.add(it.first) }
        probeResults.filter { !it.second }.forEach { ordered.add(it.first) }

        if (key.isNotBlank() && ordered.isNotEmpty()) {
            cache[key] = CacheEntry(now + TimeUnit.MINUTES.toMillis(15), ordered.toList())
        }
        ordered
    }

    private fun isAliveHls(url: String): Boolean {
        return try {
            val client = ParsIptvApp.sharedOkHttpClient.newBuilder()
                .connectTimeout(3500, TimeUnit.MILLISECONDS)
                .readTimeout(3500, TimeUnit.MILLISECONDS)
                .build()
            val reqBuilder = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
            if (url.contains("iranseda.ir", ignoreCase = true)) {
                reqBuilder.header("Referer", "https://radio.iranseda.ir/")
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val body = resp.body?.string().orEmpty()
                body.contains("#EXTM3U", ignoreCase = true)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun fetchM3u8FromPage(url: String): List<String> {
        val found = ArrayList<String>()
        try {
            val client = ParsIptvApp.sharedOkHttpClient.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "fa-IR,fa;q=0.9,en;q=0.8")
                .header("Referer", "https://radio.iranseda.ir/")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return found
                val html = resp.body?.string().orEmpty()
                fun addFound(raw: String) {
                    val u = raw.trim().replace("&amp;", "&")
                    if (found.none { it.equals(u, ignoreCase = true) }) found.add(u)
                }
                ogVideoRegex1.findAll(html).forEach { addFound(it.groupValues[1]) }
                ogVideoRegex2.findAll(html).forEach { addFound(it.groupValues[1]) }
                anyM3u8Regex.findAll(html).forEach { addFound(it.value) }
            }
        } catch (_: Throwable) {
        }
        return found
    }
}
