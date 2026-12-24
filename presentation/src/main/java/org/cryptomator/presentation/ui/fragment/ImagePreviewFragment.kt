package org.cryptomator.presentation.ui.fragment

import android.net.Uri
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cryptomator.data.documents.LocalImageStreams
import org.cryptomator.presentation.databinding.FragmentImagePreviewBinding
import org.cryptomator.presentation.di.HasComponent
import org.cryptomator.presentation.di.component.ActivityComponent
import org.cryptomator.presentation.model.ImagePreviewFile
import org.cryptomator.presentation.presenter.ImagePreviewPresenter
import javax.inject.Inject

class ImagePreviewFragment : Fragment() {

	@Inject
	lateinit var presenter: ImagePreviewPresenter

	@Inject
	lateinit var localImages: dagger.Lazy<LocalImageStreams>

	private lateinit var binding: FragmentImagePreviewBinding

	private var imagePreviewFile: ImagePreviewFile? = null

	private var created: Boolean = false
	private var onViewCreatedCalled: Boolean = false

	private val clickDetector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {

		override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
			presenter.onImagePreviewClicked()
			return true
		}
	})

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
		binding = FragmentImagePreviewBinding.inflate(inflater, container, false)
		return binding.root
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		onViewCreatedCalled = true
	}

	override fun onStart() {
		super.onStart()

		if (!created) {
			((activity as HasComponent<*>).component as ActivityComponent)
				.inject(this)
		}

		if (onViewCreatedCalled) {
			setupView()
		}

		created = true
		onViewCreatedCalled = false
	}

	fun setupView() {
		imagePreviewFile = requireArguments().getParcelable(ARG_IMAGE_PREVIEW_FILE)
		imagePreviewFile?.let { file ->
			val uri = file.uri
			val documentId = file.cloudFileModel.localPreviewDocumentId
			when {
				uri == null -> presenter.onMissingImagePreviewFile(file)
				documentId != null -> showLocalImage(documentId, uri)
				else -> showImage(uri)
			}
		}

		binding.imageView.setOnTouchListener { _, event -> clickDetector.onTouchEvent(event) }
	}

	fun hideProgressBar() {
		binding.progressBar.visibility = View.GONE
	}

	private fun showImage(uri: Uri) {
		hideProgressBar()
		binding.imageView.orientation = SubsamplingScaleImageView.ORIENTATION_USE_EXIF
		binding.imageView.setImage(ImageSource.uri(uri))
	}

	private fun showLocalImage(documentId: String, uri: Uri) {
		viewLifecycleOwner.lifecycleScope.launch {
			var pending: GalleryImageDecoder? = null
			try {
				withContext(Dispatchers.IO) {
					localImages.get().read(documentId, { ensureActive() }) { stream, transform ->
						GalleryImageDecoder(stream, transform).also { pending = it }
					}
				}
				val decoder = pending
				if (decoder == null) {
					showImage(uri)
				} else {
					decoder.showIn(binding.imageView)
					pending = null
					hideProgressBar()
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				ensureActive()
				hideProgressBar()
				presenter.showError(e)
			} finally {
				pending?.recycle()
			}
		}
	}

	override fun onDestroyView() {
		binding.imageView.recycle()
		super.onDestroyView()
	}

	fun showAndUpdateImage(imagePreviewFile: ImagePreviewFile?) {
		this.imagePreviewFile = imagePreviewFile
		imagePreviewFile?.uri?.let(::showImage)
	}

	fun imagePreviewFile(): ImagePreviewFile? = imagePreviewFile

	companion object {

		private const val ARG_IMAGE_PREVIEW_FILE = "previewFile"

		fun newInstance(imagePreviewFile: ImagePreviewFile): ImagePreviewFragment {
			val args = Bundle()
			args.putParcelable(ARG_IMAGE_PREVIEW_FILE, imagePreviewFile)
			val fragment = ImagePreviewFragment()
			fragment.arguments = args
			return fragment
		}
	}

}
