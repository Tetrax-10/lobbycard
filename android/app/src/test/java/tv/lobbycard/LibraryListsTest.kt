package tv.lobbycard

import org.junit.Assert.*
import org.junit.Test

class LibraryListsTest {
    @Test fun publicTmdbListPagesPastFilteredTitles() {
        val items = tmdbListItems("31", MediaFilter.SERIES, 1) { path, page ->
            assertEquals("list/31", path)
            val rows = when (page) {
                1 -> """{"media_type":"movie","id":10},{"media_type":"tv","id":11,"adult":true}"""
                2 -> """{"media_type":"tv","id":10},{"media_type":"person","id":5}"""
                else -> error("Read past end")
            }
            org.json.JSONObject("""{"item_count":4,"items":[$rows]}""")
        }
        assertEquals(listOf(TitleId(false, 10)), items)
    }

    @Test fun jellyfinPlaylistsUseSeriesIdsAndRetainDeepLinks() {
        val id = "a".repeat(32)
        val user = Account("https://example.org", "fixture", "user")
        val api = Jellyfin {
            assertEquals("user", it.url.queryParameter("userId"))
            val row = when {
                it.url.queryParameter("ids") == id -> """{"Type":"Series","Id":"$id","ProviderIds":{"Tmdb":99}}"""
                it.url.encodedPath == "/Playlists/$id/Items" -> """{"Type":"Episode","SeriesId":"$id","ProviderIds":{"Tmdb":22}}"""
                it.url.queryParameter("parentId") == id -> """{"Type":"Movie","Id":"$id","ProviderIds":{"Tmdb":10}}"""
                else -> """{"Id":"$id","Name":"Highlights"}"""
            }
            org.json.JSONObject("""{"Items":[$row],"TotalRecordCount":1}""")
        }
        assertEquals(TitleId(false, 99, "jellyfin://items/$id"), api.library(user, api.lists(user, true).single().key).single())
        assertEquals(TitleId(true, 10, "jellyfin://items/$id"), api.library(user, api.lists(user, false).single().key).single())
    }

    @Test fun plexCollectionsAndPlaylistsResolveVideoAndEpisodeParents() {
        val user = Account("https://example.org", "fixture")
        val api = Plex {
            val rows = when (it.url.encodedPath) {
                "/library/sections" -> """<Directory type="movie" key="1"/>"""
                "/library/sections/1/collections" -> """<Directory title="Films" ratingKey="7"/>"""
                "/library/collections/7/items" -> """<Video type="movie"><Guid id="tmdb://12"/></Video>"""
                "/playlists" -> """<Playlist ratingKey="5" title="Shows" playlistType="video"/>"""
                "/playlists/5/items" -> """<Video type="episode" grandparentRatingKey="16"/>"""
                "/library/metadata/16" -> """<Directory type="show"><Guid id="tmdb://3"/></Directory>"""
                else -> error("Unexpected path")
            }
            "<MediaContainer>$rows</MediaContainer>"
        }
        assertEquals(TitleId(true, 12), api.listItems(user, api.lists(user, false).single().key).single())
        assertEquals(TitleId(false, 3), api.listItems(user, api.lists(user, true).single().key).single())
    }

    @Test fun mdbPublicListUsesCursorsAndSeparateMovieAndShowIds() {
        var calls = 0
        val api = ProviderLists(Account("fixture", "")) {
            assertEquals("api.mdblist.com", it.url.host)
            when (it.url.encodedPath) {
                "/lists/user" -> """[{"id":42,"name":"New releases"}]"""
                "/lists/liked" -> """{"lists":[{"id":43,"name":"Liked"}]}"""
                "/lists/person/my-list/items" -> {
                    assertEquals("ids_only", it.url.queryParameter("extended"))
                    if (++calls == 1) """{"movies":[{"tmdb":7}],"pagination":{"next_cursor":"a+b"}}"""
                    else {
                        assertEquals("a+b", it.url.queryParameter("cursor"))
                        """{"movies":[{"tmdb":7}],"shows":[{"ids":{"tmdb":7}},{"tmdb":0}],"pagination":{"next_cursor":"a+b"}}"""
                    }
                }
                else -> error("Unexpected path")
            }
        }
        assertEquals("42", api.mdbLists(false).single().key)
        assertEquals("43", api.mdbLists(true).single().key)
        assertEquals(listOf(TitleId(true, 7), TitleId(false, 7)), api.mdbItems("person/my-list"))
        assertEquals(2, calls)
    }

    @Test fun traktUsesListIdsAndIgnoresPeople() {
        val api = ProviderLists(Account("fixture", "test", refresh = "unused")) {
            when (it.url.encodedPath) {
                "/users/me/lists" -> """[{"ids":{"trakt":82},"name":"Crime"}]"""
                "/users/me/likes/lists" -> """[{"list":{"name":"Liked","ids":{"trakt":46},"user":{"ids":{"slug":"other"}}}}]"""
                "/users/me/lists/82/items", "/users/other/lists/crime/items", "/users/other/lists/46/items" ->
                    """[{"movie":{"ids":{"tmdb":1}}},{"show":{"ids":{"tmdb":2}}},{"type":"person","ids":{"tmdb":3}}]"""
                else -> error("Unexpected path")
            }
        }
        val items = listOf(TitleId(true, 1), TitleId(false, 2))
        assertEquals(items, api.traktItems(api.traktLists().single().key))
        assertEquals(items, api.traktItems(api.traktLists(true).single().key))
        assertEquals(items, api.traktItems("other/crime"))
    }

    @Test fun simklFollowsPagesAndRecognizesUpgradeResponse() {
        val api = ProviderLists(Account("fixture", "test")) {
            when (it.url.encodedPath) {
                "/users/settings" -> """{"account":{"id":7}}"""
                "/lists/user/7" -> """{"lists":[{"id":912,"name":"Films"}]}"""
                "/lists/912" -> if (it.url.queryParameter("page") == "1")
                    """{"items":[{"type":"tv","ids":{"tmdb":"8"}}],"pagination":{"total_pages":2}}"""
                    else """{"items":[{"type":"anime","anime_type":"movie","ids":{"tmdb":4}}]}"""
                else -> """{"error":"premium_only"}"""
            }
        }
        assertEquals(listOf(TitleId(false, 8), TitleId(true, 4)), api.simklItems(api.simklLists().single().key))
        assertTrue(runCatching { api.simklItems("1") }.exceptionOrNull()?.message.orEmpty().contains("PRO"))
    }

    @Test fun weTrakrSeparatesPublicAndOwnItems() {
        val account = Account("fixture", "test")
        val api = WeTrakrApi {
            200 to when (it.url.encodedPath) {
                "/sync/lists" -> """[{"name":"One","id":7},{"id":4,"locked":true}]"""
                "/sync/lists/liked", "/sync/lists/followed" -> """[{"name":"Public","id":9}]"""
                "/sync/lists/7/items", "/lists/9/items/all" -> """[{"type":"show","ids":{"tmdb":{"id":11}}}]"""
                else -> error("Unexpected path")
            }
        }
        assertEquals(listOf(TitleId(false, 11)), api.listItems(account, api.lists(account).single().key))
        assertEquals("9", api.lists(account, ListSection.LIKED).single().key)
        assertEquals("9", api.lists(account, ListSection.FOLLOWED).single().key)
        assertEquals(listOf(TitleId(false, 11)), api.listItems(account, "9"))
    }

    @Test fun linksOnlyProduceProviderIds() {
        assertEquals("vladskz/latest-movies-releases",
            listKey("MDBList", "https://mdblist.com/lists/vladskz/latest-movies-releases/?sort=rank"))
        assertEquals("162", listKey("TMDB", "www.themoviedb.org/list/162-sci-fi?language=nl"))
        assertEquals("user/noir", listKey("Trakt", "https://trakt.tv/users/user/lists/noir"))
        assertEquals("47", listKey("Simkl", "47"))
        assertEquals("812", listKey("WeTrakr", "812"))
        for (bad in listOf("https://other.example/lists/x/y", "../x", "a/..", "a/%2f", "share/private",
            "https://mdblist.com@invalid.example/lists/a/b")) assertNull(listKey("MDBList", bad))
        assertNull(listKey("TMDB", "https://www.themoviedb.org/movie/12"))
    }

    @Test fun discoverRoundTripAndTypeSpecificQuery() {
        val movie = Discover(true, "Action", "Newest", "EN", "gb", "2024", "2026-03-01", "7.5", "50", "pg", "us")
        val entry = LibraryList(movie.key, "Recent action", movie.media)
        assertEquals(entry, LibraryList.read(entry.json().toString()))
        assertEquals(movie, Discover.read(entry.key))
        assertEquals(mapOf("with_genres" to "28", "sort_by" to "primary_release_date.desc",
            "include_adult" to "false", "with_original_language" to "en", "with_origin_country" to "GB",
            "primary_release_date.gte" to "2024-01-01", "primary_release_date.lte" to "2026-03-01",
            "vote_average.gte" to "7.5", "vote_count.gte" to "50", "certification" to "PG",
            "region" to "US", "certification_country" to "US"), movie.query())
        val tv = movie.copy(movie = false, genre = "Any", until = "2025").query()
        assertEquals("2025-12-31", tv["first_air_date.lte"])
        assertEquals("first_air_date.desc", tv["sort_by"])
        assertFalse(tv.containsKey("certification"))
        for (invalid in listOf(movie.copy(score = "12"), movie.copy(votes = "-1"), movie.copy(from = "2030"),
            movie.copy(country = "xyz"), movie.copy(until = "2026-02-30")))
            assertTrue(runCatching { invalid.query() }.exceptionOrNull() is SourceError)
    }
}
