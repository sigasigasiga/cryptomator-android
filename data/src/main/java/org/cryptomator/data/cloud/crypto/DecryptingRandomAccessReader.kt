package org.cryptomator.data.cloud.crypto

import org.cryptomator.cryptolib.api.Cryptor
import org.cryptomator.domain.RandomAccessReader
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer

/** Reads complete authenticated chunks, retaining only the last one for small adjacent reads. */
internal class DecryptingRandomAccessReader(
	private val source: RandomAccessReader,
	private val cryptor: Cryptor,
	private val unlocked: () -> Boolean = { true }
) : RandomAccessReader {
	private val content = cryptor.fileContentCryptor()
	private val headerSize = cryptor.fileHeaderCryptor().headerSize()
	private val cleartextChunkSize = content.cleartextChunkSize()
	private val ciphertextChunkSize = content.ciphertextChunkSize()
	private val ciphertextBuffer = ByteArray(ciphertextChunkSize)
	private val cleartextBuffer = ByteBuffer.allocate(cleartextChunkSize)
	private var cachedChunkIndex = -1L
	private var header = cryptor.fileHeaderCryptor().decryptHeader(readCiphertextFully(0, headerSize))
	override val size = content.cleartextSize(source.size - headerSize)
	override val isOpen: Boolean get() = header != null && !cryptor.isDestroyed && unlocked()

	private fun readCiphertextFully(position: Long, length: Int): ByteBuffer {
		var read = 0
		while (read < length) {
			val count = source.readAt(position + read, ciphertextBuffer, read, length - read)
			if (count <= 0) throw EOFException()
			read += count
		}
		return ByteBuffer.wrap(ciphertextBuffer, 0, length)
	}

	private fun checkOpen() {
		if (!isOpen) throw IOException("File stream closed")
	}

	override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
		require(position >= 0 && offset >= 0 && length >= 0 && offset <= buffer.size - length)
		checkOpen()
		var copied = 0
		while (copied < length && position + copied < size) {
			val chunkIndex = (position + copied) / cleartextChunkSize
			val start = ((position + copied) % cleartextChunkSize).toInt()
			if (chunkIndex != cachedChunkIndex) {
				val from = headerSize + chunkIndex * ciphertextChunkSize
				val ciphertext = readCiphertextFully(from, minOf(source.size - from, ciphertextChunkSize.toLong()).toInt())
				cachedChunkIndex = -1
				cleartextBuffer.clear()
				content.decryptChunk(ciphertext, cleartextBuffer, chunkIndex, header, true)
				cleartextBuffer.flip()
				cachedChunkIndex = chunkIndex
			}
			val count = minOf(length - copied, cleartextBuffer.limit() - start)
			if (count <= 0) throw EOFException()
			System.arraycopy(cleartextBuffer.array(), start, buffer, offset + copied, count)
			copied += count
		}
		checkOpen()
		return copied
	}

	override fun close() {
		header = null
		cleartextBuffer.array().fill(0)
		source.close()
	}
}
