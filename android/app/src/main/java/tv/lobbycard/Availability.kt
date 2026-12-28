package tv.lobbycard

import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal enum class AvailabilityMode(val title: String) {
    AUTO("Auto"), ALWAYS("Always"), UPCOMING("Upcoming only"), MISSING("No ratings"), OFF("Off")
}

internal data class Availability(
    val mode: AvailabilityMode = AvailabilityMode.AUTO,
    val region: String = "",
    val dates: Boolean = true,
    val countdown: Boolean = true,
    val cinemas: Boolean = true,
    val streaming: Boolean = true,
    val purchases: Boolean = false,
    val names: Boolean = true,
    val limit: Int = 3,
) {
    val country get() = region.ifEmpty { Locale.getDefault().country.takeIf { it in countries } ?: "US" }
    val providers get() = mode != AvailabilityMode.OFF && (streaming || purchases)

    fun toJson() = JSONObject().put("mode", mode.name).put("region", region)
        .put("dates", dates).put("countdown", countdown).put("cinemas", cinemas)
        .put("streaming", streaming).put("purchases", purchases).put("names", names).put("limit", limit)

    companion object {
        val countries by lazy { Locale.getISOCountries().sorted() }
        fun parse(obj: JSONObject?) = if (obj == null) Availability() else Availability(
            mode = AvailabilityMode.entries.find { it.name == obj.optString("mode") } ?: AvailabilityMode.AUTO,
            region = obj.optString("region").takeIf { it in countries }.orEmpty(),
            dates = obj.optBoolean("dates", true), countdown = obj.optBoolean("countdown", true),
            cinemas = obj.optBoolean("cinemas", true), streaming = obj.optBoolean("streaming", true),
            purchases = obj.optBoolean("purchases", false), names = obj.optBoolean("names", true),
            limit = obj.optInt("limit", 3).coerceIn(1, 5),
        )
    }
}

private val dateFormat = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH)
private fun date(value: String) = runCatching { LocalDate.parse(value.take(10)) }.getOrNull()

/** Empty means keep the selected ratings. Current offers never supply future dates. */
internal fun Availability.badges(movie: Boolean, obj: JSONObject, rated: Boolean, today: LocalDate,
                                 nowPlaying: () -> Boolean): List<Badge> {
    if (mode == AvailabilityMode.OFF || (rated && mode == AvailabilityMode.MISSING)) return emptyList()
    val regionData = obj.optJSONObject("release_dates")?.optJSONArray("results").objects()
        .firstOrNull { it.text("iso_3166_1") == country }
    val releases = regionData?.optJSONArray("release_dates").objects()
    fun datesOf(type: Int) = releases.filter { it.optInt("type") == type }
        .mapNotNull { date(it.text("release_date")) }
    val wide = datesOf(3)
    val limited = datesOf(2)
    val theater = if (movie) wide.minOrNull() ?: limited.minOrNull() else null
    val digital = if (movie) datesOf(4).minOrNull() else null
    val premiere = date(obj.text(if (movie) "release_date" else "first_air_date"))
    val launch = listOfNotNull(theater, digital).minOrNull() ?: premiere
    val upcoming = launch != null && launch >= today
    val runs = wide + limited
    val returning = if (cinemas && theater != null && theater < today)
        runs.filter { it >= today }.minOrNull() else null
    if (!upcoming && ((mode == AvailabilityMode.UPCOMING && returning == null) || (mode == AvailabilityMode.AUTO && rated)))
        return emptyList()
    val showing = movie && cinemas && (runs.filter { it <= today }.maxOrNull() ?: premiere)?.let {
        it <= today && it >= today.minusDays(90)
    } == true && nowPlaying()
    val target = if (upcoming) launch else if (!showing && returning != null) returning else digital?.takeIf { it >= today }
    val event = when {
        !movie -> "Series premiere"
        returning != null && target == returning -> "Back in theaters"
        target != null && target == digital && target != theater -> "Digital release"
        theater != null && cinemas -> "In theaters"
        else -> "Release date"
    }
    return buildList {
        if (showing) add(Badge("ticket", "In theaters", "Now showing"))
        else if (upcoming && event == "In theaters" && target != today)
            add(Badge("ticket", event, "Coming soon"))
        if (target != null) {
            val caption = if (event == "In theaters" && isNotEmpty()) "Release date" else event
            if (dates) add(Badge("calendar", caption, target.format(dateFormat)))
            if (countdown) {
                val remaining = when (val days = ChronoUnit.DAYS.between(today, target)) {
                    0L -> "Today"
                    1L -> "Tomorrow"
                    else -> "$days days left"
                }
                add(Badge("clock", if (dates) "As of ${today.format(dateFormat)}" else caption, remaining))
            }
        } else if (showing && dates && theater != null) {
            add(Badge("calendar", "Theatrical release", theater.format(dateFormat)))
        }
        if (providers && (!upcoming || launch == today)) {
            val offers = obj.optJSONObject("watch/providers")?.optJSONObject("results")?.optJSONObject(country)
            val types = buildList {
                if (streaming) add("flatrate" to "Stream")
                if (purchases) { add("rent" to "Rent"); add("buy" to "Buy") }
            }
            val seen = mutableSetOf<Int>()
            for ((type, action) in types) for (offer in offers?.optJSONArray(type).objects()) {
                val name = offer.text("provider_name").take(40)
                val id = offer.optInt("provider_id")
                if (seen.size >= limit || id <= 0 || name.isBlank() || !seen.add(id)) continue
                val label = if (seen.size == 1) "$action · JustWatch" else action
                add(Badge("provider", label, name, offer.text("logo_path")))
            }
        }
        val revenue = obj.optLong("revenue")
        if (showing && target == null && revenue > 0 && none { it.icon == "provider" }) {
            val amount = when {
                revenue >= 1_000_000_000 -> String.format(Locale.US, "$%.2fB", revenue / 1e9)
                revenue >= 1_000_000 -> String.format(Locale.US, "$%.1fM", revenue / 1e6)
                else -> String.format(Locale.US, "$%,d", revenue)
            }
            add(Badge("revenue", "Worldwide gross", amount))
        }
    }
}
