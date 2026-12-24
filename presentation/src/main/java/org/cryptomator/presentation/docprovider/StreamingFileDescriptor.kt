package org.cryptomator.presentation.docprovider

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import org.cryptomator.domain.RandomAccessReader
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** All FUSE reads and releases run off the main thread, independently of document saves. */
internal class StreamingFileDescriptor(
	private val reader: RandomAccessReader,
	private val used: () -> Unit
) : ProxyFileDescriptorCallback() {

	override fun onGetSize() = reader.size

	override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
		try {
			val count = reader.readAt(offset, data, 0, size)
			if (count > 0) used()
			return count
		} catch (e: Exception) {
			data.fill(0)
			onRelease()
			throw ErrnoException("read", OsConstants.EIO, e)
		}
	}

	override fun onRelease() {
		if (active.remove(this)) {
			runCatching { reader.close() }
		}
	}

	/** Some devices cannot mount a proxy descriptor. Fall back to normal opening in that case. */
	fun open(context: Context): ParcelFileDescriptor? {
		active.add(this)
		try {
			val storage = context.getSystemService(StorageManager::class.java)!!
			return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, this, handler)
		} catch (e: IOException) {
			onRelease()
			return null
		} catch (e: RuntimeException) {
			onRelease()
			throw e
		}
	}

	companion object {
		private val handler by lazy { Handler(HandlerThread("VaultFileReads").apply { start() }.looper) }
		private val active = ConcurrentHashMap.newKeySet<StreamingFileDescriptor>()

		@JvmStatic
		fun closeLocked() {
			if (active.isNotEmpty()) {
				handler.post { active.filter { !it.reader.isOpen }.forEach { it.onRelease() } }
			}
		}
	}
}
