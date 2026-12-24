package org.cryptomator.domain

import java.io.Closeable

/** One open file. Reads may be short, and return zero at EOF. Calls are serialized by the owner. */
interface RandomAccessReader : Closeable {
	val size: Long
	val isOpen: Boolean
	fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}
