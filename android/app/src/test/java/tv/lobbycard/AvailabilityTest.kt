package tv.lobbycard

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AvailabilityTest {
    private val today = LocalDate.parse("2026-12-27")
    private val options = Availability(region = "US")
    @Test fun countryPickerUsesFullNamesAndPreservesCodes() {
        val all = Availability.regionsMatching("")
        assertEquals("", all.first())
        assertEquals(Availability.countries.size + 1, all.size)
        assertEquals("United States", options.regionLabel)
        assertTrue(Availability().regionLabel.startsWith("Auto · "))
        assertEquals("BE", Availability.regionsMatching(" belgiUm ").single())
        assertEquals("GB", Availability.regionsMatching("gb").first())
        assertTrue(Availability.regionsMatching("no such country").isEmpty())
        assertTrue(all.indexOf("BE") < all.indexOf("US"))
    }
    @Test fun onlyAvailabilityCardsExpireAtMidnight() {
        val card = Server("localhost:5000", Theme.COLOR).parse("""{"title":"Film","imageUrl":"/image/1.jpg",
            "availabilityDay":"2026-12-27"}""")
        val cards = cachedCards(mapOf("count" to 2, "title" to "Film", "file" to "1.jpg",
            "availabilityDay" to card.availabilityDay, "previous_title" to "Classic", "previous_file" to "2.jpg"))
        assertEquals(listOf(false, false), cards.map { it.stale("2026-12-27") })
        assertEquals(listOf(true, false), cards.map { it.stale("2026-12-28") })
    }
    private val title = JSONObject("""{"release_date":"2026-09-01","release_dates":{"results":[
        {"iso_3166_1":"FR","release_dates":[{"type":3,"release_date":"2027-01-23T00:00:00Z"}]},
        {"iso_3166_1":"US","release_dates":[{"type":1,"release_date":"2026-10-01"},
        {"type":3,"release_date":"2026-12-15"},{"type":4,"release_date":"2027-01-23"}]}]}}""")

    @Test fun regionalDatesAndModes() {
        val french = options.copy(region = "FR")
        assertEquals(listOf("In theaters", "Release date", "As of 27 Dec 2026"),
            french.badges(true, title, true, today) { false }.map { it.label })
        assertEquals(listOf("Coming soon", "23 Jan 2027", "27 days left"),
            french.badges(true, title, true, today) { error("Not yet released") }.map { it.value })
        assertTrue(options.badges(true, title, true, today) { true }.isEmpty())
        val showing = options.badges(true, title, false, today) { true }
        assertEquals(listOf("Now showing", "23 Jan 2027", "27 days left"), showing.map { it.value })
        assertEquals("Digital release", showing[1].label)
        assertEquals("calendar", options.badges(true, title, false, today) { false }.first().icon)
        assertTrue(options.copy(mode = AvailabilityMode.OFF).badges(true, title, false, today) { true }.isEmpty())
        assertTrue(french.copy(mode = AvailabilityMode.MISSING).badges(true, title, true, today) { false }.isEmpty())
        val look = Look(availability = french.copy(servicesFirst = true, divider = false, limit = 5, purchases = true))
        assertEquals(look, Look.parse(look.signature()))
    }

    @Test fun theatricalReturnDoesNotChangeTheOriginalPremiere() {
        val reissue = JSONObject("""{"release_dates":{"results":[{"iso_3166_1":"US","release_dates":[
            {"type":3,"release_date":"2024-09-27"},{"type":4,"release_date":"2024-11-12"},
            {"type":2,"release_date":"2027-01-01"}]}]}}""")
        val rows = options.copy(mode = AvailabilityMode.ALWAYS).badges(true, reissue, true, today) { false }
        assertEquals("Back in theaters", rows.first().label)
        assertEquals(listOf("1 Jan 2027", "5 days left"), rows.map { it.value })
        assertTrue(options.badges(true, reissue, true, today) { false }.isEmpty())
    }

    @Test fun premiereRollsOverAndInvalidDatesAreIgnored() {
        val tv = JSONObject("""{"first_air_date":"2026-12-28"}""")
        fun rows(day: Long) = options.badges(false, tv, true, today.plusDays(day)) { error("TV") }
        assertEquals("Series premiere", rows(0).first().label)
        assertEquals("Tomorrow", rows(0).last().value)
        assertEquals("Today", rows(1).last().value)
        assertTrue(rows(2).isEmpty())
        tv.put("first_air_date", "unknown")
        assertTrue(rows(0).isEmpty())
    }

    @Test fun mainServiceWinsEvenWhenListedBeyondTheLimit() {
        val offers = JSONObject("""{"watch/providers":{"results":{"US":{"flatrate":[
            {"provider_id":1796,"provider_name":"Netflix Standard with Ads","logo_path":"/ads.png"},
            {"provider_id":175,"provider_name":"Netflix Kids","logo_path":"/kids.png"},
            {"provider_id":197,"provider_name":"BritBox Amazon Channel","logo_path":"/channel.png"},
            {"provider_id":9,"provider_name":"Amazon Prime Video","logo_path":"/prime.png"},
            {"provider_id":8,"provider_name":"Netflix","logo_path":"/netflix.png"},
            {"provider_id":151,"provider_name":"BritBox","logo_path":"/brit.png"},
            {"provider_id":1825,"provider_name":"HBO Max Amazon Channel","logo_path":"/max.png"}]}}}}""")
        fun logos(limit: Int) = options.copy(limit = limit).badges(true, offers, true, today) { false }.map { it.logo }
        assertEquals(listOf("/netflix.png", "/brit.png", "/prime.png"), logos(3))
        assertEquals(logos(3) + "/max.png", logos(5))
    }

    @Test fun offersUseOnlyTheSelectedRegionAndPreferSubscription() {
        val offers = JSONObject("""{"watch/providers":{"results":{"US":{
            "flatrate":[{"provider_name":"Netflix","provider_id":8,"logo_path":"/n.jpg"}],
            "free":[{"provider_id":9},{"provider_id":10,"logo_path":"/plex.jpg"}],
            "ads":[{"provider_id":11,"logo_path":"/plex.jpg"}],
            "rent":[{"provider_id":8,"logo_path":"/n2.jpg"},{"provider_id":2,"logo_path":"/apple.png"}]}}}}""")
        fun rows(a: Availability) = a.badges(true, offers, true, today) { error("No cinema check") }
        assertEquals(listOf("/n.jpg", "/plex.jpg"), rows(options).map { it.logo })
        assertEquals(listOf("/n.jpg", "/plex.jpg", "/apple.png"), rows(options.copy(purchases = true)).map { it.logo })
        assertEquals(1, rows(options.copy(purchases = true, limit = 1)).size)
        assertTrue(rows(options.copy(region = "FR")).isEmpty())
        assertTrue(rows(options.copy(mode = AvailabilityMode.MISSING)).isEmpty())
        assertTrue(rows(options.copy(streaming = false)).isEmpty())
        offers.put("vote_average", 8.0)
        val film = filmDetails(false, offers, null, look = Look(availability = options), today = today)
        assertEquals(listOf("tmdb", "provider", "provider"), film.badges.map { it.icon })
    }
}
