package org.cryptomator.presentation.ui.fragment

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.media.ExifInterface
import androidx.test.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import org.cryptomator.data.documents.ExifTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class GalleryImageDecoderTest {

	@Test
	fun smallImageUsesTheStreamDecoderForDisplayAndZoom() {
		val png = ByteArrayOutputStream()
		Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888).apply {
			eraseColor(Color.RED)
			compress(Bitmap.CompressFormat.PNG, 100, png)
			recycle()
		}
		val transform = ExifTransform.forOrientation(ExifInterface.ORIENTATION_TRANSPOSE)
		val decoder = png.toByteArray().inputStream().use { GalleryImageDecoder(it, transform) }
		val loaded = CountDownLatch(1)
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		lateinit var view: SubsamplingScaleImageView
		instrumentation.runOnMainSync {
			view = SubsamplingScaleImageView(instrumentation.targetContext)
			view.layout(0, 0, 120, 160)
			view.setMaxTileSize(512)
			view.setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
				override fun onImageLoaded() = loaded.countDown()
			})
			decoder.showIn(view)
		}
		try {
			assertTrue(loaded.await(10, TimeUnit.SECONDS))
			instrumentation.runOnMainSync {
				assertEquals(90, view.appliedOrientation)
				assertEquals(-1f, view.scaleX, 0f)
			}
			val tile = decoder.decodeRegion(Rect(20, 10, 40, 50), 2)
			assertEquals(10, tile.width)
			assertEquals(20, tile.height)
			assertEquals(Color.RED, tile.getPixel(0, 0))
			tile.recycle()
		} finally {
			instrumentation.runOnMainSync { view.recycle() }
		}
		assertFalse(decoder.isReady)
	}
}
