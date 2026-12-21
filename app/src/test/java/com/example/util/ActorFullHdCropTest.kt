package com.example.util

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import coil.request.CachePolicy
import com.example.data.util.ActorPhotoFraming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActorFullHdCropTest {

    private lateinit var app: Application

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "actor_media").deleteRecursively()
        ProfileImageOptimizer.pruneOrphanedActorCache(app, emptySet())
        ProfileImageOptimizer.warmActorIndexAsync(app, forceReload = true)
    }

    @Test
    fun computeFullHdCropRect_producesStrictOneToOneSquareWithoutDownscaling() {
        val rect = ActorPhotoFraming.computeFullHdCropRect(
            sourceWidth = 4000,
            sourceHeight = 3000,
            posX = 50f,
            posY = 50f,
            zoom = 2.0f
        )
        // squareSide = 3000 / 2 = 1500; strict 1:1 native dimensions with no 16:9 expansion and no cap
        assertEquals(1500, rect.width)
        assertEquals(1500, rect.height)
        assertEquals(1500, rect.targetWidth)
        assertEquals(1500, rect.targetHeight)
        assertEquals(1250, rect.left)
        assertEquals(750, rect.top)
        assertEquals(0f, rect.residualBiasX, 0.001f)
        assertEquals(0f, rect.residualBiasY, 0.001f)
    }

    @Test
    fun computeFullHdCropRect_edgeClampingStaysStrictOneToOneWithZeroResidualBias() {
        val leftEdge = ActorPhotoFraming.computeFullHdCropRect(
            sourceWidth = 1920,
            sourceHeight = 1080,
            posX = 0f,
            posY = 0f,
            zoom = 1.0f
        )
        assertEquals(0, leftEdge.left)
        assertEquals(0, leftEdge.top)
        assertEquals(1080, leftEdge.width)
        assertEquals(1080, leftEdge.height)
        assertEquals(1080, leftEdge.targetWidth)
        assertEquals(1080, leftEdge.targetHeight)
        assertEquals(0f, leftEdge.residualBiasX, 0.001f)
        assertEquals(0f, leftEdge.residualBiasY, 0.001f)

        val rightEdge = ActorPhotoFraming.computeFullHdCropRect(
            sourceWidth = 1920,
            sourceHeight = 1080,
            posX = 100f,
            posY = 0f,
            zoom = 1.0f
        )
        assertEquals(840, rightEdge.left)
        assertEquals(1080, rightEdge.width)
        assertEquals(1080, rightEdge.height)
        assertEquals(0f, rightEdge.residualBiasX, 0.001f)
    }

    @Test
    fun computeFullHdCropRect_portraitProducesExactOneToOneSquare() {
        val portraitFull = ActorPhotoFraming.computeFullHdCropRect(
            sourceWidth = 1080,
            sourceHeight = 1920,
            posX = 50f,
            posY = 0f,
            zoom = 1.0f
        )
        assertEquals(1080, portraitFull.width)
        assertEquals(1080, portraitFull.height)
        assertEquals(1080, portraitFull.targetWidth)
        assertEquals(1080, portraitFull.targetHeight)

        val portraitZoomed = ActorPhotoFraming.computeFullHdCropRect(
            sourceWidth = 1080,
            sourceHeight = 1920,
            posX = 50f,
            posY = 25f,
            zoom = 2.5f
        )
        assertEquals(432, portraitZoomed.width)
        assertEquals(432, portraitZoomed.height)
        assertEquals(432, portraitZoomed.targetWidth)
        assertEquals(432, portraitZoomed.targetHeight)
    }

    @Test
    fun cropAndCompressActorFile_cropsExactOneToOneLosslesslyWithoutDownscalingOrCompression() {
        val tempDir = File(app.cacheDir, "crop_test_${System.nanoTime()}").apply { mkdirs() }
        val srcFile = File(tempDir, "source_4k.png")
        val outFile = File(tempDir, "cropped_1to1.img")

        // Paint left half exact Color.rgb(210, 42, 77) and right half Color.BLUE on a 3840x2160 canvas
        val exactLeftColor = Color.rgb(210, 42, 77)
        val bmp = Bitmap.createBitmap(3840, 2160, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        paint.color = exactLeftColor
        canvas.drawRect(0f, 0f, 1920f, 2160f, paint)
        paint.color = Color.BLUE
        canvas.drawRect(1920f, 0f, 3840f, 2160f, paint)
        FileOutputStream(srcFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        // zoom = 1.5 -> side = 2160 / 1.5 = 1440 (> 1080, must NOT be downscaled), posX = 0 -> left half only
        val result = ProfileImageOptimizer.cropAndCompressActorFile(
            sourceFile = srcFile,
            outputFile = outFile,
            posX = 0f,
            posY = 50f,
            zoom = 1.5f
        )
        requireNotNull(result)
        assertEquals(1440, result.width)
        assertEquals(1440, result.height)
        assertEquals(0f, result.residualBiasX, 0.001f)
        assertEquals(0f, result.residualBiasY, 0.001f)

        val outOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outFile.absolutePath, outOpts)
        assertEquals(1440, outOpts.outWidth)
        assertEquals(1440, outOpts.outHeight)
        assertTrue(
            "Expected lossless image/png or image/webp, got ${outOpts.outMimeType}",
            outOpts.outMimeType == "image/png" || outOpts.outMimeType == "image/webp"
        )
        assertTrue(
            "Cropped lossless output (${outFile.length()} B) must not exceed source (${srcFile.length()} B)",
            outFile.length() <= srcFile.length()
        )

        // Lossless pixel verification: exact RGB values must match bit-for-bit
        val decodedOut = BitmapFactory.decodeFile(outFile.absolutePath)
        assertEquals(exactLeftColor, decodedOut.getPixel(500, 720))
        decodedOut.recycle()
        tempDir.deleteRecursively()
    }

    @Test
    fun cropAndCompressActorFile_preservesOriginalBytesVerbatimWhenAlreadyExactOneToOne() {
        val tempDir = File(app.cacheDir, "verbatim_test_${System.nanoTime()}").apply { mkdirs() }
        val srcFile = File(tempDir, "square_orig.jpg")
        val outFile = File(tempDir, "square_out.img")

        val bmp = Bitmap.createBitmap(1200, 1200, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.MAGENTA)
        FileOutputStream(srcFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()

        val result = ProfileImageOptimizer.cropAndCompressActorFile(
            sourceFile = srcFile,
            outputFile = outFile,
            posX = 50f,
            posY = 0f,
            zoom = 1.0f
        )
        requireNotNull(result)
        assertEquals(1200, result.width)
        assertEquals(1200, result.height)
        assertTrue(srcFile.readBytes().contentEquals(outFile.readBytes()))
        tempDir.deleteRecursively()
    }

    @Test
    fun resolveActorDisplay_preventsDoubleZoomForCroppedCacheAndIsolatesFramingKeys() {
        val url = "https://cdn.example.com/performer/photo.jpg"
        val dir = File(app.filesDir, "actor_media").apply { mkdirs() }
        val key = ProfileImageOptimizer.actorFramingKey(url, posX = 10f, posY = 20f, zoom = 2.2f)!!
        val cachedFile = File(dir, "act_${key}.img").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        File(dir, "act_${key}.meta").writeText("0.0,0.0")
        ProfileImageOptimizer.warmActorIndexAsync(app, forceReload = true)

        val matchedDisplay = ProfileImageOptimizer.resolveActorDisplay(
            context = app,
            rawUrl = url,
            posX = 10f,
            posY = 20f,
            zoom = 2.2f,
            sizePx = 256
        )
        assertTrue(matchedDisplay.isCroppedLocalCache)
        assertEquals(1.0f, matchedDisplay.zoom, 0.001f)
        assertEquals(0.0f, matchedDisplay.biasX, 0.001f)
        assertEquals(0.0f, matchedDisplay.biasY, 0.001f)
        assertEquals(cachedFile.absolutePath, (matchedDisplay.request.data as File).absolutePath)
        assertEquals(CachePolicy.DISABLED, matchedDisplay.request.diskCachePolicy)

        // Different framing sliders on the same URL must NOT hit the stale crop
        val differentFraming = ProfileImageOptimizer.resolveActorDisplay(
            context = app,
            rawUrl = url,
            posX = 80f,
            posY = 20f,
            zoom = 2.2f,
            sizePx = 256
        )
        assertFalse(differentFraming.isCroppedLocalCache)
        assertEquals(2.2f, differentFraming.zoom, 0.001f)
        assertEquals(0.6f, differentFraming.biasX, 0.001f)
        assertEquals(url, differentFraming.request.data)

        // Ephemeral Adjust Photo preview request bypasses cropped local file and disables disk persistence
        val previewReq = ProfileImageOptimizer.buildActorOriginalPreviewRequest(app, url, sizePx = 1024)
        assertEquals(url, previewReq.data)
        assertEquals(CachePolicy.DISABLED, previewReq.diskCachePolicy)
        assertEquals(CachePolicy.ENABLED, previewReq.memoryCachePolicy)

        // Pruning orphaned files keeps active framing key and removes legacy/unused files
        val legacyFile = File(dir, "act_legacy_uncropped_key.img").apply { writeBytes(byteArrayOf(9, 9)) }
        ProfileImageOptimizer.pruneOrphanedActorCache(app, setOf(key))
        assertTrue(cachedFile.exists())
        assertFalse(legacyFile.exists())
    }

    private fun buildTexturedPortraitBitmap(width: Int, height: Int): Bitmap {
        val rng = java.util.Random(42L)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val baseR = (x * 255) / width
                val baseG = (y * 255) / height
                val baseB = ((x xor y) and 0xFF)
                val noise = rng.nextInt(32) - 16
                val r = (baseR + noise).coerceIn(0, 255)
                val g = (baseG + noise).coerceIn(0, 255)
                val b = (baseB + noise).coerceIn(0, 255)
                pixels[rowOffset + x] = Color.rgb(r, g, b)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    @Test
    fun cropAndCompressActorFile_jpegStaysJpegAndShrinksProportionallyWithoutBlurryLoss() {
        val tempDir = File(app.cacheDir, "jpeg_smart_${System.nanoTime()}").apply { mkdirs() }
        val srcFile = File(tempDir, "portrait.jpg")
        val outDefaultFile = File(tempDir, "cropped_default.img")
        val outZoomedFile = File(tempDir, "cropped_zoomed.img")

        val bmp = buildTexturedPortraitBitmap(1200, 1800)
        FileOutputStream(srcFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bmp.recycle()
        val srcSize = srcFile.length()
        assertTrue(srcSize > 50_000L)

        // Unmodified default actor photo (posX=50, posY=0, zoom=1.0) -> top 1200x1200 square (66.7% area)
        val defaultCrop = ProfileImageOptimizer.cropAndCompressActorFile(
            sourceFile = srcFile,
            outputFile = outDefaultFile,
            posX = ActorPhotoFraming.DEFAULT_POS_X,
            posY = ActorPhotoFraming.DEFAULT_POS_Y,
            zoom = ActorPhotoFraming.DEFAULT_ZOOM
        )
        requireNotNull(defaultCrop)
        assertEquals(0, defaultCrop.left)
        assertEquals(0, defaultCrop.top)
        assertEquals(1200, defaultCrop.width)
        assertEquals(1200, defaultCrop.height)

        val defaultOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outDefaultFile.absolutePath, defaultOpts)
        assertEquals(1200, defaultOpts.outWidth)
        assertEquals(1200, defaultOpts.outHeight)
        assertEquals("image/jpeg", defaultOpts.outMimeType)
        assertTrue(
            "Default cropped JPEG (${outDefaultFile.length()} B) must be smaller than source ($srcSize B)",
            outDefaultFile.length() < srcSize
        )

        // Adjusted zoomed crop (zoom=2.0) -> 600x600 square (16.7% area)
        val zoomedCrop = ProfileImageOptimizer.cropAndCompressActorFile(
            sourceFile = srcFile,
            outputFile = outZoomedFile,
            posX = 50f,
            posY = 50f,
            zoom = 2.0f
        )
        requireNotNull(zoomedCrop)
        assertEquals(600, zoomedCrop.width)
        assertEquals(600, zoomedCrop.height)
        val zoomedOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(outZoomedFile.absolutePath, zoomedOpts)
        assertEquals("image/jpeg", zoomedOpts.outMimeType)
        assertTrue(
            "Zoomed cropped JPEG (${outZoomedFile.length()} B) must be substantially smaller than default crop (${outDefaultFile.length()} B)",
            outZoomedFile.length() < outDefaultFile.length()
        )
        assertTrue(
            "Zoomed cropped JPEG (${outZoomedFile.length()} B) must be < 35% of source ($srcSize B)",
            outZoomedFile.length() < (srcSize * 0.35).toLong()
        )
        tempDir.deleteRecursively()
    }

    @Test
    fun computeCardCropRect_handlesRectangularCardAspectRatioAndNaNSafely() {
        val bannerRect = ActorPhotoFraming.computeCardCropRect(
            sourceWidth = 1600,
            sourceHeight = 1200,
            posX = 50f,
            posY = 50f,
            zoom = 1.0f,
            targetAspectRatio = 16f / 9f
        )
        assertEquals(1600, bannerRect.width)
        assertEquals(900, bannerRect.height)
        assertEquals(0, bannerRect.left)
        assertEquals(150, bannerRect.top)

        val safeRect = ActorPhotoFraming.computeCardCropRect(
            sourceWidth = 1000,
            sourceHeight = 1000,
            posX = Float.NaN,
            posY = Float.POSITIVE_INFINITY,
            zoom = Float.NaN,
            targetAspectRatio = Float.NaN
        )
        assertEquals(1000, safeRect.width)
        assertEquals(1000, safeRect.height)
        assertEquals(0, safeRect.left)
        assertEquals(0, safeRect.top)
    }

    @Test
    fun cropAndCompressActorFile_onePixelOffSquareCopiesVerbatimAndSniffsFormats() {
        val tempDir = File(app.cacheDir, "verbatim_1px_${System.nanoTime()}").apply { mkdirs() }
        val srcJpg = File(tempDir, "almost_square.jpg")
        val outJpg = File(tempDir, "almost_square_out.img")

        val bmp = Bitmap.createBitmap(1000, 1001, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.DKGRAY)
        FileOutputStream(srcJpg).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bmp.recycle()

        val result = ProfileImageOptimizer.cropAndCompressActorFile(
            sourceFile = srcJpg,
            outputFile = outJpg,
            posX = 50f,
            posY = 0f,
            zoom = 1.0f
        )
        requireNotNull(result)
        assertTrue(
            "1px-off-square unzoomed image should preserve original bytes verbatim without re-encoding",
            srcJpg.readBytes().contentEquals(outJpg.readBytes())
        )
        assertEquals(
            ProfileImageOptimizer.SourceImageFormat.JPEG,
            ProfileImageOptimizer.detectSourceImageFormat(srcJpg, null)
        )
        val fakeWebpLossless = File(tempDir, "test_vp8l.img").apply {
            writeBytes("RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBPVP8L".toByteArray() + byteArrayOf(0, 0, 0, 0))
        }
        assertEquals(
            ProfileImageOptimizer.SourceImageFormat.WEBP_LOSSLESS,
            ProfileImageOptimizer.detectSourceImageFormat(fakeWebpLossless, null)
        )
        val fakeWebpLossy = File(tempDir, "test_vp8.img").apply {
            writeBytes("RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBPVP8 ".toByteArray() + byteArrayOf(0, 0, 0, 0))
        }
        assertEquals(
            ProfileImageOptimizer.SourceImageFormat.WEBP_LOSSY,
            ProfileImageOptimizer.detectSourceImageFormat(fakeWebpLossy, null)
        )
        tempDir.deleteRecursively()
    }
}
