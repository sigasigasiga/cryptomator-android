package org.cryptomator.data.documents

import android.content.Context
import android.media.ExifInterface
import org.cryptomator.cryptolib.api.Cryptor
import org.cryptomator.cryptolib.common.DecryptingReadableByteChannel
import org.cryptomator.data.cloud.crypto.CryptoFile
import org.cryptomator.data.cloud.crypto.Cryptors
import org.cryptomator.data.cloud.local.LocalStorageAccessFile
import org.cryptomator.data.repository.DispatchingCloudContentRepository
import org.cryptomator.domain.CloudType
import org.cryptomator.domain.exception.MissingCryptorException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import javax.inject.Inject

/** Opens the encrypted SAF file directly. A pending local edit must still be read through the documents provider. */
class LocalImageStreams @Inject constructor(
	private val context: Context,
	private val metadata: DocumentMetadataCache,
	private val copies: DocumentContentCache,
	private val scheduler: CloudTaskScheduler,
	private val repository: DispatchingCloudContentRepository,
	private val cryptors: Cryptors
) {
	fun <T : Any> read(documentId: String, checkActive: () -> Unit, decode: (InputStream, ExifTransform) -> T): T? {
		val path = metadata.path(documentId)
		require(path.vault.cloudType == CloudType.LOCAL) { "Expected a document in a local vault" }
		val document = metadata.requireCachedDocument(path)
		if (document.isCreating || metadata.hasUploadNotEnded(path)) return null
		if (copies.isPinned(path) || metadata.isOpenForWriting(requireNotNull(document.id))) return null

		val location = metadata.readFromCloud(path)
		return scheduler.download(path) {
			checkActive()
			val currentCryptor = cryptors[path.vault]
			val cryptor = currentCryptor.get()
			val current = location()
			val node = repository.file(metadata.parentFolder(current), current.name)
			val file = repository.metadata(node) as? CryptoFile ?: throw FileNotFoundException()
			val encrypted = file.cloudFile as? LocalStorageAccessFile ?: return@download null

			fun open(): DecryptingImageStream {
				checkActive()
				val source = context.contentResolver.openInputStream(encrypted.uri) ?: throw FileNotFoundException()
				return DecryptingImageStream(source, cryptor, file.size) {
					checkActive()
					if (cryptor.isDestroyed || currentCryptor.get() !== cryptor) throw MissingCryptorException()
				}
			}

			// EXIF and the region decoder both need the beginning, even when the provider only supplies a pipe.
			val transform = open().use { stream ->
				try {
					val exif = ExifInterface(stream)
					ExifTransform.forOrientation(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
				} catch (e: IOException) {
					ExifTransform.NONE
				} finally {
					stream.checkRead()
				}
			}
			open().use { stream ->
				val result = decode(stream, transform)
				stream.checkRead()
				result
			}
		}.await()
	}
}

/** Android's native image decoder can treat a failed read as EOF. Keep the failure for the caller. */
private class DecryptingImageStream(
	source: InputStream,
	cryptor: Cryptor,
	private val size: Long?,
	private val checkActive: () -> Unit
) : InputStream() {
	private val channel = DecryptingReadableByteChannel(Channels.newChannel(source), cryptor, true)
	private var failure: Exception? = null
	private var position = 0L
	private val single = ByteArray(1)

	fun checkRead() {
		failure?.let { throw it }
		if (!channel.isOpen) throw IOException("Image stream closed")
		checkActive()
	}

	override fun read(): Int = if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 0xff

	override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
		try {
			checkRead()
			if (length == 0) return 0
			val target = ByteBuffer.wrap(buffer, offset, length)
			// cryptolib can return zero once when the previous read ended exactly on a chunk boundary.
			var count: Int
			do {
				count = channel.read(target)
			} while (count == 0)
			if (count > 0) position += count
			if (count < 0 && size != null && position != size) throw IOException("Incomplete image")
			checkActive()
			return count
		} catch (e: Exception) {
			failure = e
			throw e
		}
	}

	override fun available(): Int = size?.let { (it - position).coerceIn(0, Int.MAX_VALUE.toLong()).toInt() } ?: 0

	override fun close() = channel.close()
}
