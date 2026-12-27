package org.cryptomator.presentation.ui.fragment

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import org.cryptomator.data.documents.ExifTransform
import java.io.IOException
import java.io.InputStream

/** BitmapRegionDecoder consumes the stream during construction and keeps the encoded image for zooming. */
internal class GalleryImageDecoder(stream: InputStream, private val transform: ExifTransform) : ImageRegionDecoder {

	@Suppress("DEPRECATION") // The one-argument overload requires API 31.
	private val decoder = BitmapRegionDecoder.newInstance(stream, false) ?: throw IOException("Unsupported image")

	fun showIn(view: SubsamplingScaleImageView) {
		view.orientation = transform.rotationDegrees
		view.scaleX = if (transform.flipHorizontal) -1f else 1f
		view.scaleY = if (transform.flipVertical) -1f else 1f
		view.setRegionDecoderFactory { this }
		// The view otherwise reopens the URI for EXIF and switches to a full bitmap decoder for small images.
		view.setImage(ImageSource.uri(Uri.EMPTY).region(Rect(0, 0, decoder.width, decoder.height)))
	}

	override fun init(context: Context, uri: Uri) = Point(decoder.width, decoder.height)

	override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap {
		val options = BitmapFactory.Options().apply {
			inSampleSize = sampleSize
			inPreferredConfig = SubsamplingScaleImageView.getPreferredBitmapConfig() ?: Bitmap.Config.RGB_565
		}
		return decoder.decodeRegion(sRect, options) ?: throw IOException("Unable to decode image region")
	}

	override fun isReady() = !decoder.isRecycled

	override fun recycle() = decoder.recycle()
}
