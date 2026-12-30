package tv.lobbycard

import android.content.Context
import android.os.SystemClock
import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ServerStorage(val label: String) {
    DOWNLOAD("Download all"), ON_DEMAND("On demand");

    companion object {
        const val PREF = "serverStorage"
        fun saved(value: Any?) = entries.firstOrNull { it.name == value } ?: DOWNLOAD
    }
}

private const val PRELOAD = 4
private const val CACHE_LIMIT = 8

internal data class PlaybackImage(val card: CachedCard, val url: String)

internal data class PlaybackBatch(val address: String, val theme: Theme, val size: Resolution,
                                  val images: List<PlaybackImage>) {
    fun json() = JSONObject().put("address", address).put("theme", theme.name).put("size", size.name)
        .put("images", JSONArray(images.map { (card, url) ->
            JSONObject().put("name", card.file).put("title", card.title).put("key", card.id)
                .put("action", card.action).put("cert", card.cert).put("day", card.availabilityDay).put("url", url)
        })).toString()

    companion object {
        fun create(address: String, theme: Theme, size: Resolution, revision: String,
                   images: List<Pair<TitleId, Card>>) = PlaybackBatch(address, theme, size, images.map { (id, card) ->
            val identity = "${revision}\n${size.name}\n${card.image}\n${card.availabilityDay}"
            val name = UUID.nameUUIDFromBytes(identity.encodeToByteArray()).toString() + ".jpg"
            PlaybackImage(CachedCard(name, card.title, id.artworkKey, card.action, card.certification,
                card.availabilityDay), card.image.toString())
        })

        fun parse(raw: String?): PlaybackBatch? = runCatching {
            val obj = JSONObject(raw ?: return null)
            PlaybackBatch(obj.getString("address"), Theme.valueOf(obj.getString("theme")),
                Resolution.valueOf(obj.getString("size")), obj.getJSONArray("images").objects().map {
                    PlaybackImage(CachedCard(it.getString("name"), it.getString("title"), it.text("key"),
                        it.text("action").ifBlank { null }, it.text("cert"), it.text("day")), it.getString("url"))
                })
        }.getOrNull()
    }
}

internal fun nextPlaybackImages(images: List<PlaybackImage>, after: String?, count: Int): List<PlaybackImage> {
    if (images.isEmpty()) return emptyList()
    val start = images.indexOfFirst { it.card.file == after } + 1
    return List(minOf(count, images.size)) { images[(start + it) % images.size] }
}

/** The manifest is persistent; only a rolling window of validated JPEGs lives on the TV. */
internal object ServerPlayback {
    const val MANIFEST = "playbackBatch"
    const val JOB_STORAGE = "jobStorage"
    private val io = Any()
    private val warming = AtomicBoolean()
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var retryAt = 0L

    fun current(c: Context) = PlaybackBatch.parse(Wallpapers.prefs(c).getString(MANIFEST, null))
    fun folder(c: Context) = File(c.filesDir, "on-demand")
    fun file(c: Context, name: String) = File(folder(c), name)

    fun eligible(c: Context, batch: PlaybackBatch): List<PlaybackImage> {
        val prefs = Wallpapers.prefs(c)
        val excluded = prefs.getStringSet("excludedTitles", emptySet()).orEmpty()
        val family = prefs.getBoolean("familyOnly", false)
        return batch.images.filter { it.card.title !in excluded && (!family || isFamilyRated(it.card.cert)) }
    }

    fun cached(c: Context, images: List<PlaybackImage>) =
        images.filter { file(c, it.card.file).isFile }

    fun offline() = retryAt != 0L

    fun recover(c: Context) {
        if (retryAt != 0L && SystemClock.elapsedRealtime() >= retryAt) warm(c)
    }

    private fun load(c: Context, batch: PlaybackBatch, image: PlaybackImage): File {
        val target = file(c, image.card.file)
        if (target.isFile) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val dir = folder(c).apply { mkdirs() }
        Wallpapers.requireSpace(dir)
        val temp = File(dir, "incoming")
        try {
            val server = Server(batch.address, batch.theme, token = ServerTokens.get(c, batch.address))
            server.download(temp, Card(image.card.title, image.url.toHttpUrl(), image.card.action))
            if (batch.size == Resolution.HD) Wallpapers.downsampleServerImage(temp)
            Wallpapers.validateImage(temp)
            if (!temp.renameTo(target)) throw IOException("Couldn’t save streamed wallpaper.")
        } finally {
            temp.delete()
        }
        return target
    }

    /** Publish only once at least one JPEG is available. Keep the old batch if the handover fails. */
    fun publish(c: Context, batch: PlaybackBatch, edit: android.content.SharedPreferences.Editor) = synchronized(io) {
        val first = nextPlaybackImages(eligible(c, batch), null, PRELOAD)
        if (first.isEmpty()) throw SourceError("No eligible server wallpapers. Keeping the current rotation.")
        val toLoad = (first.size - cached(c, eligible(c, batch)).size).coerceAtLeast(0)
        if (toLoad > 0) {
            val staged = mutableListOf<File>()
            try {
                for (image in first.filterNot { file(c, it.card.file).isFile }.take(toLoad))
                    staged.add(load(c, batch, image))
            } catch (error: Exception) {
                staged.forEach { it.delete() }
                throw error
            }
        }
        edit.putString(MANIFEST, batch.json()).apply()
        if (toLoad > 0) retryAt = 0L
        trim(c, batch)
    }

    private fun trim(c: Context, batch: PlaybackBatch?) {
        val allowed = batch?.images.orEmpty().mapTo(hashSetOf()) { it.card.file }
        val files = folder(c).listFiles().orEmpty().filter { it.extension == "jpg" }
        files.filter { it.name !in allowed }.forEach { it.delete() }
        files.filter { it.name in allowed }.sortedByDescending { it.lastModified() }
            .drop(CACHE_LIMIT).forEach { it.delete() }
    }

    fun clearFiles(c: Context) = synchronized(io) { trim(c, current(c)) }

    fun resolve(c: Context, name: String): File? {
        val initial = current(c) ?: return null
        if (eligible(c, initial).none { it.card.file == name }) return null
        val existing = file(c, name)
        if (existing.isFile) {
            existing.setLastModified(System.currentTimeMillis())
            return existing
        }
        return synchronized(io) {
            val batch = current(c) ?: return null
            val image = eligible(c, batch).firstOrNull { it.card.file == name } ?: return null
            if (!file(c, name).isFile && SystemClock.elapsedRealtime() < retryAt) return null
            try {
                val missing = !file(c, name).isFile
                val target = load(c, batch, image)
                trim(c, batch)
                if (missing && retryAt != 0L) {
                    retryAt = 0L
                    Wallpapers.notifyProvider(c)
                }
                target
            } catch (e: IOException) {
                retryAt = SystemClock.elapsedRealtime() + 15_000L
                Log.w("Lobbycard", "On-demand wallpaper unavailable: ${e.javaClass.simpleName}")
                Wallpapers.notifyProvider(c)
                null
            }
        }
    }

    fun warm(c: Context, after: String? = null) {
        if (SystemClock.elapsedRealtime() < retryAt || !warming.compareAndSet(false, true)) return
        val app = c.applicationContext
        executor.execute {
            try {
                val batch = current(app) ?: return@execute
                val images = eligible(app, batch)
                val candidates = if (offline()) images.filterNot { file(app, it.card.file).isFile }.take(1)
                    else nextPlaybackImages(images, after, PRELOAD - 1).filterNot { file(app, it.card.file).isFile }
                for (image in candidates) if (resolve(app, image.card.file) == null) break
            } finally {
                warming.set(false)
            }
        }
    }
}
