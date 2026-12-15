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
	private val clearSize = content.cleartextChunkSize()
	private val cipherSize = content.ciphertextChunkSize()
	private val encrypted = ByteArray(cipherSize)
	private val clear = ByteBuffer.allocate(clearSize)
	private var cachedIndex = -1L
	private var header = cryptor.fileHeaderCryptor().decryptHeader(readFully(0, headerSize))
	override val size = content.cleartextSize(source.size - headerSize)
	override val isOpen: Boolean get() = header != null && !cryptor.isDestroyed && unlocked()

	private fun readFully(position: Long, length: Int): ByteBuffer {
		var read = 0
		while (read < length) {
			val count = source.readAt(position + read, encrypted, read, length - read)
			if (count <= 0) throw EOFException()
			read += count
		}
		return ByteBuffer.wrap(encrypted, 0, length)
	}

	private fun checkOpen() {
		if (!isOpen) throw IOException("Video stream closed")
	}

	override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
		require(position >= 0 && offset >= 0 && length >= 0 && offset <= buffer.size - length)
		checkOpen()
		var copied = 0
		while (copied < length && position + copied < size) {
			val index = (position + copied) / clearSize
			val start = ((position + copied) % clearSize).toInt()
			if (index != cachedIndex) {
				val from = headerSize + index * cipherSize
				val ciphertext = readFully(from, minOf(source.size - from, cipherSize.toLong()).toInt())
				cachedIndex = -1
				clear.clear()
				content.decryptChunk(ciphertext, clear, index, header, true)
				clear.flip()
				cachedIndex = index
			}
			val count = minOf(length - copied, clear.limit() - start)
			if (count <= 0) throw EOFException()
			System.arraycopy(clear.array(), start, buffer, offset + copied, count)
			copied += count
		}
		checkOpen()
		return copied
	}

	override fun close() {
		header = null
		clear.array().fill(0)
		source.close()
	}
}
