package tv.lobbycard

import android.content.Context
import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.min

internal enum class Resolution(val label: String, val width: Int, val height: Int) {
    UHD("4K", 3840, 2160), HD("1080p", 1920, 1080)
}

internal class Renderer(private val context: Context) {
    private val light = context.bundledFont(R.font.inter_light)
    private val italic = context.bundledFont(R.font.inter_light_italic)
    private val medium = context.bundledFont(R.font.inter_medium)
    private val serif = context.bundledFont(R.font.playfair_medium)
    private val ink = Color.rgb(200, 200, 200)
    private val left = 230f
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private fun text(face: Typeface, size: Int, tint: Int = ink) =
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = face
            textSize = size.toFloat()
            color = tint
        }

    private fun decode(bytes: ByteArray, maxPixels: Int, mutable: Boolean = false): Bitmap {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth !in 1..16384 || options.outHeight !in 1..16384) throw IOException("Invalid artwork.")
        options.inJustDecodeBounds = false
        options.inMutable = mutable
        options.inSampleSize = 1
        while (options.outWidth.toLong() * options.outHeight / options.inSampleSize / options.inSampleSize > maxPixels)
            options.inSampleSize *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw IOException("Unreadable artwork.")
    }

    private fun logo(canvas: Canvas, logo: Bitmap) {
        val w = logo.width
        val h = logo.height
        val pixels = IntArray(w * h)
        logo.getPixels(pixels, 0, w, 0, 0, w, h)
        val opaque = pixels.count { Color.alpha(it) == 255 } > pixels.size * .85
        val corner = pixels.first()
        var sum = 0.0
        var visible = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            if (opaque && abs(Color.red(c) - Color.red(corner)) < 30 &&
                abs(Color.green(c) - Color.green(corner)) < 30 && abs(Color.blue(c) - Color.blue(corner)) < 30) {
                pixels[i] = 0
            } else if (Color.alpha(c) > 30) {
                sum += .299 * Color.red(c) + .587 * Color.green(c) + .114 * Color.blue(c)
                visible++
            }
        }
        if (sum < visible * 80.0) for (i in pixels.indices) pixels[i] = pixels[i] or 0xffffff
        logo.setPixels(pixels, 0, w, 0, 0, w, h)
        val scale = min(1000f / w, 452f / h)
        canvas.drawBitmap(logo, null, RectF(left, 670 - h * scale, left + w * scale, 670f), imagePaint)
    }

    private fun icon(name: String): Bitmap? {
        if (!name.matches(Regex("[a-z0-9-]+"))) return null
        return try { context.assets.open("icons/$name.png").use { BitmapFactory.decodeStream(it) } }
        catch (_: IOException) { null }
    }

    private fun releaseIcon(canvas: Canvas, name: String, x: Float, y: Float) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (name == "clock") 0xffff965b.toInt() else Color.WHITE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.STROKE
        }
        when (name) {
            "calendar" -> {
                canvas.drawRoundRect(x-34, y-29, x+34, y+33, 8f, 8f, pen)
                canvas.drawLine(x-33, y-9, x+33, y-9, pen)
                for (dx in listOf(-17, 17)) canvas.drawLine(x+dx, y-36, x+dx, y-22, pen)
            }
            "ticket" -> {
                canvas.drawRoundRect(x-38, y-25, x+38, y+25, 7f, 7f, pen)
                for (dy in -23..23 step 14) canvas.drawLine(x+13, y+dy, x+13, y+dy+5, pen)
            }
            "clock" -> {
                canvas.drawCircle(x, y, 35f, pen)
                canvas.drawLine(x, y, x, y-21, pen)
                canvas.drawLine(x, y, x+15, y+10, pen)
            }
            "provider" -> {
                canvas.drawCircle(x, y, 35f, pen)
                canvas.drawLine(x-9, y-15, x+15, y, pen)
                canvas.drawLine(x+15, y, x-9, y+15, pen)
                canvas.drawLine(x-9, y+15, x-9, y-15, pen)
            }
            "revenue" -> {
                canvas.drawCircle(x, y, 35f, pen)
                val dollar = text(medium, 46, Color.WHITE)
                canvas.drawText("$", x-dollar.measureText("$")/2, y+16, dollar)
            }
        }
    }

    private fun details(canvas: Canvas, film: Film, rows: List<Badge>, strip: Bitmap?, look: Look): Float {
        val meta = text(light, 60)
        var x = left
        fun segment(value: String, face: Typeface = light) {
            meta.typeface = face
            canvas.drawText(value, x, 756f, meta)
            x += meta.measureText(value)
        }
        if (film.director.isNotBlank()) {
            segment(if (film.movie) "Director : " else "Creator : ")
            segment(film.director, italic)
            segment(" • ")
        }
        segment(listOf(film.year, film.duration).filter { it.isNotBlank() }.joinToString(" • "))
        if (strip == null) return 813f
        val badges = rows.map {
            if (it.icon == "provider" && !look.availability.names &&
                (it.logo in film.providerLogos || it.logo == "sample"))
                it.copy(value = it.label.substringBefore(" · "), label = it.label.substringAfter(" · ", ""))
            else it
        }
        val score = text(medium, 60, Color.WHITE)
        val compact = badges.size > 6
        val ratings = badges.any { ratingKey(it.icon) != null }
        val showNames = !ratings || look.ratingLabels
        val baseSize = if (compact) 36 else 42
        val nameSize = Math.round(baseSize * look.ratingLabelSize / 100f)
        val label = text(light, nameSize)
        val offset = (nameSize - baseSize) / 2f
        val inset = if (compact) 115f else 165f
        val padding = if (compact) 24f else 44f
        val gap = if (compact) 16f else 32f
        val widths = badges.map {
            val nameWidth = if (showNames) label.measureText(it.label) else 0f
            inset + padding + maxOf(score.measureText(it.value), nameWidth)
        }
        val naturalWidth = widths.sum() + gap * (badges.size - 1)
        val requested = look.ratingSize / 100f
        val scale = min(requested, (Backdrop.WIDTH - 2 * left) / naturalWidth)
        score.textSize *= scale
        label.textSize *= scale
        val panel = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(strip, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(Backdrop.WIDTH.toFloat() / strip.width, 360f / strip.height)
                    postTranslate(0f, 704f)
                })
            }
        }
        val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26ffffff }
        x = left
        for ((index, badge) in badges.withIndex()) {
            val image = when {
                ratings -> icon(badge.logo)
                badge.icon == "provider" -> film.providerLogos[badge.logo]?.let {
                    runCatching { decode(it, 65536) }.getOrNull()
                }
                else -> null
            }
            val width = widths[index] * scale
            val bounds = RectF(x, 813f, x + width, 813f + 157f * scale)
            val radius = 20f * scale
            canvas.drawRoundRect(bounds, radius, radius, panel)
            canvas.drawRoundRect(bounds, radius, radius, tint)
            if (!ratings && image == null) {
                canvas.save()
                canvas.translate(x + (if (compact) 58f else 78.5f) * scale, 813f + 78.5f * scale)
                canvas.scale(scale, scale)
                releaseIcon(canvas, badge.icon, 0f, 0f)
                canvas.restore()
            } else if (image != null) {
                val factor = (if (compact) 34f else 40.5f) * scale / maxOf(image.width, image.height)
                val cx = x + (if (compact) 58f else 78.5f) * scale
                val cy = 813f + 78.5f * scale
                val dx = image.width * factor
                val dy = image.height * factor
                canvas.drawBitmap(image, null, RectF(cx - dx, cy - dy, cx + dx, cy + dy), imagePaint)
                image.recycle()
            }
            val baseline = if (showNames && badge.label.isNotEmpty()) 82f - offset else 100.5f
            canvas.drawText(badge.value, x + inset * scale, 813f + baseline * scale, score)
            if (showNames) canvas.drawText(badge.label, x + inset * scale, 813f + (124f + offset) * scale, label)
            x += width + gap * scale
        }
        return 813f + 157f * scale + 41f
    }

    private fun lines(value: String, limit: Int): List<String> {
        val result = mutableListOf<String>()
        var line = ""
        for (word in value.trim().split(Regex("\\s+"))) {
            if (line.isNotEmpty() && line.length + 1 + word.length > limit) {
                result.add(line)
                line = ""
            }
            line = if (line.isEmpty()) word else "$line $word"
        }
        if (line.isNotEmpty()) result.add(line)
        return result
    }

    private fun synopsis(canvas: Canvas, film: Film, top: Float) {
        var y = top
        var count = 0
        if (film.tagline.isNotEmpty()) for (size in listOf(79, 65, 52)) {
            val title = text(serif, size)
            val lines = if (title.measureText(film.tagline) <= 1728) listOf(film.tagline) else lines(film.tagline, 55)
            if (lines.size > 2 || lines.any { title.measureText(it) > 1728 }) continue
            for (line in lines) {
                canvas.drawText(line, left, y - title.ascent(), title)
                y += (size * 1.25f).toInt()
            }
            count = lines.size
            y += 20
            break
        }
        val body = text(medium, 52)
        val rows = lines(film.overview, 80)
        val maxRows = 5 - count
        rows.take(maxRows).forEachIndexed { i, line ->
            val value = if (rows.size > maxRows && i == maxRows - 1) {
                line.take(body.breakText(line, true, 1728 - body.measureText("..."), null)) + "..."
            } else line
            canvas.drawText(value, left, y + 50, body)
            y += 62
        }
        val genre = text(light, 52)
        var x = left
        y += 90
        val cert = film.certification
        if (cert.isNotEmpty()) {
            val image = icon(cert.lowercase().replace(' ', '-'))
            if (image != null) {
                val width = 38f * image.width / image.height
                canvas.drawBitmap(image, null, RectF(x, y - 38, x + width, y), imagePaint)
                image.recycle()
                x += width
            } else {
                canvas.drawText(cert, x, y, genre)
                x += genre.measureText(cert)
            }
            if (film.genres.isNotEmpty()) {
                canvas.drawText(" • ", x, y, genre)
                x += genre.measureText(" • ")
            }
        }
        canvas.drawText(film.genres, x, y, genre)
    }

    private fun foreground(result: Bitmap, film: Film, logoBytes: ByteArray?, look: Look) {
        val canvas = Canvas(result)
        canvas.scale(result.width.toFloat() / Backdrop.WIDTH, result.height.toFloat() / Backdrop.HEIGHT)
        if (logoBytes != null) {
            val brand = decode(logoBytes, 2_000_000, true)
            try { logo(canvas, brand) } finally { brand.recycle() }
        } else {
            val face = text(serif, 124, Color.WHITE)
            canvas.drawText(TextUtils.ellipsize(film.title, face, 1800f, TextUtils.TruncateAt.END).toString(),
                left, 650f, face)
        }
        val badges = look.orderBadges(film.movie, film.badges)
        val strip = if (badges.isEmpty()) null else Backdrop.frostedStrip(result)
        val top = try { details(canvas, film, badges, strip, look) } finally { strip?.recycle() }
        synopsis(canvas, film, top)
    }

    class Preview(val film: Film, val art: Bitmap, val logo: ByteArray? = null)

    fun preparePreview(catalog: Catalog, id: TitleId): Preview {
        val film = catalog.details(id)
        val art = decode(catalog.artwork(film.backdrop), 1_500_000)
        return Preview(film, art, film.logo?.let { runCatching { catalog.artwork(it) }.getOrNull() })
    }

    fun preview(input: Preview, theme: Theme, look: Look): Bitmap {
        val result = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        Backdrop.draw(result, input.art, theme, look)
        foreground(result, input.film, input.logo, look)
        return result
    }

    fun render(artwork: (String) -> ByteArray, film: Film, theme: Theme, output: File,
               size: Resolution = Resolution.UHD, look: Look = Look.DEFAULT) {
        val start = android.os.SystemClock.elapsedRealtime()
        val logoBytes = film.logo?.let(artwork)
        val art = decode(artwork(film.backdrop), if (size == Resolution.HD) 3_000_000 else 9_000_000)
        val result = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            try { Backdrop.draw(result, art, theme, look) } finally { art.recycle() }
            foreground(result, film, logoBytes, look)
            output.outputStream().use {
                if (!result.compress(Bitmap.CompressFormat.JPEG, 95, it)) throw IOException("Could not encode wallpaper.")
            }
            Log.d("Lobbycard", "${size.label} $theme, ${android.os.SystemClock.elapsedRealtime() - start} ms including artwork")
        } finally {
            result.recycle()
        }
    }
}
