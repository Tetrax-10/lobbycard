package tv.lobbycard

import org.junit.Assert.*
import org.junit.Test

class NewChangesTest {
    @Test fun betaBuildsUseTheirReleaseNotesAndBaseVersion() {
        assertEquals("1.2.1", NewChanges.notesVersion("1.2.1-beta.1"))
        assertEquals("1.2.2", NewChanges.notesVersion("1.2.2-beta.1"))
        assertEquals("1.2.2", NewChanges.notesVersion("1.2.2"))
        assertEquals("1.2.2", NewChanges.baseVersion("1.2.2-beta.3"))
    }

    @Test fun whatsNewDotClearsOnceReleaseNotesAreSeen() {
        assertTrue(NewChanges.unseenWhatsNew(null, "1.2.2-beta.1"))
        assertTrue(NewChanges.unseenWhatsNew("1.2.1", "1.2.2-beta.1"))
        assertFalse(NewChanges.unseenWhatsNew("1.2.2", "1.2.2-beta.1"))
        assertFalse(NewChanges.unseenWhatsNew("1.2.1", "1.2.1-beta.1"))
    }

    @Test fun appearanceDotOnlyShowsForTheGlassReleaseUntilSeen() {
        assertTrue(NewChanges.appearanceHasNew("1.2.2-beta.1"))
        assertFalse(NewChanges.appearanceHasNew("1.2.1-beta.1"))
        assertTrue(NewChanges.unseenAppearance(null, "1.2.2-beta.1"))
        assertFalse(NewChanges.unseenAppearance("1.2.2", "1.2.2-beta.1"))
        assertFalse(NewChanges.unseenAppearance(null, "1.2.1-beta.1"))
    }
}
