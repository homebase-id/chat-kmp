package id.homebase.api.client.drives.upload

import id.homebase.api.client.ClientException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinClientErrorCode

/** What another device's newer word looks like in the server's answer: the file is left as it is. */
val ChangedElsewhereCodes = setOf(OdinClientErrorCode.VersionTagMismatch, OdinClientErrorCode.FileNotFound, OdinClientErrorCode.CannotUpdateNonActiveFile)

/** False when the file changed or went since it was read; that's another device's newer word, not a failure. */
suspend fun DriveUploadProvider.updateUnlessChangedElsewhere(request: UpdateFileByFileIdRequest): Boolean =
    try {
        updateFileByFileId(request, onVersionConflict = { null }) != null
    } catch (e: NotFoundException) {
        if (!e.fromIdentity) throw e
        false
    } catch (e: ClientException) {
        if (e.errorCode !in ChangedElsewhereCodes) throw e
        false
    }
