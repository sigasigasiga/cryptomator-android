package org.cryptomator.data.cloud.local

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.cryptomator.domain.RandomAccessReader

internal class LocalRandomAccessReader private constructor(
	private val descriptor: ParcelFileDescriptor,
	override val size: Long
) : RandomAccessReader {
	override val isOpen: Boolean get() = descriptor.fileDescriptor.valid()

	override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
		return Os.pread(descriptor.fileDescriptor, buffer, offset, length, position)
	}

	override fun close() = descriptor.close()

	companion object {
		/** SAF providers may return a pipe, even for a folder selected as local storage. */
		fun open(resolver: ContentResolver, uri: Uri, signal: CancellationSignal?): LocalRandomAccessReader? {
			val descriptor = resolver.openFileDescriptor(uri, "r", signal) ?: return null
			try {
				val size = descriptor.statSize
				if (size >= 0) {
					Os.lseek(descriptor.fileDescriptor, 0, OsConstants.SEEK_CUR)
					return LocalRandomAccessReader(descriptor, size)
				}
			} catch (e: ErrnoException) {
				if (e.errno != OsConstants.ESPIPE) {
					descriptor.close()
					throw e
				}
			}
			descriptor.close()
			return null
		}
	}
}
