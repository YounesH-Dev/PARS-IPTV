package com.parsiptv.app.data

import android.content.Context
import com.parsiptv.app.model.Channel

object M3uParser {

    private const val PLAYLIST_ASSET_NAME = "IR_IPTV_final.m3u"
    private val attrRegex = Regex("([a-zA-Z0-9_-]+)=\"([^\"]*)\"")

    @Volatile
    private var cachedChannels: List<Channel>? = null

    fun loadChannels(context: Context): List<Channel> {
        cachedChannels?.let { return it }

        val result = mutableListOf<Channel>()
        val lines = context.assets.open(PLAYLIST_ASSET_NAME)
            .bufferedReader(Charsets.UTF_8)
            .useLines { it.map { line -> line.trim() }.toList() }

        var pendingExtInf: String? = null
        var index = 1

        for (line in lines) {
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    pendingExtInf = line
                }
                !line.startsWith("#") && pendingExtInf != null -> {
                    val extInf = pendingExtInf
                    val attrs = mutableMapOf<String, String>()
                    attrRegex.findAll(extInf).forEach { match ->
                        attrs[match.groupValues[1]] = match.groupValues[2]
                    }

                    val commaIndex = extInf.lastIndexOf(',')
                    val titleAfterComma = if (commaIndex != -1 && commaIndex + 1 < extInf.length) {
                        extInf.substring(commaIndex + 1).trim()
                    } else {
                        ""
                    }

                    val channelName = titleAfterComma.ifEmpty {
                        attrs["tvg-name"].orEmpty().ifEmpty { "شبکه $index" }
                    }

                    result.add(
                        Channel(
                            number = index++,
                            tvgId = attrs["tvg-id"].orEmpty(),
                            name = channelName,
                            logoUrl = attrs["tvg-logo"].orEmpty(),
                            group = attrs["group-title"].orEmpty().ifEmpty { "سایر" },
                            streamUrl = line
                        )
                    )
                    pendingExtInf = null
                }
            }
        }

        cachedChannels = result
        return result
    }
}
