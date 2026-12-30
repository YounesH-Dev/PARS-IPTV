package com.parsiptv.app.epg

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class EpgProgram(
    val title: String,
    val startMillis: Long,
    val endMillis: Long,
    val description: String = ""
) {
    fun isNow(nowMillis: Long = System.currentTimeMillis()): Boolean {
        return nowMillis in startMillis until endMillis
    }

    fun formattedTimeRange(): String {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        return "${toPersianDigits(fmt.format(Date(startMillis)))} تا ${toPersianDigits(fmt.format(Date(endMillis)))}"
    }

    companion object {
        fun toPersianDigits(input: String): String {
            val digits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
            return buildString(input.length) {
                for (ch in input) {
                    if (ch in '0'..'9') append(digits[ch - '0']) else append(ch)
                }
            }
        }
    }
}

data class ChannelEpg(
    val tvgId: String,
    val programs: List<EpgProgram>,
    val sourceLabel: String,
    val fetchedAtMillis: Long = System.currentTimeMillis()
) {
    fun currentProgram(nowMillis: Long = System.currentTimeMillis()): EpgProgram? {
        return programs.firstOrNull { it.isNow(nowMillis) }
    }

    fun nextProgram(nowMillis: Long = System.currentTimeMillis()): EpgProgram? {
        return programs.firstOrNull { it.startMillis >= nowMillis }
    }
}
