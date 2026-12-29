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
    @Test fun artworkOnlyKeepsBrightnessAndSkipsForegroundInPreviewAndOutput() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = Renderer(context)
        val film = filmDetails(true, JSONObject("""{"title":"Visible title","backdrop_path":"/sample.png"}"""), null)
        val art = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val grey = 0xffb4b4b4.toInt()
        art.eraseColor(grey)
        val input = Renderer.Preview(film, art)
        val bytes = ByteArrayOutputStream().also { art.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val output = File.createTempFile("art", ".jpg", context.cacheDir)
        try {
            for (theme in Theme.entries) {
                val clean = Look(artworkOnly = true)
                val preview = renderer.preview(input, theme, clean, closeUp = true)
                val pixels = IntArray(preview.width * preview.height)
                preview.getPixels(pixels, 0, preview.width, 0, 0, preview.width, preview.height)
                assertEquals(0, pixels.count { it != grey })
                preview.recycle()
                val withInfo = renderer.preview(input, theme, Look(gradientEnabled = false))
                withInfo.getPixels(pixels, 0, withInfo.width, 0, 0, withInfo.width, withInfo.height)
                assertEquals(grey, pixels.last())
                assertNotEquals(0, pixels.count { it != grey })
                withInfo.recycle()
                renderer.render({ path ->
                    assertEquals(film.backdrop, path)
                    bytes
                }, film.copy(logo = "/unused.png"), theme, output, Resolution.HD, clean)
                val result = BitmapFactory.decodeFile(output.path)
                val row = IntArray(result.width)
                for (y in 0 until result.height) {
                    result.getPixels(row, 0, row.size, 0, y, row.size, 1)
                    check(row.all { it == grey }) { "Unexpected overlay at y=$y" }
                }
                result.recycle()
            }
            val styled = renderer.preview(input, Theme.DARK, Look(showInformation = false, gradient = 0))
            assertEquals(0xff000000.toInt(), styled.getPixel(0, 539))
            assertNotEquals(grey, styled.getPixel(600, 150))
            styled.recycle()
        } finally {
            art.recycle()
            output.delete()
        }
    }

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
