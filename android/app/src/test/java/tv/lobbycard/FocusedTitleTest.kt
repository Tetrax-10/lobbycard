package tv.lobbycard

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FocusedTitleTest {
    @Test fun channelsAreGroupedByPublisherWithWatchNextSeparate() {
        val groups = FocusChannels.byApp(listOf(
            FocusChannel("b/3", "Shows", 3, "Cinema"),
            FocusChannels.watchNext,
            FocusChannel("a/1", "Shows", 1, "Archive"),
            FocusChannel("c/4", "Films", 4, "Cinema"),
            FocusChannel("b/2", "Films", 2, "Cinema")))
        assertEquals(listOf(listOf("a/1"), listOf("b/2", "b/3"), listOf("c/4")),
            groups.map { group -> group.map { it.key } })
    }

    @Test fun channelPlanLimitsEachRowAndSharesSeriesBetweenApps() {
        fun show(name: String) = requireNotNull(FocusedTitle.parse(name, 3))
        val rows = listOf(listOf(show("A"), show("B S1E1"), show("C"), show("D")),
            listOf(show("b S1E2"), show("E"), show("F"), show("G")))
        assertEquals(listOf("a", "b", "e", "c", "f"),
            ChannelOptions(limit = 3).plan(rows).map { it.normalized })
        assertEquals(5, ChannelOptions().limit)
        assertTrue(ChannelOptions().selected.isEmpty())
    }

    @Test fun changingFocusCancelsOnlyItsOwnRequests() {
        val calls = FocusCalls()
        val client = okhttp3.OkHttpClient()
        val req = okhttp3.Request.Builder().url("https://example.org").build()
        val old = client.newCall(req)
        val other = client.newCall(req)
        calls.begin(old)
        calls.cancel()
        assertTrue(old.isCanceled())
        assertFalse(other.isCanceled())
        assertThrows(java.io.InterruptedIOException::class.java) { calls.begin(other) }
    }

    @Test fun ordinaryArtworkSurvivesMidnightAndDateBadgesExpire() {
        val request = FocusRequest(FocusedTitle("Test", true, null), Mode.STANDALONE,
            "", Theme.COLOR, Resolution.UHD, Look.DEFAULT, false, emptySet(), "2026-01-01")
        val tomorrow = request.copy(day = "2026-01-02")
        assertEquals(request.filename, tomorrow.filename)
        assertNotEquals(request.datedFilename, tomorrow.datedFilename)
        assertNotEquals(request.filename, request.copy(family = true).filename)
    }
    @Test fun cacheKeepsTwentyMostRecentlyUsedFiles() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val files = (1..22).map { n ->
                dir.resolve("$n.jpg").apply { createNewFile(); setLastModified(n * 1000L) }
            }
            files.first().setLastModified(25_000L)
            FocusPlayback.trim(dir, setOf(files[1].name))
            assertEquals(21, files.count { it.exists() })
            assertTrue(files.first().exists())
            assertTrue(files[1].exists())
            assertFalse(files[2].exists())
            FocusPlayback.trim(dir)
            assertEquals(20, files.count { it.exists() })
            assertFalse(files[1].exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun movie(id: Int, year: Int, votes: Int) = JSONObject()
        .put("id", id).put("media_type", "movie").put("title", "Dune")
        .put("backdrop_path", "/a.jpg").put("release_date", "$year-01-01").put("vote_count", votes)
    private fun results(vararg items: JSONObject) = JSONObject().apply {
        items.forEach { append("results", it) }
    }

    @Test fun parsesSeriesAndRejectsNonPrograms() {
        val show = FocusedTitle("Severance", false, null)
        assertEquals(show, FocusedTitle.parse("Severance · S02E03 – Who Is Alive?", 3))
        assertEquals(show, FocusedTitle.parse("Severance - 2x03", null))
        assertEquals(show, FocusedTitle.parse("Severance: Season 2", 2))
        assertEquals(FocusedTitle("1917", true, null), FocusedTitle.parse("1917", 0))
        assertNull(FocusedTitle.parse("S01E01", 3))
        assertNull(FocusedTitle.parse("   ", 1))
        assertNull(FocusedTitle.parse("Trailer", 4))
        assertNull(FocusedTitle.parse("Song", 102))
    }

    @Test fun ambiguousRemakesNeedYearOrDecisiveLead() {
        val older = movie(1, 1984, 3000)
        val newer = movie(2, 2021, 5000)
        val title = FocusedTitle.parse("DUNE", 0)!!
        assertNull(title.resolve(results(newer, older), emptySet()))
        assertEquals(TitleId(true, 1), FocusedTitle.parse("Dune (1984)", 0)!!
            .resolve(results(newer, older), emptySet()))
        newer.put("vote_count", 16000)
        assertEquals(TitleId(true, 2), title.resolve(results(older, newer), emptySet()))
        assertNull(title.resolve(results(older, newer), setOf("Dune")))
        assertNull(title.resolve(results(older, newer.put("backdrop_path", JSONObject.NULL)), emptySet()))
    }

    @Test fun originalTitlesMatchButPartialWrongTypeAndAdultResultsDoNot() {
        val film = movie(2, 2021, 10)
        val title = FocusedTitle.parse("Dune", null)!!
        assertNull(title.resolve(results(film.put("title", "Dune: Part Two")), emptySet()))
        assertNull(title.resolve(results(film.put("media_type", "person")), emptySet()))
        val tv = JSONObject().put("media_type", "tv").put("original_name", "Dune")
            .put("name", "Localized").put("backdrop_path", "/b.jpg").put("id", 1)
        assertEquals(TitleId(false, 1), title.resolve(results(tv), emptySet()))
        assertNull(FocusedTitle.parse("Dune", 0)!!.resolve(results(tv), emptySet()))
        assertNull(title.resolve(results(tv.put("adult", true)), emptySet()))
    }
}
