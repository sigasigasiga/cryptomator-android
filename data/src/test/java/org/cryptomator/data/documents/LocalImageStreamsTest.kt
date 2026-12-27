package org.cryptomator.data.documents

import android.content.ContentResolver
import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import org.cryptomator.cryptolib.api.Cryptor
import org.cryptomator.cryptolib.api.CryptorProvider
import org.cryptomator.cryptolib.api.Masterkey
import org.cryptomator.cryptolib.common.EncryptingWritableByteChannel
import org.cryptomator.data.cloud.crypto.CryptoFile
import org.cryptomator.data.cloud.crypto.Cryptors
import org.cryptomator.data.cloud.crypto.RootCryptoFolder
import org.cryptomator.data.cloud.local.LocalStorageAccessFile
import org.cryptomator.data.db.entities.DocumentMetadataEntity
import org.cryptomator.data.repository.DispatchingCloudContentRepository
import org.cryptomator.domain.CloudType
import org.cryptomator.domain.Vault
import org.cryptomator.domain.VaultPath
import org.cryptomator.domain.exception.MissingCryptorException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.security.SecureRandom
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import kotlin.random.Random

class LocalImageStreamsTest {

	private val vault = Vault.aVault().withId(1L).withName("vault").withPath("/vault").withCloudType(CloudType.LOCAL).withPosition(0).withUnlocked(true).build()
	private val path = VaultPath(vault, "image.jpg")
	private val resolver: ContentResolver = mock()
	private val context: Context = mock { on { contentResolver } doReturn resolver }
	private val metadata: DocumentMetadataCache = mock()
	private val copies: DocumentContentCache = mock()
	private val repository: DispatchingCloudContentRepository = mock()
	private val cryptors = Cryptors.Default()
	private val direct = Executor { it.run() }
	private val streams = LocalImageStreams(context, metadata, copies, CloudTaskScheduler(direct, direct, direct), repository, cryptors)

	init {
		whenever(metadata.path("1:2")).thenReturn(path)
		whenever(metadata.requireCachedDocument(path)).thenReturn(DocumentMetadataEntity().apply { id = 2 })
		whenever(metadata.isOpenForWriting).thenReturn { false }
	}

	@Test
	fun `a remote document violates the local stream precondition`() {
		val remote = Vault.aCopyOf(vault).withId(2L).withCloudType(CloudType.WEBDAV).build()
		whenever(metadata.path("2:3")).thenReturn(VaultPath(remote, "remote.jpg"))

		assertThrows<IllegalArgumentException> {
			streams.read("2:3", {}) { _, _ -> error("remote document") }
		}
		verifyNoInteractions(copies, repository, resolver)
	}

	@ParameterizedTest
	@EnumSource(CryptorProvider.Scheme::class)
	fun `the gallery reads the authenticated SAF stream incrementally without preparing a copy`(scheme: CryptorProvider.Scheme) {
		cryptor(scheme).use { cryptor ->
			val chunk = cryptor.fileContentCryptor().cleartextChunkSize()
			val bytes = Random(42).nextBytes(3 * chunk + 17)
			val sources = givenImage(cryptor, bytes)
			mockConstruction(ExifInterface::class.java).use {
				val decoded = streams.read("1:2", {}) { input, _ ->
					assertEquals(bytes.size, input.available())
					assertEquals(bytes[0].toInt() and 0xff, input.read())
					assertTrue(sources.last().available() > chunk)
					input.readBytes()
				}
				assertArrayEquals(bytes.copyOfRange(1, bytes.size), decoded)
			}
			assertEquals(2, sources.size)
			assertTrue(sources.all { it.closed })
			verify(copies).isPinned(path)
			verifyNoMoreInteractions(copies)
		}
	}

	@Test
	fun `a lock stops reads even from a buffered chunk and closes the source`() {
		cryptor().use { cryptor ->
			val sources = givenImage(cryptor, ByteArray(100))
			mockConstruction(ExifInterface::class.java).use {
				assertThrows<MissingCryptorException> {
					streams.read("1:2", {}) { input, _ ->
						input.read()
						cryptors.remove(vault)
						input.read()
					}
				}
			}
			assertTrue(sources.last().closed)
		}
	}

	@Test
	fun `an authentication failure is reported even when the decoder ignores it`() {
		cryptor().use { cryptor ->
			val sources = givenImage(cryptor, ByteArray(123), corrupt = true)
			mockConstruction(ExifInterface::class.java).use {
				assertThrows<IOException> {
					streams.read("1:2", {}) { input, _ -> runCatching { input.read() } }
				}
			}
			assertTrue(sources.last().closed)
		}
	}

	@Test
	fun `leaving the page cancels the next read and releases the encrypted file`() {
		cryptor().use { cryptor ->
			val sources = givenImage(cryptor, ByteArray(100))
			var cancelled = false
			mockConstruction(ExifInterface::class.java).use {
				assertThrows<CancellationException> {
					streams.read("1:2", { if (cancelled) throw CancellationException() }) { input, _ ->
						input.read()
						cancelled = true
						input.read()
					}
				}
			}
			assertTrue(sources.last().closed)
		}
	}

	@Test
	fun `pending uploads and active editors use the existing document instead of stale ciphertext`() {
		whenever(metadata.hasUploadNotEnded(path)).thenReturn(true, false)
		assertNull(streams.read("1:2", {}) { _, _ -> error("pending upload") })
		whenever(copies.isPinned(path)).thenReturn(true, false)
		assertNull(streams.read("1:2", {}) { _, _ -> error("pinned") })
		whenever(metadata.isOpenForWriting).thenReturn { true }
		assertNull(streams.read("1:2", {}) { _, _ -> error("writing") })
		verifyNoInteractions(repository, resolver)
	}

	private fun cryptor(scheme: CryptorProvider.Scheme = CryptorProvider.Scheme.SIV_GCM) =
		CryptorProvider.forScheme(scheme).provide(Masterkey(ByteArray(64)), SecureRandom())

	private fun givenImage(cryptor: Cryptor, bytes: ByteArray, corrupt: Boolean = false): List<Source> {
		cryptors.putIfAbsent(vault, cryptor)
		val output = ByteArrayOutputStream()
		EncryptingWritableByteChannel(Channels.newChannel(output), cryptor).use { channel ->
			val buffer = ByteBuffer.wrap(bytes)
			while (buffer.hasRemaining()) channel.write(buffer)
		}
		val ciphertext = output.toByteArray()
		if (corrupt) ciphertext[ciphertext.lastIndex]++
		val uri: Uri = mock()
		val encrypted: LocalStorageAccessFile = mock { on { this.uri } doReturn uri }
		val root = RootCryptoFolder(mock())
		val image = CryptoFile(root, path.name, path.path, bytes.size.toLong(), encrypted)
		doAnswer { { path } }.whenever(metadata).readFromCloud(path)
		whenever(metadata.parentFolder(path)).thenReturn(root)
		whenever(repository.file(root, path.name)).thenReturn(image)
		whenever(repository.metadata(image)).thenReturn(image)
		val sources = mutableListOf<Source>()
		whenever(resolver.openInputStream(uri)).thenAnswer { Source(ciphertext).also(sources::add) }
		return sources
	}

	private class Source(bytes: ByteArray) : ByteArrayInputStream(bytes) {
		var closed = false
		override fun close() {
			closed = true
			super.close()
		}
	}
}
