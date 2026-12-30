package tv.lobbycard

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.util.Log
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import java.io.File

internal data class ScreensaverOptions(
    val seconds: Int = 30,
    val crossfade: Boolean = true,
    val shuffle: Boolean = true
) {
    fun save(context: Context) {
        Wallpapers.prefs(context).edit().putInt("dreamSeconds", seconds)
            .putBoolean("dreamFade", crossfade).putBoolean("dreamShuffle", shuffle).apply()
    }

    companion object {
        val intervals = listOf(10, 15, 30, 60, 120, 300)
        fun duration(seconds: Int) = if (seconds < 60) "$seconds sec" else "${seconds / 60} min"
        fun load(context: Context): ScreensaverOptions {
            val prefs = Wallpapers.prefs(context)
            return ScreensaverOptions(prefs.getInt("dreamSeconds", 30).takeIf { it in intervals } ?: 30,
                prefs.getBoolean("dreamFade", true), prefs.getBoolean("dreamShuffle", true))
        }
    }
}

/** A fresh round includes every eligible file once, even when several belong to one title. */
internal class ScreensaverQueue(private val shuffle: Boolean) {
    private val remaining = mutableListOf<CachedCard>()
    private var previous: CachedCard? = null

    fun next(cards: List<CachedCard>): CachedCard? {
        val files = cards.mapTo(hashSetOf()) { it.file }
        remaining.removeAll { it.file !in files }
        if (cards.isEmpty()) return null
        if (remaining.isEmpty()) {
            remaining.addAll(if (shuffle) cards.shuffled() else cards)
        }
        val last = previous
        val index = if (last == null) 0 else {
            val otherTitle = remaining.indexOfFirst { it.title != last.title }
            if (otherTitle >= 0) otherTitle else remaining.indexOfFirst { it.file != last.file }.coerceAtLeast(0)
        }
        return remaining.removeAt(index).also { previous = it }
    }
}

/** Reserve room for both layers during a fade and for the rest of the app. */
internal fun screensaverSample(width: Int, height: Int, displayWidth: Int, heapBytes: Long): Int {
    var sample = 1
    val budget = heapBytes / 4
    while (sample < 16 && (width / (2 * sample) >= displayWidth ||
            (width / sample).toLong() * (height / sample) * 4 > budget)) sample *= 2
    return sample
}

/** Shared by the system dream and the in-app preview. No second wallpaper cache. */
internal class ScreensaverPlayer(
    private val context: Context,
    private val options: ScreensaverOptions = ScreensaverOptions.load(context),
    private val onEmpty: () -> Unit
) {
    val view = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
    private val main = Handler(Looper.getMainLooper())
    private val queue = ScreensaverQueue(options.shuffle)
    private fun layer() = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        view.addView(this, FrameLayout.LayoutParams(-1, -1))
    }
    private var current = layer()
    private var incoming = layer()
    private var showing: String? = null
    @Volatile private var generation = 0
    private val advance = Runnable { loadNext() }

    fun start() {
        generation++
        main.removeCallbacks(advance)
        loadNext()
    }

    fun stop() {
        generation++
        main.removeCallbacks(advance)
        for (view in listOf(current, incoming)) {
            view.animate().cancel()
            view.setImageDrawable(null)
        }
        showing = null
    }

    private fun decode(file: File, target: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        if (opts.outWidth !in 1..4096 || opts.outHeight !in 1..4096) return null
        opts.inSampleSize = screensaverSample(opts.outWidth, opts.outHeight, target, Runtime.getRuntime().maxMemory())
        opts.inJustDecodeBounds = false
        return try {
            BitmapFactory.decodeFile(file.path, opts)
        } catch (_: OutOfMemoryError) {
            Log.w("Lobbycard", "Screensaver: insufficient memory for the next image")
            null
        }
    }

    private fun loadNext() {
        val request = generation
        val target = view.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val visible = showing
        Wallpapers.previews.execute {
            if (request != generation) return@execute
            val streamed = ServerPlayback.current(context)
            ServerPlayback.recover(context)
            val streaming = streamed != null && !ServerPlayback.offline()
            val cards = if (streaming && streamed != null)
                ServerPlayback.eligible(context, streamed).map { it.card }.toMutableList()
            else Wallpapers.playableCards(context).toMutableList()
            var file: String? = null
            var bitmap: Bitmap? = null
            while (request == generation) {
                val card = queue.next(cards) ?: break
                if (card.file == visible && cards.size == 1) {
                    file = visible
                    break
                }
                val image = if (streamed == null) File(Wallpapers.folder(context), card.file)
                    else ServerPlayback.resolve(context, card.file)
                bitmap = image?.let { decode(it, target) }
                if (bitmap != null) {
                    file = card.file
                    if (streaming) ServerPlayback.warm(context, card.file)
                    break
                }
                cards.remove(card)
                if (streaming && ServerPlayback.offline()) {
                    val cached = Wallpapers.playableCards(context).mapTo(hashSetOf()) { it.file }
                    cards.retainAll { it.file in cached }
                }
            }
            main.post {
                if (request != generation) {
                    bitmap?.recycle()
                    return@post
                }
                if (file == null) {
                    onEmpty()
                    return@post
                }
                bitmap?.let { display(it) }
                showing = file
                main.postDelayed(advance, options.seconds * 1000L)
            }
        }
    }

    private fun display(bitmap: Bitmap) {
        val fade = showing != null && options.crossfade
        val old = current
        current = incoming
        incoming = old
        current.bringToFront()
        current.alpha = if (fade) 0f else 1f
        current.setImageBitmap(bitmap)
        if (fade) {
            current.animate().alpha(1f).setDuration(1200).withEndAction { old.setImageDrawable(null) }.start()
        } else old.setImageDrawable(null)
    }
}

class LobbycardDreamService : DreamService() {
    private var player: ScreensaverPlayer? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        player = ScreensaverPlayer(this) { finish() }.also { setContentView(it.view) }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        player?.start()
    }

    override fun onDreamingStopped() {
        player?.stop()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        player?.stop()
        player = null
        super.onDetachedFromWindow()
    }
}

class ScreensaverPreviewActivity : Activity() {
    private lateinit var player: ScreensaverPlayer

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        immersive()
        val options = ScreensaverOptions(intent.getIntExtra("seconds", 30),
            intent.getBooleanExtra("fade", true), intent.getBooleanExtra("shuffle", true))
        player = ScreensaverPlayer(this, options) {
            Toast.makeText(this, R.string.screensaver_empty, Toast.LENGTH_LONG).show()
            finish()
        }
        setContentView(player.view.apply {
            keepScreenOn = true
            isFocusable = true
            setOnClickListener { finish() }
        })
    }

    override fun onStart() {
        super.onStart()
        player.start()
    }

    override fun onStop() {
        player.stop()
        super.onStop()
    }
}
