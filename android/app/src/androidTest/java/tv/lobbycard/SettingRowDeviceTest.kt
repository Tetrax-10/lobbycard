package tv.lobbycard

import android.text.Layout
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingRowDeviceTest {
    @Test fun longLibraryChoicesKeepBothBadgesAndTheFullAccessibleName() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val density = context.resources.displayMetrics.density
            val name = "Favourite films from international festivals and retrospective screenings"
            val row = SettingRow(context).apply {
                title = "Library"
                setIcon(R.drawable.service_letterboxd)
                setChevron(true)
                setChoices(name, "Mini Series", provider = "Letterboxd")
            }
            val width = (332 * density).toInt()
            val height = (46 * density).toInt()
            row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            row.layout(0, 0, width, height)
            val value = (0 until row.childCount).map { row.getChildAt(it) }
                .filterIsInstance<TextView>().single { it.text.endsWith("Mini Series") }
            val text = value.text as Spanned
            val badges = text.getSpans(0, text.length, ReplacementSpan::class.java)
            assertEquals(2, badges.size)
            assertTrue(Layout.getDesiredWidth(text, value.paint) <= value.width)
            assertEquals("Library, Letterboxd, $name, Mini Series", row.contentDescription)
        }
    }
}
