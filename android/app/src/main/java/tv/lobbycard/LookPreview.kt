package tv.lobbycard

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Log
import android.widget.ImageView
import android.widget.TextView

/** One editor session. Only the original art is fetched; slider changes stay on the TV. */
internal class LookPreview(
    private val activity: Activity, private val image: ImageView, private val caption: TextView,
    private val theme: Theme,
) {
    private val context = activity.applicationContext
    private val renderer by lazy { Renderer(context) }
    private val scenery by lazy {
        Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888).also { bitmap ->
            requireNotNull(context.getDrawable(R.drawable.scenery)).apply {
                setBounds(0, 0, bitmap.width, bitmap.height)
                draw(Canvas(bitmap))
            }
        }
    }
    private fun sample(movie: Boolean) = Renderer.Preview(
        Film(if (movie) "The Crossing" else "Beyond the Ridge", movie, "", null,
            "Alex Rivera", "2026", if (movie) "104 min" else "2 Seasons",
            "How far would you go?", "Two friends retrace a lost route through the mountains.",
            if (movie) "PG" else "TV-PG", "Adventure, Drama",
            listOf(Badge("imdb", "IMDB", "8.1"), Badge("letterboxd", "Letterboxd", "4.2"),
                Badge("rt1", "Rotten Tomatoes", "82% - 94%", rtLogo(82, 94, true, movie)), Badge("tmdb", "TMDB", "8.0"),
                Badge("trakt", "Trakt", "83"), Badge("rt_critics", "RT Critics", "82%", rtLogo(82, null, true)),
                Badge("rt_audience", "RT Audience", "94%", rtLogo(null, 94, verified = movie)), Badge("metacritic", "Metacritic", "78"),
                Badge("rogerebert", "Roger Ebert", "3.5"), Badge("myanimelist", "MyAnimeList", "8.7"),
                Badge("score", Look.RATING_LABELS.getValue("score"), "8.2"))), scenery)

    private var current: Renderer.Preview? = null
    private var loading = false
    private var draft = Look.DEFAULT
    private var ratingsMovie: Boolean? = null
    @Volatile private var revision = 0
    @Volatile private var closed = false

    fun load(card: CachedCard?) {
        val path = card?.id ?: return
        val id = path.substringAfter('/').toIntOrNull() ?: return
        if (path.substringBefore('/') !in listOf("movie", "tv") || !Vault.configured(context)) return
        loading = true
        Wallpapers.worker.execute {
            if (closed) return@execute
            val input = runCatching {
                renderer.preparePreview(Catalog(Vault.load(context)), TitleId(path.startsWith("movie/"), id))
            }.onFailure { Log.w("Lobbycard", "Look sample fallback: ${it.javaClass.simpleName}") }.getOrNull()
            activity.runOnUiThread {
                if (closed || activity.isDestroyed) return@runOnUiThread
                current = input
                loading = false
                if (ratingsMovie == null) update(draft, null)
            }
        }
    }

    private val draw = Runnable {
        val version = revision
        val settings = draft
        val movie = ratingsMovie
        val title = current.takeIf { movie == null }
        val description = when {
            movie != null -> if (movie) "Sample movie ratings" else "Sample TV ratings"
            title != null -> title.film.title
            loading -> "Sample · Loading selected title…"
            else -> "Sample wallpaper"
        }
        Wallpapers.previews.execute {
            if (closed || version != revision) return@execute
            val bitmap = runCatching { renderer.preview(title ?: sample(movie ?: true), theme, settings) }
                .onFailure { Log.w("Lobbycard", "Look preview failed: ${it.javaClass.simpleName}") }.getOrNull()
            activity.runOnUiThread {
                if (closed || activity.isDestroyed || version != revision) {
                    bitmap?.recycle()
                    return@runOnUiThread
                }
                if (bitmap != null) image.setImageBitmap(bitmap)
                caption.text = if (bitmap != null) "${theme.name}  ·  $description" else "Preview unavailable"
            }
        }
    }

    fun update(look: Look, movie: Boolean?) {
        draft = look
        ratingsMovie = movie
        revision++
        image.removeCallbacks(draw)
        image.postDelayed(draw, 70)
    }

    fun close() {
        closed = true
        image.removeCallbacks(draw)
        current = null
    }
}
