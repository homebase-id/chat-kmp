package id.homebase.core.photobase

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.youauth.HomebaseApp
import kotlin.uuid.Uuid

/** The Photos drive format. */
object PhotobaseProtocol {
    // Minted for this app. The drive address is permanent once anything has been backed up to it.
    val DriveAlias: Uuid = Uuid.parse("e3e5d4ed-462a-4fc0-835c-2d3722820be8")
    val DriveType: Uuid = Uuid.parse("764a8e3a-13b9-46e1-b53f-092679dc9953")
    val App = HomebaseApp("photobase", Uuid.parse("704334ed-e383-476b-b82e-2b0d5bab36fd"), listOf(TargetDrive(DriveAlias, DriveType)))
    const val DriveSlug = "photos"
    const val DriveTypeSlug = "photos"
    const val CircleSlug = "photobase"

    const val PhotoFileType = 7201

    /** The identity's one Photobase configuration file, shared by all its devices. */
    const val ConfigFileType = 7202
    val ConfigUniqueId: Uuid = Uuid.parse("94741947-6cc6-43d9-8bfa-776f011cf7bf")

    /** An album: its unique id is also the local tag on its photos. */
    const val AlbumFileType = 7203

    /** A phone app folder (WhatsApp, Screenshots): its unique id, the same from every phone, is its photos' groupId. */
    const val PhoneFolderFileType = 7205

    /** A chat's Moments album: its unique id is the conversation's, and the local tag on the moments copied from it. */
    const val MomentsAlbumFileType = 7206

    /**
     * Added to a photo's archival status (0 library, 1 archive, 2 bin) when it came from a phone app folder: 10 in its
     * folder and not on the timeline, 11 archived, 12 binned. The band 10-19 is the phone folders'.
     */
    const val PhoneFolderStatus = 10

    /** Added the same way for a copy from an app, e.g. a moment from chat: 20 in its albums only, 21 archived, 22 binned. */
    const val FromAppStatus = 20

    /** A comment on a photo; its groupId is the photo's unique id. */
    const val CommentFileType = 7204
    const val CommentVersion = 1

    const val ImageDataType = 1
    const val VideoDataType = 2
    const val LivePhotoDataType = 3

    const val ImagePayloadKey = "photo_main"
    const val VideoPayloadKey = "video_main"
    const val LivePhotoVideoPayloadKey = "photo_live"

    /** The local tag on a favourite photo: `toGuidId("favorite")`, the id the old web photo app gave its own drive's. */
    val FavoriteTag: Uuid = Uuid.parse("8a6b6ea3-aa08-285b-e1d4-e00725aa9090")

    /** Reconcile key of the identity's one recurring silent backup push. */
    val BackupPushTagId: Uuid = Uuid.parse("2e3f45a8-18b1-43fe-8f4b-19451525a5e7")
    val BackupPushTypeId: Uuid = Uuid.parse("6c1ed7ec-9d7c-447e-832a-137cf4d1539d")
}
