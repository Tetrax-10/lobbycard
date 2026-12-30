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
import kotlin.math.roundToInt

internal enum class Resolution(val label: String, val width: Int, val height: Int) {
    UHD("4K", 3840, 2160), HD("1080p", 1920, 1080)
}

/** A dark average can also mean black lettering with brightly colored outlines. */
internal fun blackWordmark(pixels: IntArray): Boolean {
    var visible = 0
    var black = 0
    for (pixel in pixels) {
        if (pixel ushr 24 <= 30) continue
        visible++
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        val brightest = maxOf(r, g, b)
        if (brightest <= 65 && brightest - minOf(r, g, b) <= 12) black++
    }
    return visible > 0 && black * 100 >= visible * 99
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
        if (opaque) for (i in pixels.indices) {
            val c = pixels[i]
            if (abs(Color.red(c) - Color.red(corner)) < 30 &&
                abs(Color.green(c) - Color.green(corner)) < 30 && abs(Color.blue(c) - Color.blue(corner)) < 30) {
                pixels[i] = 0
            }
        }
        val whiten = blackWordmark(pixels)
        if (whiten) for (i in pixels.indices) pixels[i] = pixels[i] or 0xffffff
        if (opaque || whiten) logo.setPixels(pixels, 0, w, 0, 0, w, h)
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
            "revenue" -> {
                canvas.drawCircle(x, y, 35f, pen)
                val dollar = text(medium, 46, Color.WHITE)
                canvas.drawText("$", x-dollar.measureText("$")/2, y+16, dollar)
            }
        }
    }

    private fun details(canvas: Canvas, film: Film, rows: List<Badge>, target: Bitmap, look: Look,
                        closeUp: Boolean = false): Float {
        val meta = text(light, 60)
        var x = left
        fun segment(value: String, face: Typeface = light) {
            meta.typeface = face
            canvas.drawText(value, x, 756f, meta)
            x += meta.measureText(value)
        }
        if (!closeUp && film.director.isNotBlank()) {
            segment(if (film.movie) "Director : " else "Creator : ")
            segment(film.director, italic)
            segment(" • ")
        }
        if (!closeUp) segment(listOf(film.year, film.duration).filter { it.isNotBlank() }.joinToString(" • "))
        if (rows.isEmpty()) return 813f
        val (providers, badges) = rows.partition { it.icon == "provider" }
        val options = look.availability
        val logos = providers.take(options.limit).mapNotNull { badge ->
            film.providerLogos[badge.logo]?.let { runCatching { decode(it, 65536) }.getOrNull() }
        }
        if (badges.isEmpty() && logos.isEmpty()) return 813f
        val score = text(medium, 60, Color.WHITE)
        val compact = badges.size > 6
        val ratings = badges.any { ratingKey(it.icon) != null }
        val showNames = !ratings || look.ratingLabels
        val baseSize = if (compact) 36 else 42
        val nameSize = Math.round(baseSize * look.ratingLabelSize / 100f)
        val label = text(light, nameSize)
        // Center both lines together, allowing for the label's cap height and score descenders.
        val offset = (nameSize - 42) * .375f
        val inset = if (compact) 115f else 165f
        val padding = if (compact) 24f else 44f
        val gap = if (compact) 16f else 32f
        val widths = badges.map {
            val nameWidth = if (showNames) label.measureText(it.label) else 0f
            inset + padding + maxOf(score.measureText(it.value), nameWidth)
        }
        // 104 px tiles, 20 px between logos and 27 px of glass at either end (4K).
        val serviceWidth = if (logos.isEmpty()) 0f else 54f + 104f * logos.size + 20f * (logos.size - 1)
        val between = when {
            logos.isEmpty() || badges.isEmpty() -> 0f
            options.divider -> 80f
            else -> gap
        }
        val naturalWidth = widths.sum() + gap * (badges.size - 1).coerceAtLeast(0) + serviceWidth + between
        val requested = if (closeUp) 4.5f else look.ratingSize / 100f
        val scale = min(requested, (Backdrop.WIDTH - 2 * left) / naturalWidth)
        score.textSize *= scale
        label.textSize *= scale
        val y = if (closeUp) (Backdrop.HEIGHT - 157f * scale) / 2 else 813f
        val startX = if (closeUp) (Backdrop.WIDTH - naturalWidth * scale) / 2 else left
        val ambient = if (look.boxStyle.finish == BoxFinish.LIQUID && look.boxStyle.strength > 0) {
            val factor = target.width.toFloat() / Backdrop.WIDTH
            backdropMean(target, (startX * factor).roundToInt(), (y * factor).roundToInt(),
                (naturalWidth * scale * factor).roundToInt(),
                (157f * scale * factor).roundToInt())
        } else null
        val glass = BadgeGlass(target, look.boxStyle, scale, y, closeUp, ambient)
        fun services() {
            if (logos.isEmpty()) return
            glass.draw(canvas, x, serviceWidth * scale)
            val tile = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val size = 104f * scale
            val top = y + 26.5f * scale
            for ((i, logo) in logos.withIndex()) {
                val start = x + (27f + i * 124f) * scale
                val factor = size / min(logo.width, logo.height)
                tile.shader = BitmapShader(logo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply {
                        setScale(factor, factor)
                        postTranslate(start + (size - logo.width * factor) / 2,
                            top + (size - logo.height * factor) / 2)
                    })
                }
                canvas.drawRoundRect(start, top, start + size, top + size, 19f * scale, 19f * scale, tile)
                logo.recycle()
            }
            x += serviceWidth * scale
        }
        fun separate() {
            if (between == 0f) return
            if (options.divider) {
                val center = x + between * scale / 2
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0x55ffffff
                    strokeWidth = 3f * scale
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawLine(center, y + 28f * scale, center, y + 129f * scale, stroke)
            }
            x += between * scale
        }
        x = startX
        if (options.servicesFirst) {
            services()
            separate()
        }
        for ((index, badge) in badges.withIndex()) {
            if (index > 0) x += gap * scale
            val image = if (ratings) icon(badge.logo) else null
            val width = widths[index] * scale
            glass.draw(canvas, x, width)
            if (!ratings && image == null) {
                canvas.save()
                canvas.translate(x + (if (compact) 58f else 78.5f) * scale, y + 78.5f * scale)
                canvas.scale(scale, scale)
                releaseIcon(canvas, badge.icon, 0f, 0f)
                canvas.restore()
            } else if (image != null) {
                val factor = (if (compact) 34f else 40.5f) * scale / maxOf(image.width, image.height)
                val cx = x + (if (compact) 58f else 78.5f) * scale
                val cy = y + 78.5f * scale
                val dx = image.width * factor
                val dy = image.height * factor
                canvas.drawBitmap(image, null, RectF(cx - dx, cy - dy, cx + dx, cy + dy), imagePaint)
                image.recycle()
            }
            val baseline = if (showNames && badge.label.isNotEmpty()) 77f - offset else 100.5f
            canvas.drawText(badge.value, x + inset * scale, y + baseline * scale, score)
            if (showNames) canvas.drawText(badge.label, x + inset * scale, y + (129f + offset) * scale, label)
            x += width
        }
        if (!options.servicesFirst) {
            separate()
            services()
        }
        glass.recycle()
        return y + 157f * scale + 41f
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
        val top = details(canvas, film, badges, result, look)
        synopsis(canvas, film, top)
    }

    class Preview(val film: Film, val art: Bitmap, val logo: ByteArray? = null)

    fun preparePreview(catalog: Catalog, id: TitleId): Preview {
        val film = catalog.details(id)
        val art = decode(catalog.artwork(id.backdrop.ifEmpty { film.backdrop }), 1_500_000)
        return Preview(film, art, film.logo?.let { runCatching { catalog.artwork(it) }.getOrNull() })
    }

    fun preview(input: Preview, theme: Theme, look: Look, closeUp: Boolean = false): Bitmap {
        val result = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        Backdrop.draw(result, input.art, theme, look)
        if (!look.drawsInformation) return result
        if (closeUp) {
            val canvas = Canvas(result)
            canvas.scale(result.width.toFloat() / Backdrop.WIDTH, result.height.toFloat() / Backdrop.HEIGHT)
            val rows = look.orderBadges(input.film.movie, input.film.badges).ifEmpty { input.film.badges }
            details(canvas, input.film, rows.take(2), result, look, true)
        } else foreground(result, input.film, input.logo, look)
        return result
    }

    fun render(artwork: (String) -> ByteArray, film: Film, theme: Theme, output: File,
               size: Resolution = Resolution.UHD, look: Look = Look.DEFAULT) {
        val start = android.os.SystemClock.elapsedRealtime()
        val logoBytes = if (look.drawsInformation) film.logo?.let(artwork) else null
        val art = decode(artwork(film.backdrop), if (size == Resolution.HD) 3_000_000 else 9_000_000)
        val result = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        try {
            try { Backdrop.draw(result, art, theme, look) } finally { art.recycle() }
            if (look.drawsInformation) foreground(result, film, logoBytes, look)
            output.outputStream().use {
                if (!result.compress(Bitmap.CompressFormat.JPEG, 95, it)) throw IOException("Could not encode wallpaper.")
            }
            Log.d("Lobbycard", "${size.label} $theme, ${android.os.SystemClock.elapsedRealtime() - start} ms including artwork")
        } finally {
            result.recycle()
        }
    }
}
