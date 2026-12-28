package tv.lobbycard

import android.graphics.*
import kotlin.math.*

/** One shared blur sample per row. Refraction only reads the pixels inside a badge. */
internal class BadgeGlass(
    private val target: Bitmap, private val style: BoxStyle, private val scale: Float,
    private val top: Float, closeUp: Boolean, private val ambient: Float? = null,
) {
    private val strength = style.strength / 100f
    private val tint = if (style.dark) Color.BLACK else Color.WHITE
    private val height = 157f * scale
    private val radius = if (style.radius == 25) 20f * scale else height * style.radius / 200
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val blur = when (style.finish) {
        BoxFinish.FROSTED -> 60f
        BoxFinish.GLASS -> 20f
        else -> 0f
    } * strength * if (closeUp) scale else 1f
    private val stripTop = if (closeUp) top - blur * 2 else 704f
    private val stripHeight = if (closeUp) height + blur * 4 else 360f
    private val strip = if (blur == 0f) null else Backdrop.frostedStrip(target, stripTop, stripHeight, blur)
    private val blurred = strip?.let { shader(it, 0f, stripTop, Backdrop.WIDTH.toFloat(), stripHeight) }

    private fun shader(bitmap: Bitmap, x: Float, y: Float, width: Float, height: Float) =
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(width / bitmap.width, height / bitmap.height)
                postTranslate(x, y)
            })
        }

    fun recycle() = strip?.recycle()

    fun draw(canvas: Canvas, x: Float, width: Float) {
        if (strength == 0f) return
        val rect = RectF(x, top, x + width, top + height)
        fun stroke(color: Int, opacity: Int, weight: Float) {
            val inset = weight * scale / 2
            rect.inset(inset, inset)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = weight * scale
            paint.color = color
            paint.alpha = (opacity * strength).roundToInt()
            val r = (radius - inset).coerceAtLeast(0f)
            canvas.drawRoundRect(rect, r, r, paint)
        }
        if (style.finish == BoxFinish.LIQUID) {
            val factor = target.width.toFloat() / Backdrop.WIDTH
            val w = (width * factor).roundToInt()
            val h = (height * factor).roundToInt()
            val pixels = IntArray(w * h)
            target.getPixels(pixels, 0, w, (x * factor).roundToInt(), (top * factor).roundToInt(), w, h)
            val lens = Bitmap.createBitmap(
                liquidGlass(pixels, w, h, radius * factor, strength, style.dark, ambient),
                w, h, Bitmap.Config.ARGB_8888)
            paint.style = Paint.Style.FILL
            // Strength is already baked into the lens. Discard the previous badge's rim alpha.
            paint.alpha = 255
            paint.shader = shader(lens, x, top, width, height)
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.shader = null
            lens.recycle()
            stroke(Color.WHITE, 90, 1.5f)
            return
        }
        if (style.finish == BoxFinish.OUTLINE) return stroke(tint, 255, 4f)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        if (blurred != null) {
            paint.shader = blurred
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.shader = null
        }
        val opacity = when (style.finish) {
            BoxFinish.FROSTED -> 76
            BoxFinish.GLASS -> 54
            BoxFinish.CLEAR -> 24
            else -> 0
        }
        paint.color = tint
        paint.alpha = (opacity * strength * if (style.dark) 2 else 1).roundToInt()
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (style.finish == BoxFinish.FROSTED) return
        paint.color = Color.WHITE
        val peak = when (style.finish) {
            BoxFinish.GLASS -> 72
            BoxFinish.CLEAR -> 24
            else -> 0
        }
        paint.shader = LinearGradient(0f, top, 0f, top + height * .52f,
            Color.argb((peak * strength).roundToInt(), 255, 255, 255), 0x00ffffff, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        stroke(Color.WHITE, 140, 2f)
    }
}

/** Refract and light the backdrop like a small lens. Keep in step with _liquid_glass on the server. */
internal fun liquidGlass(pixels: IntArray, w: Int, h: Int, radius: Float, strength: Float,
                         dark: Boolean, ambient: Float? = null): IntArray {
    if (strength == 0f) return pixels.copyOf()
    val bevelHeight = .22f * h
    val sampled = refract(pixels, w, h, radius, strength)
    val mean = ambient ?: run {
        var luminance = 0f
        for (pixel in sampled) luminance += .2126f * ((pixel shr 16) and 255) +
            .7152f * ((pixel shr 8) and 255) + .0722f * (pixel and 255)
        luminance / (w * h * 255f)
    }
    val opacity = (44f * strength * if (dark) (.70f + .60f * mean) * 2f else 1.15f - .50f * mean)
    val alpha = opacity.coerceIn(0f, 255f) / 255f
    val tint = if (dark) 0 else 255
    for (i in sampled.indices) {
        val pixel = sampled[i]
        fun channel(bits: Int): Int {
            val value = (pixel ushr bits) and 255
            return (value + (tint - value) * alpha).roundToInt().coerceIn(0, 255)
        }
        sampled[i] = (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
    for (y in 0 until h) {
        val dy = y + .5f - h / 2f
        val qy = abs(dy) - (h / 2f - radius)
        for (x in 0 until w) {
            val dx = x + .5f - w / 2f
            val qx = abs(dx) - (w / 2f - radius)
            val ax = max(qx, 0f)
            val ay = max(qy, 0f)
            val arc = sqrt(ax * ax + ay * ay)
            val depth = max(0f, radius - arc - min(max(qx, qy), 0f))
            if (depth >= bevelHeight) continue
            val nx = sign(dx) * if (arc > 0f) ax / arc else if (qx > qy) 1f else 0f
            val ny = sign(dy) * if (arc > 0f) ay / arc else if (qy >= qx) 1f else 0f
            val edge = 1f - depth / bevelHeight
            val bevel = edge * edge
            val index = y * w + x
            val pixel = sampled[index]
            val local = (.2126f * ((pixel shr 16) and 255) +
                .7152f * ((pixel shr 8) and 255) + .0722f * (pixel and 255)) / 255f
            val dot = -.6f * nx - .8f * ny
            val front = max(dot, 0f).let { it * it }
            val back = max(-dot, 0f).let { it * it }
            val shade = (strength * bevel * (.06f + .24f * back) * (.45f + .55f * local)).coerceIn(0f, 1f)
            val rim = max(0f, 1f - depth / (.043f * h))
            val shine = (strength * (rim * (.16f + .78f * front + .18f * back) +
                bevel * (.06f + .14f * front))).coerceIn(0f, 1f)
            fun channel(bits: Int): Int {
                val value = ((pixel ushr bits) and 255) * (1f - shade)
                return (value + (255f - value) * shine).roundToInt().coerceIn(0, 255)
            }
            sampled[index] = (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
    val rows = (h * .52f).roundToInt()
    val peak = 50f * strength * (1.15f - .45f * mean)
    for (y in 0 until rows) {
        val t = if (rows > 1) y / (rows - 1f) else 0f
        val fade = (peak * (1f - t) / 255f).coerceIn(0f, 1f)
        for (x in 0 until w) {
            val index = y * w + x
            val pixel = sampled[index]
            fun channel(bits: Int): Int {
                val value = (pixel ushr bits) and 255
                return (value + (255 - value) * fade).roundToInt().coerceIn(0, 255)
            }
            sampled[index] = (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
    return sampled
}

/** Mean luminance of the backdrop behind a whole row, so every box adapts together. */
internal fun backdropMean(bitmap: Bitmap, left: Int, top: Int, width: Int, height: Int): Float? {
    if (width <= 0 || height <= 0 || bitmap.width <= 0 || bitmap.height <= 0) return null
    val x = left.coerceIn(0, bitmap.width - 1)
    val y = top.coerceIn(0, bitmap.height - 1)
    val w = width.coerceAtMost(bitmap.width - x)
    val h = height.coerceAtMost(bitmap.height - y)
    if (w <= 0 || h <= 0) return null
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, x, y, w, h)
    var luminance = 0f
    for (pixel in pixels) luminance += .2126f * ((pixel shr 16) and 255) +
        .7152f * ((pixel shr 8) and 255) + .0722f * (pixel and 255)
    return luminance / (w * h * 255f)
}

/** Bend the background inward at the rounded rim and leave the center untouched. */
internal fun refract(pixels: IntArray, w: Int, h: Int, radius: Float, strength: Float): IntArray {
    val result = pixels.copyOf()
    if (strength == 0f) return result
    val bevelHeight = .22f * h
    for (y in 0 until h) {
        val dy = y + .5f - h / 2f
        val qy = abs(dy) - (h / 2f - radius)
        for (x in 0 until w) {
            val dx = x + .5f - w / 2f
            val qx = abs(dx) - (w / 2f - radius)
            val ax = max(qx, 0f)
            val ay = max(qy, 0f)
            val arc = sqrt(ax * ax + ay * ay)
            val depth = max(0f, radius - arc - min(max(qx, qy), 0f))
            if (depth >= bevelHeight) continue
            val nx = sign(dx) * if (arc > 0f) ax / arc else if (qx > qy) 1f else 0f
            val ny = sign(dy) * if (arc > 0f) ay / arc else if (qy >= qx) 1f else 0f
            val edge = 1f - depth / bevelHeight
            val bevel = edge * edge
            val bend = .19f * h * strength * (.72f * bevel + .28f * bevel * bevel)
            val sx = (x - (nx * bend).roundToInt()).coerceIn(0, w - 1)
            val sy = (y - (ny * bend).roundToInt()).coerceIn(0, h - 1)
            result[y * w + x] = pixels[sy * w + sx]
        }
    }
    return result
}
