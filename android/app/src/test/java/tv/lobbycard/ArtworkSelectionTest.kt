package tv.lobbycard

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ArtworkSelectionTest {
    private val film = TitleId(true, 42, "jellyfin://items/demo")
    private val series = TitleId(false, 42)

    @Test fun primaryUsesTheOldKeyWithoutLookingUpImages() {
        assertEquals(ArtworkSelection.PRIMARY, ArtworkSelection.saved(null))
        assertEquals("movie/42", film.artworkKey)
        assertEquals(film, TitleId.fromArtworkKey(film.artworkKey, film.action))
        assertEquals(listOf(film), artworkSelections(listOf(film, film), ArtworkSelection.PRIMARY,
            3, emptyList(), { false }) { error("Unexpected request") }.toList())
    }

    @Test fun pathsAreSafeUniqueAndPreferTextFreeHdArtwork() {
        val data = JSONObject("""{"backdrop_path":"/main.jpg","images":{"backdrops":[
            {"width":3840,"height":2160,"file_path":"/en.jpg","iso_639_1":"en"},
            {"width":1920,"height":1080,"file_path":"/clean.jpg","iso_639_1":null},
            {"width":1920,"height":1080,"file_path":"/clean.jpg"},
            {"width":1000,"height":1600,"file_path":"/poster.jpg"},
            {"width":3840,"height":2160,"file_path":"//other.com/a.jpg"}]}}""")
        assertEquals(listOf("/clean.jpg", "/en.jpg", "/main.jpg"), backdropPaths(data))
        assertThrows(IllegalArgumentException::class.java) { TitleId.fromArtworkKey("movie/42/../bad.jpg") }
    }

    @Test fun batchIsBoundedBalancedAndPreservesActions() {
        val result = artworkSelections(listOf(film, series), ArtworkSelection.FIVE, 6,
            emptyList(), { false }) { id -> (1..5).map { "/${id.movie}$it.jpg" } }.take(6).toList()
        assertEquals(6, result.map { it.artworkKey }.distinct().size)
        assertEquals(List(3) { film.action }, result.filter { it.movie }.map { it.action })
        result.forEach { assertEquals(it, TitleId.fromArtworkKey(it.artworkKey, it.action)) }
        val ordered = interleaveArtwork(result) { it.path }
        assertTrue(ordered.zipWithNext().all { (a, b) -> a.path != b.path })
    }

    @Test fun artworkOnlyUsesTextlessEvenBelowHdAndLeavesExtraSlotsForOtherTitles() {
        val data = JSONObject("""{"backdrop_path":"/main.jpg","images":{"backdrops":[
            {"width":3840,"height":2160,"file_path":"/english.jpg","iso_639_1":"en"},
            {"width":1280,"height":720,"file_path":"/clean.jpg","iso_639_1":null}]}}""")
        val fallback = JSONObject("""{"backdrop_path":"/series.jpg","images":{"backdrops":[
            {"width":1920,"height":1080,"file_path":"/alt.jpg","iso_639_1":"en"}]}}""")
        for (selection in ArtworkSelection.entries) {
            val chosen = artworkSelections(listOf(film, series), selection, 5, emptyList(), { false },
                selectPrimary = true) { backdropPaths(if (it.movie) data else fallback, artworkOnly = true) }
            assertEquals(listOf("/clean.jpg", "/series.jpg"), chosen.map { it.backdrop }.toList())
        }
        assertEquals("/english.jpg", backdropPaths(data).first())
    }

    @Test fun limitedArtworkRollsOverAndRandomAvoidsPreviousImage() {
        val ids = listOf(film, series, TitleId(false, 2))
        val result = artworkSelections(ids, ArtworkSelection.THREE, 4, emptyList(), { false }) {
            if (it.movie) listOf("/a.jpg") else listOf("/a.jpg", "/b.jpg", "/c.jpg", "/d.jpg")
        }.take(4).toList()
        assertEquals(4, result.map { it.backdrop }.distinct().size)
        val old = CachedCard("file", "title", "movie/42/a.jpg", film.action)
        assertEquals("/b.jpg", artworkSelections(listOf(film), ArtworkSelection.RANDOM, 1,
            listOf(old), { false }) { listOf("/a.jpg", "/b.jpg") }.single().backdrop)
    }
}
