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

class VaultFileStreams @Inject constructor(
	private val context: Context,
	private val metadata: DocumentMetadataCache,
	private val scheduler: CloudTaskScheduler,
	private val repository: DispatchingCloudContentRepository,
	private val cryptors: Cryptors
) {
	/** Null selects the regular documents cache, including for a newer pending local write. */
	fun open(path: VaultPath, signal: CancellationSignal?): RandomAccessReader? {
		if (!supportsStorage(path.vault.cloudType)) return null
		val document = metadata.cachedDocument(path) ?: return null
		if (!shouldOpenDirectly(document.mimeType) || metadata.hasUploadNotEnded(path)) return null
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

	companion object {
		fun supportsStorage(type: CloudType?): Boolean = type == CloudType.LOCAL

		/** Types normally opened for viewing. An explicit "Open with" still prepares a copy for editing. */
		fun shouldOpenDirectly(mimeType: String): Boolean {
			return mimeType == "application/pdf" || mimeType.startsWith("audio/") ||
					mimeType.startsWith("image/") || mimeType.startsWith("video/")
		}
	}
}
