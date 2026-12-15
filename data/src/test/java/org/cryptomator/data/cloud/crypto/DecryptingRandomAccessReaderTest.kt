package org.cryptomator.data.cloud.crypto

import org.cryptomator.cryptolib.api.AuthenticationFailedException
import org.cryptomator.cryptolib.api.Cryptor
import org.cryptomator.cryptolib.api.CryptorProvider
import org.cryptomator.cryptolib.api.Masterkey
import org.cryptomator.cryptolib.common.EncryptingWritableByteChannel
import org.cryptomator.domain.RandomAccessReader
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.security.SecureRandom
import kotlin.random.Random

class DecryptingRandomAccessReaderTest {

	private fun cryptor(scheme: CryptorProvider.Scheme = CryptorProvider.Scheme.SIV_GCM): Cryptor =
		CryptorProvider.forScheme(scheme).provide(Masterkey(ByteArray(64)), SecureRandom())

	private class Source(val bytes: ByteArray) : RandomAccessReader {
		override val size = bytes.size.toLong()
		override var isOpen = true
		var transferred = 0

		override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
			val start = position.toInt()
			val count = minOf(length, bytes.size - start, 991)
			bytes.copyInto(buffer, offset, start, start + count)
			transferred += count
			return count
		}

		override fun close() {
			isOpen = false
		}
	}

	private fun encrypt(cryptor: Cryptor, bytes: ByteArray): Source {
		val out = ByteArrayOutputStream()
		EncryptingWritableByteChannel(Channels.newChannel(out), cryptor).use { channel ->
			val buffer = ByteBuffer.wrap(bytes)
			while (buffer.hasRemaining()) channel.write(buffer)
		}
		return Source(out.toByteArray())
	}

	@Test
	fun seeksAcrossChunksAndReadsShortTailWithoutReadingPrefix() {
		for (scheme in CryptorProvider.Scheme.values()) {
			cryptor(scheme).use { cryptor ->
				val chunk = cryptor.fileContentCryptor().cleartextChunkSize()
				val plain = Random(42).nextBytes(6 * chunk + 51)
				val source = encrypt(cryptor, plain)
				DecryptingRandomAccessReader(source, cryptor).use { reader ->
					assertEquals(plain.size.toLong(), reader.size)
					assertEquals(cryptor.fileHeaderCryptor().headerSize(), source.transferred)
					val tail = ByteArray(60)
					assertEquals(51, reader.readAt(6L * chunk, tail, 3, 57))
					assertArrayEquals(plain.takeLast(51).toByteArray(), tail.copyOfRange(3, 54))
					assertTrue(source.transferred < chunk)
					val before = source.transferred
					assertEquals(1, reader.readAt(reader.size - 1, tail, 0, 1))
					assertEquals(before, source.transferred)
					assertEquals(0, reader.readAt(reader.size, tail, 0, 2))
					assertEquals(0, reader.readAt(1L shl 33, tail, 0, 2))
					val result = ByteArray(chunk + 15)
					assertEquals(result.size, reader.readAt(chunk - 5L, result, 0, result.size))
					assertArrayEquals(plain.copyOfRange(chunk - 5, 2 * chunk + 10), result)
				}
				assertFalse(source.isOpen)
			}
		}
	}

	@Test
	fun readsPastFourGiBWithoutAllocatingTheWholeFile() {
		cryptor().use { cryptor ->
			val content = cryptor.fileContentCryptor()
			val headers = cryptor.fileHeaderCryptor()
			val header = headers.create()
			val position = 5L shl 30
			val index = position / content.cleartextChunkSize()
			val cipherStart = headers.headerSize() + index * content.ciphertextChunkSize()
			val plain = byteArrayOf(7, 8, 9)
			val tail = content.encryptChunk(ByteBuffer.wrap(plain), index, header)
			val source = object : RandomAccessReader {
				override val size = cipherStart + tail.remaining()
				override val isOpen = true
				override fun close() = Unit

				override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
					val part = when (position) {
						0L -> headers.encryptHeader(header)
						cipherStart -> tail
						else -> error("Unexpected read at $position")
					}
					part.get(buffer, offset, length)
					return length
				}
			}
			DecryptingRandomAccessReader(source, cryptor).use { reader ->
				assertEquals(position + 3, reader.size)
				val result = ByteArray(3)
				assertEquals(3, reader.readAt(position, result, 0, 3))
				assertArrayEquals(plain, result)
			}
		}
	}

	@Test
	fun rejectsTamperedChunk() {
		cryptor().use { cryptor ->
			val source = encrypt(cryptor, ByteArray(100))
			source.bytes[source.bytes.lastIndex]++
			DecryptingRandomAccessReader(source, cryptor).use { reader ->
				assertThrows(AuthenticationFailedException::class.java) { reader.readAt(0, ByteArray(5), 0, 5) }
			}
		}
	}

	@Test
	fun lockPreventsReadingEvenTheBufferedChunk() {
		val cryptor = cryptor()
		DecryptingRandomAccessReader(encrypt(cryptor, ByteArray(100)), cryptor).use { reader ->
			assertEquals(5, reader.readAt(0, ByteArray(5), 0, 5))
			cryptor.destroy()
			assertFalse(reader.isOpen)
			assertThrows(IOException::class.java) { reader.readAt(0, ByteArray(5), 0, 5) }
		}
	}
}
