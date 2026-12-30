package tv.lobbycard

import org.junit.Assert.*
import org.junit.Test

class ScreensaverTest {
    private fun card(file: String) = CachedCard(file, file.take(1), null, null)

    @Test fun eachRoundUsesEveryFileAndAvoidsAdjacentTitles() {
        val cards = listOf("A1", "A2", "B1", "B2").map(::card)
        for (shuffle in listOf(true, false)) {
            val queue = ScreensaverQueue(shuffle)
            val slides = List(12) { queue.next(cards)!! }
            slides.chunked(4).forEach { assertEquals(cards.toSet(), it.toSet()) }
            assertTrue(slides.zipWithNext().all { (a, b) -> a.title != b.title })
        }
    }

    @Test fun updatedListDropsMissingAndFilteredCards() {
        val queue = ScreensaverQueue(false)
        val cards = listOf(card("A"), card("B"))
        assertEquals(cards.first(), queue.next(cards))
        assertEquals(card("C"), queue.next(listOf(card("C"))))
        assertEquals(card("C"), queue.next(listOf(card("C"))))
        assertNull(queue.next(emptyList()))
        assertEquals(cards.first(), queue.next(cards))
    }

    @Test fun decodingFitsDisplayAndLeavesRoomForCrossfade() {
        val mb = 1024L * 1024
        assertEquals(1, screensaverSample(3840, 2160, 3840, 256 * mb))
        assertEquals(2, screensaverSample(3840, 2160, 1920, 256 * mb))
        assertEquals(2, screensaverSample(3840, 2160, 3840, 64 * mb))
        assertEquals(1, screensaverSample(1920, 1080, 3840, 64 * mb))
    }
}
