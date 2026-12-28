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
    val servicesFirst: Boolean = false,
    val divider: Boolean = true,
    val limit: Int = 3,
) {
    val country get() = region.ifEmpty { Locale.getDefault().country.takeIf { it in countries } ?: "US" }
    val countryName get() = countryNames[country] ?: country
    val regionLabel get() = if (region.isEmpty()) "Auto · $countryName" else countryName
    val providers get() = mode != AvailabilityMode.OFF && (streaming || purchases)

    fun toJson() = JSONObject().put("mode", mode.name).put("region", region)
        .put("dates", dates).put("countdown", countdown).put("cinemas", cinemas)
        .put("streaming", streaming).put("purchases", purchases).put("limit", limit)
        .put("servicesFirst", servicesFirst).put("divider", divider)

    companion object {
        val countries by lazy { Locale.getISOCountries().sorted() }
        private val countryNames by lazy {
            countries.associateWith { Locale.Builder().setRegion(it).build().getDisplayCountry(Locale.ENGLISH) }
        }
        private val alphabetical by lazy { countries.sortedBy { countryNames.getValue(it) } }
        fun regionsMatching(query: String): List<String> {
            val text = query.trim()
            if (text.isEmpty()) return listOf("") + alphabetical
            return alphabetical.filter { it.equals(text, true) || countryNames.getValue(it).contains(text, true) }
                .sortedByDescending { it.equals(text, true) }
        }
        fun parse(obj: JSONObject?) = if (obj == null) Availability() else Availability(
            mode = AvailabilityMode.entries.find { it.name == obj.optString("mode") } ?: AvailabilityMode.AUTO,
            region = obj.optString("region").takeIf { it in countries }.orEmpty(),
            dates = obj.optBoolean("dates", true), countdown = obj.optBoolean("countdown", true),
            cinemas = obj.optBoolean("cinemas", true), streaming = obj.optBoolean("streaming", true),
            purchases = obj.optBoolean("purchases", false),
            servicesFirst = obj.optBoolean("servicesFirst"), divider = obj.optBoolean("divider", true),
            limit = obj.optInt("limit", 3).coerceIn(1, 5),
        )
    }
}

private val dateFormat = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH)
private fun date(value: String) = runCatching { LocalDate.parse(value.take(10)) }.getOrNull()

private val providerPath = Regex("/[A-Za-z0-9_-]+\\.(jpg|png|webp)")
private val channelSuffix = Regex("""\s+(?:(?:amazon|apple tv|roku premium) channel|on u-next)$""")
private val planSuffix = Regex("""\s+(?:(?:standard |basic |free )?with ads|premium(?: plus)?|essential|kids|store)$""")
private data class Service(val path: String, val priority: Int)

/** Group plans by service, not by the storefront that sells the channel. */
private fun serviceFamily(offer: JSONObject, id: Int): Pair<String, Int> {
    val name = offer.text("provider_name").lowercase()
    val direct = name.replace(channelSuffix, "")
    val base = direct.replace(planSuffix, "")
    val family = when (id) {
        8, 175, 1796 -> "netflix"
        9, 10, 119, 613, 2100 -> "primevideo"
        2, 350, 2243 -> "appletv"
        531, 582, 633, 1853, 2303, 2304, 2616 -> "paramountplus"
        1825, 1899, 2284 -> "hbomax"
        386, 387, 2553 -> "peacock"
        else -> when (val key = base.replace("+", "plus").replace(" ", "")) {
            "amazonvideo", "amazonprimevideo" -> "primevideo"
            "appletvplus" -> "appletv"
            "max" -> "hbomax"
            "" -> "id:$id"
            else -> key
        }
    }
    val priority = when {
        id == 386 -> 0 // Peacock Premium is the base plan.
        name != direct || id in listOf(582, 633, 1853, 1825, 2243, 2284, 2553) -> 2
        direct != base || id in listOf(2, 10, 175, 387, 613, 1796, 2100, 2303, 2304, 2616) -> 1
        else -> 0
    }
    return family to priority
}

/** A service group accompanies scores; only release information replaces them. */
internal fun List<Badge>.withRatings(ratings: List<Badge>) =
    if (all { it.icon == "provider" }) ratings + this else this

private fun Availability.services(obj: JSONObject): List<Badge> = buildList {
    val offers = obj.optJSONObject("watch/providers")?.optJSONObject("results")?.optJSONObject(country)
        ?: return@buildList
    val types = buildList {
        if (streaming) addAll(listOf("flatrate", "free", "ads"))
        if (purchases) addAll(listOf("rent", "buy"))
    }
    // Keep the first slot, but allow a later direct offer to replace its channel logo.
    val families = linkedMapOf<String, Service>()
    val seen = mutableSetOf<Int>()
    for (type in types) for (offer in offers.optJSONArray(type).objects()) {
        val id = offer.optInt("provider_id")
        val path = offer.text("logo_path")
        if (id <= 0 || !providerPath.matches(path) || !seen.add(id)) continue
        val (family, rank) = serviceFamily(offer, id)
        val priority = rank + if (type == "rent" || type == "buy") 3 else 0
        if (priority < (families[family]?.priority ?: Int.MAX_VALUE)) families[family] = Service(path, priority)
    }
    for (service in families.values.distinctBy { it.path }.take(limit)) {
        add(Badge("provider", "", "", service.path))
    }
}

/** Current offers never supply future dates. */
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
    if (!upcoming && mode == AvailabilityMode.UPCOMING && returning == null) return emptyList()
    val services = if (providers && (!upcoming || launch == today)) services(obj) else emptyList()
    if (!upcoming && mode == AvailabilityMode.AUTO && rated) return services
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
        addAll(services)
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
