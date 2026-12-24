package org.cryptomator.presentation.model

import org.cryptomator.data.cloud.crypto.CryptoCloud
import org.cryptomator.domain.CachedVaultFile
import org.cryptomator.domain.CloudFile
import org.cryptomator.domain.CloudType
import org.cryptomator.domain.usecases.ResultRenamed
import org.cryptomator.presentation.util.FileIcon
import java.io.File
import java.util.Date

class CloudFileModel(cloudFile: CloudFile, val icon: FileIcon) : CloudNodeModel<CloudFile>(cloudFile) {

	val modified: Date? = cloudFile.modified
	val size: Long? = cloudFile.size

	/**
	 * The upload state of a file of a vault as its cache knows it, [CachedVaultFile.Upload.NONE] for any other file.
	 */
	val upload: CachedVaultFile.Upload = (cloudFile as? CachedVaultFile)?.upload ?: CachedVaultFile.Upload.NONE
	val thumbnail: File? = (cloudFile as? CachedVaultFile)?.thumbnail

	/** A stable ID for the gallery to resolve when the page is shown, also after a move. */
	val localPreviewDocumentId: String?
		get() {
			val file = toCloudNode() as? CachedVaultFile ?: return null
			if (file.upload != CachedVaultFile.Upload.NONE || (file.cloud as? CryptoCloud)?.vault?.cloudType != CloudType.LOCAL) return null
			return file.documentId
		}

	constructor(cloudFileRenamed: ResultRenamed<CloudFile>, icon: FileIcon) : this(cloudFileRenamed.value(), icon) {
		oldName = cloudFileRenamed.oldName
	}

	override val isFile: Boolean
		get() = true
	override val isFolder: Boolean
		get() = false

	val isCryptomatorFile: Boolean
		get() = name.endsWith(".cryptomator")

}
