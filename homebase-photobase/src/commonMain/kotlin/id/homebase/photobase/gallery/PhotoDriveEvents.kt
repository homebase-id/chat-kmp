package id.homebase.photobase.gallery

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.sync.DriveState
import id.homebase.core.photobase.PhotobaseProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlin.uuid.Uuid

sealed interface PhotoChange {
    /** A sync round wrote records, anywhere in the library. */
    data object RoundFinished : PhotoChange

    /** A few files arrived with their records, after the round, deleted ones too. */
    data class FilesArrived(val files: List<HomebaseFile>) : PhotoChange
}

/**
 * When the drive sync has put new Photos records in the local index: a sync round writes without events and says so
 * once it stops, and after that each change arrives with its file.
 */
fun Flow<BackendEvent>.newPhotoRecords(photosDriveId: Uuid = PhotobaseProtocol.DriveAlias): Flow<PhotoChange> = mapNotNull { event ->
    when {
        event is BackendEvent.DriveEvent.Stopped && event.driveId == photosDriveId && event.totalCount > 0 -> PhotoChange.RoundFinished
        // A comment is no photo's record: let one in and the day it was written on is read again.
        event is BackendEvent.DataEvent.BatchReceived && event.driveId == photosDriveId ->
            event.batchData.filterNot { it.fileMetadata.appData.fileType == PhotobaseProtocol.CommentFileType }
                .takeIf { it.isNotEmpty() }?.let(PhotoChange::FilesArrived)
        else -> null
    }
}

// A backup's new photos can't be in an album yet, and counting one of their days costs a whole album lookup; a phone
// folder hears only its own photos.
internal fun Flow<PhotoChange>.heardBy(gallery: PhotoGallery): Flow<PhotoChange> = when (gallery) {
    is PhotoGallery.Tagged -> thatMayChangeTags()
    is PhotoGallery.PhoneFolder -> only { it.fileMetadata.appData.groupId == gallery.id }
    else -> this
}

/** Only the arrivals that may change a tag: a photo whose local metadata was never written carries none. */
fun Flow<PhotoChange>.thatMayChangeTags(): Flow<PhotoChange> = only { it.mayChangeTags() }

private fun Flow<PhotoChange>.only(heard: (HomebaseFile) -> Boolean): Flow<PhotoChange> = mapNotNull { change ->
    when (change) {
        PhotoChange.RoundFinished -> change
        is PhotoChange.FilesArrived -> change.files.filter(heard).takeIf { it.isNotEmpty() }?.let(PhotoChange::FilesArrived)
    }
}

// A deleted photo's tombstone keeps no local metadata, and takes its tags with it.
internal fun HomebaseFile.mayChangeTags(): Boolean = fileMetadata.localAppData?.versionTag != null || fileState != FileState.Active

/** How many records the running sync has brought in, or null when the drive isn't syncing right now. */
fun DriveState?.syncedSoFar(): Int? = (this as? DriveState.Synchronizing)?.count

/** The drive's sync has completed a round this session, so the local index holds the whole library. */
fun DriveState?.librarySynced(): Boolean = this is DriveState.Completed
