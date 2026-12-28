package tv.lobbycard

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class RendererDeviceTest {
    @Test fun liquidBadgesMatchFreshDrawsAtEveryPosition() {
        val target = Bitmap.createBitmap(Backdrop.WIDTH, 221, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(target)
        val background = 0xff18202a.toInt()
        for (dark in listOf(false, true)) {
            fun glass() = BadgeGlass(target, BoxStyle(BoxFinish.LIQUID, dark = dark), 1f, 32f, false)
            fun drawRow(shared: BadgeGlass?): IntArray {
                target.eraseColor(background)
                // Match coordinates exactly, including antialiasing at the rounded corners.
                for (x in listOf(230f, 562f, 894f)) {
                    val box = shared ?: glass()
                    box.draw(canvas, x, 300f)
                    if (shared == null) box.recycle()
                }
                shared?.recycle()
                return IntArray(964 * 157).also { target.getPixels(it, 0, 964, 230, 32, 964, 157) }
            }
            val reference = drawRow(null)
            assertNotEquals(background, reference[78 * 964 + 150])
            assertArrayEquals(reference, drawRow(glass()))
        }
        target.recycle()
    }

    @Test fun renderOfflineWithBundledFontsAndMovieMetadata() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = Renderer(context)
        val film = filmDetails(true, JSONObject("""
            {"title":"Offline test","backdrop_path":"/sample.png","release_date":"2025-01-01",
             "overview":"A test of the bundled fonts and wallpaper renderer.","runtime":102}
        """), null)
        val bytes = ByteArrayOutputStream()
        val sample = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        sample.eraseColor(0xff366699.toInt())
        sample.compress(Bitmap.CompressFormat.PNG, 100, bytes)
        sample.recycle()
        val output = File.createTempFile("render", ".jpg", context.cacheDir)
        try {
            for (theme in Theme.entries) for (size in Resolution.entries) {
                renderer.render({ bytes.toByteArray() }, film, theme, output, size)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(output.path, bounds)
                assertEquals("image/jpeg", bounds.outMimeType)
                assertEquals(size.width, bounds.outWidth)
                assertEquals(size.height, bounds.outHeight)
                output.delete()
            }
        } finally {
            output.delete()
        }
    }
}
