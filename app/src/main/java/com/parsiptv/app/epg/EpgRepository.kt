package com.parsiptv.app.epg

import android.content.Context
import android.text.Html
import android.util.Xml
import com.parsiptv.app.ParsIptvApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * EPG provider dedicated to the 4 requested Persian news channels:
 * - IranInternational.uk (live schedule from iranintl.com/live + XMLTV support)
 * - BBCPersian.uk (XMLTV feed from open-epg.com UK guide + custom XMLTV support)
 * - VOAPersian.us (official schedule page ir.voanews.com/schedule/tv/478 + XMLTV support)
 * - SimayeAzadi.uk (custom XMLTV support when provided; no public live API exists)
 */
object EpgRepository {

    const val ID_IRAN_INTL = "IranInternational.uk"
    const val ID_BBC_PERSIAN = "BBCPersian.uk"
    const val ID_VOA_PERSIAN = "VOAPersian.us"
    const val ID_SIMAYE_AZADI = "SimayeAzadi.uk"

    val SUPPORTED_TVG_IDS: Set<String> = setOf(
        ID_IRAN_INTL,
        ID_BBC_PERSIAN,
        ID_VOA_PERSIAN,
        ID_SIMAYE_AZADI
    )

    private const val PREFS_NAME = "pars_iptv_prefs"
    private const val KEY_CUSTOM_XMLTV_URL = "custom_xmltv_url"
    private const val CACHE_TTL_MS = 30 * 60 * 1000L

    private const val URL_IRAN_INTL_LIVE = "https://www.iranintl.com/live"
    private const val URL_VOA_SCHEDULE = "https://ir.voanews.com/schedule/tv/478"
    private const val URL_OPEN_EPG_UK = "https://www.open-epg.com/files/unitedkingdom.xml.gz"

    private val cache = ConcurrentHashMap<String, ChannelEpg>()

    fun isSupported(tvgId: String): Boolean = tvgId in SUPPORTED_TVG_IDS

    fun getCustomXmltvUrl(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_CUSTOM_XMLTV_URL, "").orEmpty().trim()
    }

    fun setCustomXmltvUrl(context: Context, url: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CUSTOM_XMLTV_URL, url.trim()).apply()
        cache.clear()
    }

    fun getCached(tvgId: String): ChannelEpg? {
        val item = cache[tvgId] ?: return null
        return if (System.currentTimeMillis() - item.fetchedAtMillis < CACHE_TTL_MS) item else null
    }

    suspend fun getEpgForChannel(
        context: Context,
        tvgId: String,
        forceRefresh: Boolean = false
    ): ChannelEpg? = withContext(Dispatchers.IO) {
        if (!isSupported(tvgId)) return@withContext null

        if (!forceRefresh) {
            getCached(tvgId)?.let { return@withContext it }
        }

        // 1. If user configured a custom XMLTV URL, try it first for all 4 channels
        val customUrl = getCustomXmltvUrl(context)
        if (customUrl.isNotEmpty()) {
            val fromCustom = fetchFromXmltvUrl(customUrl, setOf(tvgId), "منبع XMLTV دلخواه")[tvgId]
            if (fromCustom != null && fromCustom.programs.isNotEmpty()) {
                cache[tvgId] = fromCustom
                return@withContext fromCustom
            }
        }

        // 2. Built-in live source per channel
        val fetched: ChannelEpg? = when (tvgId) {
            ID_IRAN_INTL -> fetchIranInternationalEpg()
            ID_VOA_PERSIAN -> fetchVoaPersianEpg()
            ID_BBC_PERSIAN -> fetchFromXmltvUrl(
                URL_OPEN_EPG_UK,
                setOf(ID_BBC_PERSIAN),
                "Open-EPG UK"
            )[ID_BBC_PERSIAN]
            ID_SIMAYE_AZADI -> ChannelEpg(
                tvgId = ID_SIMAYE_AZADI,
                programs = emptyList(),
                sourceLabel = "منبع EPG زنده عمومی ندارد"
            )
            else -> null
        }

        val finalResult = fetched ?: ChannelEpg(
            tvgId = tvgId,
            programs = emptyList(),
            sourceLabel = "در دسترس نیست"
        )
        cache[tvgId] = finalResult
        finalResult
    }

    suspend fun prefetchSupportedChannels(context: Context): Map<String, ChannelEpg> =
        withContext(Dispatchers.IO) {
            val out = mutableMapOf<String, ChannelEpg>()
            val customUrl = getCustomXmltvUrl(context)
            if (customUrl.isNotEmpty()) {
                val parsed = fetchFromXmltvUrl(customUrl, SUPPORTED_TVG_IDS, "منبع XMLTV دلخواه")
                parsed.forEach { (id, epg) ->
                    if (epg.programs.isNotEmpty()) {
                        cache[id] = epg
                        out[id] = epg
                    }
                }
            }

            if (ID_IRAN_INTL !in out) {
                getEpgForChannel(context, ID_IRAN_INTL)?.let { out[ID_IRAN_INTL] = it }
            }
            if (ID_VOA_PERSIAN !in out) {
                getEpgForChannel(context, ID_VOA_PERSIAN)?.let { out[ID_VOA_PERSIAN] = it }
            }
            if (ID_BBC_PERSIAN !in out) {
                getEpgForChannel(context, ID_BBC_PERSIAN)?.let { out[ID_BBC_PERSIAN] = it }
            }
            out
        }

    private fun fetchIranInternationalEpg(): ChannelEpg? {
        return try {
            val html = downloadText(URL_IRAN_INTL_LIVE) ?: return null
            val plain = stripHtmlToLines(html)
            val startIdx = plain.indexOfFirst { it.contains("جدول پخش") }
            val slice = if (startIdx != -1) plain.drop(startIdx + 1) else plain

            val timeRegex = Regex("^([0-9۰-۹]{1,2}:[0-9۰-۹]{2})\\s*(.*)$")
            val rawEntries = mutableListOf<Pair<String, String>>()

            var i = 0
            while (i < slice.size && rawEntries.size < 60) {
                val line = slice[i]
                if (line.contains("پخش زنده و سایر برنامه‌های") || line.contains("کلیه حقوق")) {
                    break
                }
                val match = timeRegex.matchEntire(line)
                if (match != null) {
                    val timeStr = normalizeDigits(match.groupValues[1])
                    var title = match.groupValues[2].trim()
                    if (title.isEmpty() && i + 1 < slice.size) {
                        val nextLine = slice[i + 1].trim()
                        if (!timeRegex.matches(nextLine) && nextLine.length in 2..90) {
                            title = nextLine
                            i++
                        }
                    }
                    if (title.isNotEmpty()) {
                        rawEntries.add(timeStr to title)
                    }
                }
                i++
            }

            if (rawEntries.isEmpty()) return null
            val programs = buildProgramsFromTehranTimes(rawEntries)
            ChannelEpg(
                tvgId = ID_IRAN_INTL,
                programs = programs,
                sourceLabel = "وب‌سایت رسمی ایران‌اینترنشنال"
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun fetchVoaPersianEpg(): ChannelEpg? {
        return try {
            val html = downloadText(URL_VOA_SCHEDULE) ?: return null
            val plain = stripHtmlToLines(html)
            val timeRegex = Regex("^([0-9۰-۹]{1,2}:[0-9۰-۹]{2})(?:\\s*[-–تا]+\\s*([0-9۰-۹]{1,2}:[0-9۰-۹]{2}))?\\s*(.*)$")
            val rawEntries = mutableListOf<Pair<String, String>>()

            var i = 0
            while (i < plain.size && rawEntries.size < 40) {
                val line = plain[i]
                val match = timeRegex.matchEntire(line)
                if (match != null) {
                    val timeStr = normalizeDigits(match.groupValues[1])
                    var title = match.groupValues[3].trim()
                    if (title.isEmpty() && i + 1 < plain.size) {
                        val nextLine = plain[i + 1].trim()
                        if (!timeRegex.matches(nextLine) && nextLine.length in 2..100) {
                            title = nextLine
                            i++
                        }
                    }
                    if (title.isNotEmpty() && !title.contains("تقویم")) {
                        rawEntries.add(timeStr to title)
                    }
                }
                i++
            }

            if (rawEntries.isEmpty()) return null
            val programs = buildProgramsFromTehranTimes(rawEntries)
            ChannelEpg(
                tvgId = ID_VOA_PERSIAN,
                programs = programs,
                sourceLabel = "وب‌سایت رسمی صدای آمریکا"
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildProgramsFromTehranTimes(entries: List<Pair<String, String>>): List<EpgProgram> {
        val tehranTz = TimeZone.getTimeZone("Asia/Tehran")
        val baseCal = Calendar.getInstance(tehranTz).apply {
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val starts = mutableListOf<Pair<Long, String>>()
        var dayOffset = 0
        var prevMinutes = -1

        for ((timeStr, title) in entries) {
            val parts = timeStr.split(":")
            val hour = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val minute = parts.getOrNull(1)?.toIntOrNull() ?: continue
            if (hour !in 0..23 || minute !in 0..59) continue

            val totalMinutes = hour * 60 + minute
            if (prevMinutes != -1 && totalMinutes < prevMinutes) {
                dayOffset += 1
            }
            prevMinutes = totalMinutes

            val cal = (baseCal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, dayOffset)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
            }
            starts.add(cal.timeInMillis to title)
        }

        val programs = mutableListOf<EpgProgram>()
        for (idx in starts.indices) {
            val (startMs, title) = starts[idx]
            val endMs = if (idx + 1 < starts.size) {
                starts[idx + 1].first
            } else {
                startMs + 60 * 60 * 1000L
            }
            if (endMs > startMs) {
                programs.add(EpgProgram(title = title, startMillis = startMs, endMillis = endMs))
            }
        }
        return programs
    }

    private fun fetchFromXmltvUrl(
        url: String,
        targetTvgIds: Set<String>,
        sourceLabel: String
    ): Map<String, ChannelEpg> {
        return try {
            val req = Request.Builder().url(url).build()
            ParsIptvApp.sharedOkHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyMap()
                val bodyStream = resp.body?.byteStream() ?: return emptyMap()
                val isGzip = url.endsWith(".gz", ignoreCase = true) ||
                    resp.header("Content-Encoding").equals("gzip", ignoreCase = true)
                val input: InputStream = if (isGzip) GZIPInputStream(bodyStream) else bodyStream
                input.use { stream ->
                    parseXmltvStream(stream, targetTvgIds, sourceLabel)
                }
            }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    private fun parseXmltvStream(
        inputStream: InputStream,
        targetTvgIds: Set<String>,
        sourceLabel: String
    ): Map<String, ChannelEpg> {
        val aliasKeywords = mapOf(
            ID_IRAN_INTL to listOf("iraninternational", "iran international", "ایران اینترنشنال"),
            ID_BBC_PERSIAN to listOf("bbcpersian", "bbc persian", "بی‌بی‌سی فارسی", "بی بی سی فارسی"),
            ID_VOA_PERSIAN to listOf("voapersian", "voa persian", "voa farsi", "صدای آمریکا"),
            ID_SIMAYE_AZADI to listOf("simayeazadi", "simaye azadi", "iranntv", "سیمای آزادی")
        )

        val xmlChannelIdToTarget = mutableMapOf<String, String>()
        val collected = mutableMapOf<String, MutableList<EpgProgram>>()
        val now = System.currentTimeMillis()
        val windowStart = now - 6 * 60 * 60 * 1000L
        val windowEnd = now + 30 * 60 * 60 * 1000L

        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(inputStream, "UTF-8")

        var eventType = parser.eventType
        var currentChannelTagId: String? = null
        var currentProgTargetId: String? = null
        var currentProgStart: Long = 0L
        var currentProgEnd: Long = 0L
        var currentProgTitle = ""
        var currentProgDesc = ""

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "channel" -> {
                            val chId = parser.getAttributeValue(null, "id").orEmpty()
                            currentChannelTagId = chId
                            val lowerId = chId.lowercase(Locale.ROOT)
                            for (target in targetTvgIds) {
                                if (chId.equals(target, ignoreCase = true) ||
                                    aliasKeywords[target].orEmpty().any { lowerId.contains(it) }
                                ) {
                                    xmlChannelIdToTarget[chId] = target
                                }
                            }
                        }
                        "display-name" -> {
                            val chId = currentChannelTagId
                            if (chId != null && chId !in xmlChannelIdToTarget) {
                                val text = safeNextText(parser).lowercase(Locale.ROOT)
                                for (target in targetTvgIds) {
                                    if (aliasKeywords[target].orEmpty().any { text.contains(it) }) {
                                        xmlChannelIdToTarget[chId] = target
                                    }
                                }
                            }
                        }
                        "programme" -> {
                            val chId = parser.getAttributeValue(null, "channel").orEmpty()
                            val matchedTarget = xmlChannelIdToTarget[chId]
                                ?: targetTvgIds.firstOrNull { it.equals(chId, ignoreCase = true) }
                            if (matchedTarget != null) {
                                val startMs = parseXmltvTime(parser.getAttributeValue(null, "start"))
                                val endMs = parseXmltvTime(parser.getAttributeValue(null, "stop"))
                                if (startMs != null && endMs != null && endMs >= windowStart && startMs <= windowEnd) {
                                    currentProgTargetId = matchedTarget
                                    currentProgStart = startMs
                                    currentProgEnd = endMs
                                    currentProgTitle = ""
                                    currentProgDesc = ""
                                } else {
                                    currentProgTargetId = null
                                }
                            } else {
                                currentProgTargetId = null
                            }
                        }
                        "title" -> {
                            if (currentProgTargetId != null && currentProgTitle.isEmpty()) {
                                currentProgTitle = safeNextText(parser).trim()
                            }
                        }
                        "desc" -> {
                            if (currentProgTargetId != null && currentProgDesc.isEmpty()) {
                                currentProgDesc = safeNextText(parser).trim()
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "channel" -> currentChannelTagId = null
                        "programme" -> {
                            val target = currentProgTargetId
                            if (target != null && currentProgTitle.isNotEmpty()) {
                                collected.getOrPut(target) { mutableListOf() }.add(
                                    EpgProgram(
                                        title = currentProgTitle,
                                        startMillis = currentProgStart,
                                        endMillis = currentProgEnd,
                                        description = currentProgDesc
                                    )
                                )
                            }
                            currentProgTargetId = null
                        }
                    }
                }
            }
            eventType = parser.next()
        }

        return collected.mapValues { (tvgId, progs) ->
            ChannelEpg(
                tvgId = tvgId,
                programs = progs.sortedBy { it.startMillis },
                sourceLabel = sourceLabel
            )
        }
    }

    private fun safeNextText(parser: XmlPullParser): String {
        return try {
            parser.nextText().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun parseXmltvTime(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
        val formats = listOf(
            "yyyyMMddHHmmss Z",
            "yyyyMMddHHmmssZ",
            "yyyyMMddHHmmss"
        )
        for (pattern in formats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    if (!pattern.contains("Z")) {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                }
                val parsed = sdf.parse(cleaned)
                if (parsed != null) return parsed.time
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun downloadText(url: String): String? {
        val req = Request.Builder().url(url).build()
        return ParsIptvApp.sharedOkHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string()
        }
    }

    private fun stripHtmlToLines(html: String): List<String> {
        val noScripts = html
            .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<(br|p|div|li|tr|td|th|h[1-6]|span)[^>]*>", RegexOption.IGNORE_CASE), "\n")
        val text = Html.fromHtml(noScripts, Html.FROM_HTML_MODE_LEGACY).toString()
        return text.lines()
            .map { it.replace('\u00A0', ' ').trim() }
            .filter { it.isNotEmpty() }
    }

    private fun normalizeDigits(input: String): String {
        return buildString(input.length) {
            for (ch in input) {
                when (ch) {
                    in '۰'..'۹' -> append(('0'.code + (ch.code - '۰'.code)).toChar())
                    in '٠'..'٩' -> append(('0'.code + (ch.code - '٠'.code)).toChar())
                    else -> append(ch)
                }
            }
        }
    }
}
