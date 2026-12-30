package tv.lobbycard

import android.graphics.*
import kotlin.math.*

/** Compose in the same 3840 × 2160 coordinates as the server. */
internal object Backdrop {
    const val WIDTH = 3840
    const val HEIGHT = 2160

    // Three box passes approximate a Gaussian at the reduced working resolution.
    private fun blur(data: IntArray, width: Int, height: Int, radius: Int) {
        val tmp = IntArray(data.size)
        val length = 2 * radius + 1
        fun pass(src: IntArray, dst: IntArray, w: Int, h: Int) {
            for (y in 0 until h) {
                val start = y * w
                var sum = 0
                for (d in -radius..radius) sum += src[start + d.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    dst[x * h + y] = sum / length
                    sum += src[start + min(w - 1, x + radius + 1)] - src[start + max(0, x - radius)]
                }
            }
        }
        repeat(3) {
            pass(data, tmp, width, height)
            pass(tmp, data, height, width)
        }
    }

    private fun thumbnail(source: Bitmap, w: Int, h: Int): IntArray {
        val small = Bitmap.createScaledBitmap(source, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== source) small.recycle()
        return pixels
    }

    // Sample only the badge strip, with padding for blur beyond the card edges.
    fun frostedStrip(target: Bitmap, top: Float, height: Float, strength: Float): Bitmap {
        val w = if (strength >= 20f) 512 else 960
        val h = (height * w / WIDTH).roundToInt()
        val radius = (strength * w / WIDTH).roundToInt().coerceAtLeast(1)
        val strip = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val scale = target.width / WIDTH.toFloat()
        Canvas(strip).drawBitmap(target, Rect(0, (top * scale).roundToInt(), target.width,
            ((top + height) * scale).roundToInt()), Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        val pixels = IntArray(w * h)
        strip.getPixels(pixels, 0, w, 0, 0, w, h)
        val output = IntArray(pixels.size) { Color.BLACK }
        for (bits in intArrayOf(16, 8, 0)) {
            val channel = IntArray(pixels.size) { ((pixels[it] ushr bits) and 255) * 256 }
            blur(channel, w, h, radius)
            for (i in pixels.indices) output[i] = output[i] or ((channel[i] shr 8) shl bits)
        }
        strip.setPixels(output, 0, w, 0, 0, w, h)
        return strip
    }

    private fun shift(source: Bitmap): Int {
        val p = thumbnail(source, 320, 180)
        for (i in p.indices) p[i] = 299 * Color.red(p[i]) + 587 * Color.green(p[i]) + 114 * Color.blue(p[i])
        blur(p, 320, 180, 6)
        val scores = DoubleArray(3)
        for (y in 0..178) for (x in 0..318) {
            val i = 320 * y + x
            scores[min(2, x / 106)] += (abs(p[i + 1] - p[i]) + abs(p[i + 320] - p[i])).toDouble()
        }
        val (left, middle, right) = scores
        return when {
            left > 1.8 * right -> (400 * min(1.0, left / right - 1)).toInt()
            right < .75 * middle -> if (left < .75 * middle) 60 else 100
            else -> 0
        }
    }

    // Keep fractional channel values until the final grain pass. An 8-bit
    // intermediate here turns near-black gradients into large flat patches.
    private fun wash(source: Bitmap, target: Bitmap, grain: Int) {
        val w = 480
        val h = 270
        val p = thumbnail(source, w, h)
        val channels = intArrayOf(16, 8, 0).map { bits ->
            IntArray(p.size) { ((p[it] ushr bits) and 255) * 256 }.also { blur(it, w, h, 75) }
        }
        val width = target.width
        val step = width / w
        val strip = IntArray(width * 32)
        // Half-size pixels cover four UHD samples. Use a softer, neutral dither
        // so isolated red/green/blue specks don't stand out on HD screens.
        val neutral = if (width == 1920) IntArray(strip.size) else null
        val row = IntArray(w)
        val hdGrain = if (grain > 0) Math.round(grain * 5f / 14f).coerceAtLeast(1) else 0
        // Stable texture while comparing adjacent slider positions.
        var seed = if (width == 960) 17 else kotlin.random.Random.nextInt(1, Int.MAX_VALUE)
        for (top in 0 until target.height step 32) {
            val height = min(32, target.height - top)
            strip.fill(Color.BLACK)
            for ((channel, values) in channels.withIndex()) {
                val bits = 16 - 8 * channel
                for (line in 0 until height) {
                    val y = max(0, top + line - step / 2)
                    val a = y / step * w
                    val b = min(a + w, (h - 1) * w)
                    val v = y % step
                    for (x in row.indices) {
                        row[x] = (values[a + x] * (step - v) + values[b + x] * v) * 35 / (100 * step)
                    }
                    var dst = line * width
                    for (i in -1 until w) {
                        val left = row[max(0, i)]
                        val delta = (row[min(w - 1, i + 1)] - left) / step
                        val start = if (i < 0) step / 2 else 0
                        val end = if (i == w - 1) step / 2 else step
                        for (u in start until end) {
                            // Independent uniform noise per output pixel/channel.
                            seed = seed xor (seed shl 13)
                            seed = seed xor (seed ushr 17)
                            seed = seed xor (seed shl 5)
                            val noise = if (neutral == null) {
                                (((seed ushr 16) * (2 * grain)) shr 8) - grain * 256
                            } else {
                                if (channel == 0) {
                                    neutral[dst] =
                                        (((seed ushr 16) * (2 * hdGrain)) shr 8) - hdGrain * 256
                                }
                                neutral[dst]
                            }
                            val value = max(0, (left + u * delta + noise) shr 8)
                            strip[dst] = strip[dst] or (value shl bits)
                            dst++
                        }
                    }
                }
            }
            target.setPixels(strip, 0, width, 0, top, width, height)
        }
    }

    // Alpha controls the crossfade; RGB controls the dark gradient on the artwork.
    private fun mask(w: Int, h: Int, look: Look, divisor: Int): Bitmap {
        val horizontal = DoubleArray(w) { (it / (w * .3)).coerceAtMost(1.0).pow(2.5) }
        val vertical = DoubleArray(h) { ((h - it - 200 / divisor) / (h * .3)).coerceIn(0.0, 1.0).pow(2.5) }
        val p = IntArray(w * h) { i ->
            (min(horizontal[i % w], vertical[i / w]) * 65535).toInt()
        }
        blur(p, w, h, 80 / divisor)
        for (i in p.indices) {
            val light = min(1f, (i % w) / (w * .5f)) * min(1f, (h - i / w) / (h * .6f))
            val v = (look.artworkLight(light) * .65f * 255).toInt()
            p[i] = Color.argb(p[i] / 257, v, v, v)
        }
        return Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888)
    }

    fun draw(target: Bitmap, source: Bitmap, theme: Theme, look: Look = Look.DEFAULT) {
        if (!look.drawsGradient) {
            // Fill the frame at original brightness without the wash, subject shift or edge mask.
            val scale = max(target.width.toFloat() / source.width, target.height.toFloat() / source.height)
            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate((target.width - source.width * scale) / 2, (target.height - source.height * scale) / 2)
            }
            Canvas(target).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            return
        }
        if (theme == Theme.COLOR) wash(source, target, look.grain) else target.eraseColor(Color.BLACK)
        val canvas = Canvas(target)
        canvas.scale(target.width.toFloat() / WIDTH, target.height.toFloat() / HEIGHT)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val w = (WIDTH * look.backdropScale).roundToInt().coerceIn(1, WIDTH)
        val h = (HEIGHT * look.backdropScale).roundToInt().coerceIn(1, HEIGHT)
        val offset = WIDTH - w + shift(source)
        val scale = max(w.toFloat() / source.width, h.toFloat() / source.height)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(offset + (w - source.width * scale) / 2, (h - source.height * scale) / 2)
        }
        val artwork = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        artwork.setLocalMatrix(matrix)
        val divisor = if (target.width == 960) 4 else 2
        val fade = mask(w / divisor, h / divisor, look, divisor)
        val shading = BitmapShader(fade, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shading.setLocalMatrix(Matrix().apply {
            setScale(divisor.toFloat(), divisor.toFloat())
            postTranslate(offset.toFloat(), 0f)
        })
        // Both shaders are premultiplied: multiply RGB and alpha before blending onto the wash.
        paint.shader = ComposeShader(artwork, shading, PorterDuff.Mode.MULTIPLY)
        canvas.drawRect(offset.toFloat(), 0f, WIDTH.toFloat(), h.toFloat(), paint)
        fade.recycle()
    }
}
