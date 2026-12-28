package tv.lobbycard

import android.graphics.*
import kotlin.math.*

/** One shared blur sample per row. Refraction only reads the pixels inside a badge. */
internal class BadgeGlass(
    private val target: Bitmap, private val style: BoxStyle, private val scale: Float,
    private val top: Float, closeUp: Boolean,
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
            else -> 44
        }
        paint.color = tint
        paint.alpha = (opacity * strength * if (style.dark) 2 else 1).roundToInt()
        canvas.drawRoundRect(rect, radius, radius, paint)
        if (style.finish == BoxFinish.FROSTED) return
        paint.color = Color.WHITE
        if (style.finish == BoxFinish.LIQUID) {
            val factor = target.width.toFloat() / Backdrop.WIDTH
            val w = (width * factor).roundToInt()
            val h = (height * factor).roundToInt()
            val pixels = IntArray(w * h)
            target.getPixels(pixels, 0, w, (x * factor).roundToInt(), (top * factor).roundToInt(), w, h)
            val lens = Bitmap.createBitmap(refract(pixels, w, h, radius * factor, strength),
                w, h, Bitmap.Config.ARGB_8888)
            paint.shader = shader(lens, x, top, width, height)
            canvas.drawRoundRect(rect, radius, radius, paint)
            paint.shader = null
            lens.recycle()
        }
        val peak = when (style.finish) {
            BoxFinish.GLASS -> 72
            BoxFinish.CLEAR -> 24
            else -> 50
        }
        paint.shader = LinearGradient(0f, top, 0f, top + height * .52f,
            Color.argb((peak * strength).roundToInt(), 255, 255, 255), 0x00ffffff, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
        if (style.finish != BoxFinish.LIQUID) stroke(Color.WHITE, 140, 2f)
    }
}

/** Match the server's rounded edge normals, inward sampling and opposing highlights. */
internal fun refract(pixels: IntArray, w: Int, h: Int, radius: Float, strength: Float): IntArray {
    val result = pixels.copyOf()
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
            if (depth >= .21f * h) continue
            val nx = sign(dx) * if (arc > 0f) ax / arc else if (qx > qy) 1f else 0f
            val ny = sign(dy) * if (arc > 0f) ay / arc else if (qy >= qx) 1f else 0f
            val edge = 1f - depth / (.21f * h)
            val bevel = edge * edge
            val bend = .18f * h * strength * bevel
            val sx = (x - (nx * bend).roundToInt()).coerceIn(0, w - 1)
            val sy = (y - (ny * bend).roundToInt()).coerceIn(0, h - 1)
            val pixel = pixels[sy * w + sx]
            val dot = .64f * nx + .77f * ny
            val light = dot * dot
            val rim = max(0f, 1f - depth / (.037f * h))
            val shine = (strength * (rim * (.32f + .62f * light) + bevel * .18f * light)).coerceAtMost(1f)
            fun channel(bits: Int): Int {
                val value = (pixel ushr bits) and 255
                return value + ((255 - value) * shine).roundToInt()
            }
            result[y * w + x] = (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
    return result
}
