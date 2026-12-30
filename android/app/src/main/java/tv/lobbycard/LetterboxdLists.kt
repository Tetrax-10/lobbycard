package tv.lobbycard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

internal data class LetterboxdList(val title: String, val path: String)

/** Curated Letterboxd lists and backwards-compatible access to pre-1.6.1 selections. */
internal object LetterboxdLists {
    private const val CUSTOM_KEY = "letterboxdCustomLists"
    private const val ACTIVE_PATH = "letterboxdList"
    private const val ACTIVE_TITLE = "letterboxdListTitle"
    const val TOP_500_PATH = "official/list/letterboxds-top-500-films"

    /** The curated official lists shown in the TV menu. */
    val curatedOfficial = listOf(
        LetterboxdList("Letterboxd's Top 500 Films", TOP_500_PATH),
        LetterboxdList("Top 250 Films with the Most Fans",
            "official/list/top-250-films-with-the-most-fans"),
        LetterboxdList("Top 250 Animated Films", "official/list/top-250-animated-films"),
        LetterboxdList("Top 250 Miniseries", "official/list/top-250-miniseries"),
        LetterboxdList("Movies everyone should watch at least once",
            "fcbarcelona/list/movies-everyone-should-watch-at-least-once"),
        LetterboxdList("Letterboxd Four Favorites Interviews",
            "andregps/list/letterboxd-four-favorites-interviews")
    )

    private fun parse(raw: String?): List<LetterboxdList> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val found = linkedMapOf<String, LetterboxdList>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val title = obj.optString("title").trim()
                val path = obj.optString("path").trim('/')
                if (title.isBlank() || letterboxdListPath(path) != path) continue
                found.putIfAbsent(path, LetterboxdList(title, path))
            }
            found.values.toList()
        }.getOrDefault(emptyList())
    }

    // Older builds stored shortcuts separately from the selected rotation and its media.
    fun legacyShortcuts(prefs: SharedPreferences) =
        parse(prefs.getString(CUSTOM_KEY, null)).map { LibraryList(it.path, it.title, media(prefs, it.path)) }

    fun legacySelection(prefs: SharedPreferences): LibraryList? {
        val path = letterboxdListPath(prefs.getString(ACTIVE_PATH, "").orEmpty()) ?: return null
        val title = prefs.getString(ACTIVE_TITLE, "").orEmpty().ifBlank { path.substringAfterLast('/').replace('-', ' ') }
        return LibraryList(path, title, media(prefs, path))
    }

    internal fun mediaKey(path: String): String =
        "media_${Source.LETTERBOXD_LIST.name}_" + path.trim('/').replace('/', '_')

    fun media(c: Context, path: String): MediaFilter = media(Wallpapers.prefs(c), path)

    private fun media(p: SharedPreferences, path: String): MediaFilter {
        val saved = p.getString(mediaKey(path), null)
            ?: p.getString("media_${Source.LETTERBOXD_LIST.name}_${path.substringAfterLast('/')}", null)
            ?: MediaFilter.BOTH.name
        return runCatching { MediaFilter.valueOf(saved) }.getOrDefault(MediaFilter.BOTH)
    }

    /** Move an old saved Top 500 choice into Official lists, keeping its media preference. */
    fun migrate(c: Context) {
        val p = Wallpapers.prefs(c)
        if (p.getString("source", "") != Source.LETTERBOXD_TOP.name) return
        val top = curatedOfficial.first { it.path == TOP_500_PATH }
        val oldMedia = p.getString("media_${Source.LETTERBOXD_TOP.name}", MediaFilter.BOTH.name)
            ?: MediaFilter.BOTH.name
        p.edit()
            .putString("source", Source.LETTERBOXD_LIST.name)
            .putString(ACTIVE_PATH, top.path)
            .putString(ACTIVE_TITLE, top.title)
            .putString("sourceMedia", oldMedia)
            .putString(mediaKey(top.path), oldMedia)
            .apply()
    }
}
