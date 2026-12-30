package com.parsiptv.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.parsiptv.app.model.Channel

object LogoBadgeGenerator {

    private val cache = LruCache<String, Bitmap>(120)
    private val tokenRegex = Regex("\\b(670|T2|AFN|PMC|AI)\\b", RegexOption.IGNORE_CASE)
    private val engRegex = Regex("[A-Za-z]+")
    private val digitRegex = Regex("[1-9]")

    fun getDrawable(context: Context, channel: Channel): Drawable {
        val key = "${channel.mediaSection}|${channel.group}|${channel.name}"
        val bmp = cache.get(key) ?: createBitmap(channel.name, channel.group, channel.isRadio).also {
            cache.put(key, it)
        }
        return BitmapDrawable(context.resources, bmp)
    }

    private fun createBitmap(name: String, group: String, isRadio: Boolean): Bitmap {
        val size = 160
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val (c1, c2) = pickPalette(name, group, isRadio)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                c1, c2, Shader.TileMode.CLAMP
            )
        }
        val rect = RectF(6f, 6f, size - 6f, size - 6f)
        canvas.drawRoundRect(rect, 30f, 30f, bgPaint)

        // Subtle top-left gloss highlight
        val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(38, 255, 255, 255)
        }
        canvas.drawCircle(size * 0.25f, size * 0.14f, size * 0.40f, glossPaint)

        // Crisp subtle border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(75, 255, 255, 255)
        }
        canvas.drawRoundRect(rect, 30f, 30f, borderPaint)

        if (isRadio) {
            drawRadioEmblem(canvas, size, name)
        } else {
            drawTvEmblem(canvas, size, name)
        }

        return bmp
    }

    private fun drawRadioEmblem(canvas: Canvas, size: Int, name: String) {
        val cx = size * 0.5f
        val cy = size * 0.42f

        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }

        canvas.drawCircle(cx, cy, 10f, fill)
        for (r in floatArrayOf(24f, 40f)) {
            val arcRect = RectF(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(arcRect, -42f, 84f, false, stroke)
            canvas.drawArc(arcRect, 138f, 84f, false, stroke)
        }
        canvas.drawLine(cx, cy + 10f, cx, cy + 34f, stroke)

        val badge = extractShortBadge(name, "FM")
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(105, 0, 0, 0)
        }
        canvas.drawRoundRect(RectF(28f, 104f, size - 28f, 138f), 14f, 14f, pillPaint)

        val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 23f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(badge, cx, 129f, txtPaint)
    }

    private fun drawTvEmblem(canvas: Canvas, size: Int, name: String) {
        val cx = size * 0.5f
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6.5f
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        canvas.drawRoundRect(RectF(28f, 28f, size - 28f, 94f), 14f, 14f, stroke)
        canvas.drawLine(cx - 18f, 104f, cx + 18f, 104f, stroke)

        val badge = extractShortBadge(name, "TV")
        val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 23f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(badge, cx, 136f, txtPaint)
    }

    private fun extractShortBadge(name: String, fallback: String): String {
        tokenRegex.find(name)?.let { return it.value.uppercase() }
        if (name.contains("نوستالژی")) {
            digitRegex.find(name)?.let { return "FM ${it.value}" }
        }
        for (m in engRegex.findAll(name)) {
            val w = m.value
            if (w.equals("Radio", ignoreCase = true) || w.equals("Persian", ignoreCase = true)) continue
            return if (w.length <= 4) w.uppercase() else w.substring(0, 3).uppercase()
        }
        return fallback
    }

    private fun pickPalette(name: String, group: String, isRadio: Boolean): Pair<Int, Int> {
        if (isRadio) {
            if (group.contains("خبری")) return Color.parseColor("#0284C7") to Color.parseColor("#1E3A8A")
            if (group.contains("گفتگو")) return Color.parseColor("#E11D48") to Color.parseColor("#881337")
            if (group.contains("موسیقی")) return Color.parseColor("#9333EA") to Color.parseColor("#4C1D95")
            if (group.contains("نوستالژی")) return Color.parseColor("#D97706") to Color.parseColor("#78350F")
            if (group.contains("فرهنگی")) return Color.parseColor("#059669") to Color.parseColor("#064E3B")
        }
        val palettes = arrayOf(
            "#0EA5E9" to "#1D4ED8",
            "#8B5CF6" to "#5B21B6",
            "#EC4899" to "#9D174D",
            "#10B981" to "#047857",
            "#F59E0B" to "#B45309"
        )
        val idx = (name.hashCode() and 0x7fffffff) % palettes.size
        val (a, b) = palettes[idx]
        return Color.parseColor(a) to Color.parseColor(b)
    }
}
