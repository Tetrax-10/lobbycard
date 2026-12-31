package tv.lobbycard

import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/** Projectivy provides the visible title and sometimes a TvContract preview program type. */
internal data class FocusedTitle(val name: String, val movie: Boolean?, val year: Int?) {
    val normalized = normalize(name)

    companion object {
        private val episode = Regex(
            """(?i)(?:^|[\s:·|–—-]+)(?:s\d{1,3}\s*e\d{1,4}|\d{1,3}x\d{1,4}|season\s+\d{1,3})\b.*$""")
        private val dated = Regex("""^(.+?)\s*[\[(]((?:19|20)\d{2})[)\]]$""")
        private val separators = Regex("""[^\p{L}\p{N}]+""")
        fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(separators, " ").trim()

        fun parse(title: String?, type: Int?): FocusedTitle? {
            val raw = title?.trim()?.takeIf { it.length in 1..200 } ?: return null
            val series = episode.find(raw)
            val movie = when (type) {
                0 -> series == null
                1, 2, 3 -> false
                null, -1 -> if (series != null) false else null
                else -> return null // Clips, music and Now Playing are not necessarily films.
            }
            val base = if (series == null) raw else raw.take(series.range.first).trim()
            val match = dated.matchEntire(base)
            return FocusedTitle(match?.groupValues?.get(1) ?: base, movie,
                match?.groupValues?.get(2)?.toInt()).takeIf { it.normalized.isNotEmpty() }
        }
    }

    fun matches(value: String) = normalize(value) == normalized

    /** Never substitute a partial match. Require a clear lead for remakes without a year. */
    fun resolve(response: JSONObject, excluded: Set<String>): TitleId? {
        val matches = response.optJSONArray("results").objects().mapNotNull { item ->
            val film = when (item.text("media_type")) {
                "movie" -> true
                "tv" -> false
                else -> return@mapNotNull null
            }
            if (movie != null && movie != film || item.optBoolean("adult")) return@mapNotNull null
            val field = if (film) "title" else "name"
            val title = item.text(field)
            if (!matches(title) && !matches(item.text("original_$field"))) return@mapNotNull null
            val date = item.text(if (film) "release_date" else "first_air_date")
            if (year != null && date.take(4).toIntOrNull() != year) return@mapNotNull null
            if (item.optInt("id") <= 0) return@mapNotNull null
            item to TitleId(film, item.getInt("id"))
        }.distinctBy { it.second }.sortedByDescending { it.first.optInt("vote_count") }
        val (item, id) = matches.firstOrNull() ?: return null
        val runner = matches.getOrNull(1)
        if (runner != null && (year != null ||
                item.optInt("vote_count") < maxOf(100L, runner.first.optInt("vote_count") * 4L))) return null
        val title = item.text(if (id.movie) "title" else "name")
        return id.takeIf { title !in excluded && item.text("backdrop_path").isNotEmpty() }
    }
}
