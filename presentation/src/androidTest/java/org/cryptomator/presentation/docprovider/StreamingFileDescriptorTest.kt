package org.cryptomator.presentation.docprovider

import android.system.Os
import androidx.test.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import org.cryptomator.domain.RandomAccessReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class StreamingFileDescriptorTest {

	@Test
	fun proxySupportsSeekingAndReleasesReader() {
		val closed = CountDownLatch(1)
		val reader = object : RandomAccessReader {
			override val size = (5L shl 30) + 10
			override val isOpen get() = closed.count > 0

			override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
				val count = minOf(length.toLong(), size - position).coerceAtLeast(0).toInt()
				repeat(count) { buffer[offset + it] = ((position + it) % 251).toByte() }
				return count
			}

			override fun close() = closed.countDown()
		}
		val proxy = StreamingFileDescriptor(reader) {}
		requireNotNull(proxy.open(InstrumentationRegistry.getTargetContext())).use { descriptor ->
			assertEquals(reader.size, descriptor.statSize)
			for (position in listOf(reader.size - 4, 1L)) {
				val result = ByteArray(4)
				assertEquals(4, Os.pread(descriptor.fileDescriptor, result, 0, 4, position))
				assertArrayEquals(ByteArray(4) { ((position + it) % 251).toByte() }, result)
			}
		}
		assertTrue(closed.await(5, TimeUnit.SECONDS))
	}
}
