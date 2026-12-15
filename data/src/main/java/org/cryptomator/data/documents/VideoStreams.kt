package org.cryptomator.data.documents

import android.content.Context
import android.os.CancellationSignal
import org.cryptomator.data.cloud.crypto.CryptoFile
import org.cryptomator.data.cloud.crypto.Cryptors
import org.cryptomator.data.cloud.crypto.DecryptingRandomAccessReader
import org.cryptomator.data.cloud.local.LocalRandomAccessReader
import org.cryptomator.data.cloud.local.LocalStorageAccessFile
import org.cryptomator.data.repository.DispatchingCloudContentRepository
import org.cryptomator.domain.CloudType
import org.cryptomator.domain.RandomAccessReader
import org.cryptomator.domain.VaultPath
import java.io.FileNotFoundException
import javax.inject.Inject

class VideoStreams @Inject constructor(
	private val context: Context,
	private val metadata: DocumentMetadataCache,
	private val scheduler: CloudTaskScheduler,
	private val repository: DispatchingCloudContentRepository,
	private val cryptors: Cryptors
) {
	/** Null selects the regular documents cache, including for a newer pending local write. */
	fun open(path: VaultPath, signal: CancellationSignal?): RandomAccessReader? {
		if (path.vault.cloudType != CloudType.LOCAL) return null
		val document = metadata.cachedDocument(path) ?: return null
		if (!document.mimeType.startsWith("video/") || metadata.hasUploadNotEnded(path)) return null
		if (document.isCreating || metadata.isOpenForWriting(requireNotNull(document.id))) return null

		val location = metadata.readFromCloud(path)
		val file = scheduler.download(path) {
			signal?.throwIfCanceled()
			val current = location()
			val node = repository.file(metadata.parentFolder(current), current.name)
			repository.metadata(node) as? CryptoFile ?: throw FileNotFoundException()
		}.await(signal)

		val cryptor = cryptors[path.vault].get()
		val source = when (val encrypted = file.cloudFile) {
			is LocalStorageAccessFile -> LocalRandomAccessReader.open(context.contentResolver, encrypted.uri, signal)
			else -> null
		} ?: return null
		try {
			signal?.throwIfCanceled()
			return DecryptingRandomAccessReader(source, cryptor) { cryptors.unlockedVault(path.vault) != null }
		} catch (e: Exception) {
			source.close()
			throw e
		}
	}
}
