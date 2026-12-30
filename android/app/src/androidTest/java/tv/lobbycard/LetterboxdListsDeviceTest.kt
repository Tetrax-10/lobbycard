package tv.lobbycard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LetterboxdListsDeviceTest {
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences("list-upgrade-test", Context.MODE_PRIVATE)
    }

    @Test fun legacyShortcutsAndAppliedListStaySeparateWhenManagedByPhone() {
        val source = Source.LETTERBOXD_LIST
        val prefs = Wallpapers.prefs(context)
        val path = "viewer/list/mini-series"
        val item = LibraryList(path, "Short runs", MediaFilter.SERIES)
        prefs.edit().clear().putString("source", source.name)
            .putString("letterboxdList", path).putString("letterboxdListTitle", item.title)
            .putString("sourceDetail", path)
            .putString("letterboxdCustomLists", """[{"title":"Short runs","path":"$path"}]""")
            .putString(LetterboxdLists.mediaKey(path), "SERIES").apply()
        var updates = 0
        val session = PhoneLists(source, false) { updates++ }
        try {
            assertEquals(item, LibraryList.applied(prefs, source))
            assertEquals(item, LibraryList.saved(prefs, source).single())
            val loaded = session.post(context, mapOf("op" to "load"))
            val row = loaded.getJSONArray("saved").getJSONObject(0)
            assertEquals("SERIES", row.getString("media"))
            assertEquals("OFFICIAL", loaded.getJSONArray("sections").getJSONObject(0).getString("id"))
            assertEquals(1, loaded.getJSONArray("sections").length())
            val id = row.getString("ref")
            session.post(context, mapOf("op" to "media", "media" to "MOVIES", "ref" to id))
            assertEquals(MediaFilter.MOVIES, LibraryList.saved(prefs, source).single().media)
            session.post(context, mapOf("op" to "remove", "ref" to id))
            assertTrue(LibraryList.saved(prefs, source).isEmpty())
            assertEquals(item, LibraryList.applied(prefs, source))
            val entries = session.post(context, mapOf("op" to "browse", "section" to "OFFICIAL")).getJSONArray("entries")
            assertEquals(6, entries.length())
            session.post(context, mapOf("op" to "import", "ref" to entries.getJSONObject(0).getString("ref"), "media" to "BOTH"))
            val shortcut = LibraryList.saved(prefs, source).single()
            assertEquals(LetterboxdLists.TOP_500_PATH, shortcut.key)
            assertEquals(3, updates)
            prefs.edit().putString("sourceDetail", shortcut.json().toString()).apply()
            assertEquals(shortcut, LibraryList.applied(prefs, source))
        } finally {
            session.close()
            prefs.edit().clear().apply()
        }
    }
}
