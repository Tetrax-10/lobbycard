package tv.lobbycard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One open TV menu. The browser receives temporary references, never account credentials. */
internal class PhoneLists(val source: Source, connected: Boolean, private val changed: () -> Unit) {
    val path = "/lists/${UUID.randomUUID()}"
    private val sections = source.sections(connected)
    private val discover = source == Source.TMDB_DISCOVER
    private val refs = mutableMapOf<String, String>()
    private val available = mutableMapOf<String, LibraryList>()
    @Volatile private var closed = false

    fun close() { closed = true }
    fun matches(url: String) = !closed && path == url

    private fun ref(item: LibraryList) = refs.getOrPut(item.key) { UUID.randomUUID().toString() }
    private fun row(item: LibraryList) = JSONObject().put("ref", ref(item)).put("title", item.title)
        .put("media", item.media.name).apply {
            if (discover) put("filters", JSONArray(item.key))
        }

    private fun ensureOpen() {
        if (closed) throw SourceError("This menu closed. Scan the new QR code on the TV.")
    }

    fun post(app: Context, form: Map<String, String>): JSONObject {
        ensureOpen()
        val prefs = Wallpapers.prefs(app)
        val saved = LibraryList.saved(prefs, source)
        val op = form["op"]
        if (op == "browse") {
            val section = sections.find { it.name == form["section"] } ?: throw SourceError("Choose a list group.")
            val entries = Wallpapers.worker.submit<List<LibraryList>> {
                ensureOpen()
                source.browseLists(app, section)
            }.get()
            ensureOpen()
            val rows = JSONArray()
            val preferences = saved.associateBy { it.key }
            for (entry in entries) {
                available[ref(entry)] = entry
                rows.put(row(preferences[entry.key] ?: entry))
            }
            return JSONObject().put("entries", rows)
        }
        if (op != "load") {
            val id = form["ref"].orEmpty()
            val old = saved.find { ref(it) == id }
            val item = phoneListChange(source, form, old, available[id]) { link, title, media ->
                Wallpapers.worker.submit<LibraryList> {
                    ensureOpen()
                    source.resolveLink(app, link, title, media)
                }.get()
            }
            ensureOpen()
            LibraryList.update(prefs, source, item, old?.key)
            changed()
        }
        return JSONObject().put("provider", source.provider).put("discover", discover)
            .put("example", source.listExample)
            .put("sections", JSONArray(sections.map { JSONObject().put("id", it.name).put("label", it.label) }))
            .put("saved", JSONArray(LibraryList.saved(prefs, source).map(::row))).apply {
                if (discover) {
                    put("sorts", JSONArray(Discover.sorts))
                    put("movies", JSONArray(Discover.genres(true).keys))
                    put("series", JSONArray(Discover.genres(false).keys))
                }
            }
    }
}

internal fun phoneListChange(source: Source, form: Map<String, String>, old: LibraryList?,
                             available: LibraryList?,
                             resolve: (String, String, MediaFilter) -> LibraryList? = source::publicList): LibraryList? {
    fun field(name: String) = form[name].orEmpty().trim()
    fun missing(): Nothing = throw SourceError("This list changed. Reload the page and try again.")
    if (field("op") == "remove") {
        if (old == null) missing()
        return null
    }
    val media = MediaFilter.entries.find { it.name == field("media") } ?: throw SourceError("Choose a media type.")
    if (source == Source.TMDB_DISCOVER) {
        if (field("op") != "discover" || media == MediaFilter.BOTH ||
            field("ref").isNotEmpty() && old == null) missing()
        val movie = media == MediaFilter.MOVIES
        if (field("sort") !in Discover.sorts || field("genre") !in Discover.genres(movie))
            throw SourceError("Choose a genre and sort order.")
        if (field("certification").length > 20) throw SourceError("Check the certification.")
        return Discover(movie, field("genre"), field("sort"), field("language"), field("country"),
            field("from"), field("until"), field("score"), field("votes"),
            if (movie) field("certification") else "", if (movie) field("region") else "").asList(field("title"))
    }
    return when (field("op")) {
        "add" -> resolve(field("link"), field("title"), media)
            ?: throw SourceError("Check the ${source.provider} list link or ID.")
        "import" -> available?.copy(media = media) ?: missing()
        "media" -> old?.copy(media = media) ?: missing()
        else -> missing()
    }
}
