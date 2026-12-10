package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.api.coroutines.cpuDispatcher
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.PhotoLibraryResources
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSKeyedArchiver
import platform.Foundation.NSKeyedUnarchiver
import platform.Foundation.NSPredicate
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.Foundation.timeIntervalSince1970
import platform.Photos.PHAsset
import platform.Photos.PHAssetCollection
import platform.Photos.PHAssetCollectionSubtypeAlbumCloudShared
import platform.Photos.PHAssetCollectionSubtypeAny
import platform.Photos.PHAssetCollectionTypeAlbum
import platform.Photos.PHAssetMediaSubtypePhotoDepthEffect
import platform.Photos.PHAssetMediaSubtypePhotoLive
import platform.Photos.PHAssetMediaSubtypePhotoPanorama
import platform.Photos.PHAssetMediaSubtypePhotoScreenshot
import platform.Photos.PHAssetMediaSubtypeVideoCinematic
import platform.Photos.PHAssetMediaSubtypeVideoHighFrameRate
import platform.Photos.PHAssetMediaSubtypeVideoTimelapse
import platform.Photos.PHAssetMediaTypeImage
import platform.Photos.PHAssetMediaTypeVideo
import platform.Photos.PHAssetResource
import platform.Photos.PHAssetResourceTypeFullSizePairedVideo
import platform.Photos.PHAssetResourceTypeFullSizePhoto
import platform.Photos.PHAssetResourceTypeFullSizeVideo
import platform.Photos.PHAssetResourceTypePairedVideo
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAssetResourceTypeVideo
import platform.Photos.PHAssetSourceType
import platform.Photos.PHAssetSourceTypeCloudShared
import platform.Photos.PHAssetSourceTypeUserLibrary
import platform.Photos.PHAssetSourceTypeiTunesSynced
import platform.Photos.PHFetchOptions
import platform.Photos.PHFetchResult
import platform.Photos.PHObjectTypeAsset
import platform.Photos.PHPersistentChangeFetchResult
import platform.Photos.PHPersistentChangeToken
import platform.Photos.PHPhotoLibrary
import kotlin.time.TimeSource

/**
 * PHPersistentChangeToken, falling back to listing everything when the token is missing or expired.
 * A selected-album scope always lists: change history doesn't say which albums an asset is in.
 * A pass that lists assets reads the albums' members once to fill [DeviceAsset.albumIds]: asking per asset would be a fetch per photo.
 */
class IosDeviceChangeSource(private val fileOps: FileOperationsProvider) : DeviceChangeSource {

    private val library get() = PHPhotoLibrary.sharedPhotoLibrary()

    override val cameraCoversAllAlbums: Boolean get() = true

    override suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantListing: Boolean): DeviceChanges =
        withContext(cpuDispatcher()) {
            val newToken = encode(library.currentChangeToken)
            val coversAll = AlbumScope.of(albumIds).coversAll(cameraCoversAllAlbums)
            val delta = if (coversAll) checkpoint[TOKEN_KEY]?.let(::decode)?.let(::deltaSince) else null
            val albumsOf = lazy(::albumsByAsset)
            if (delta != null) {
                DeviceChanges(
                    assets((delta.inserted + delta.updated) - delta.deleted, albumsOf), delta.deleted.toList(), mapOf(TOKEN_KEY to newToken),
                    listing = if (wantListing) libraryIds().let { DeviceListing(it, it) } else null,
                )
            } else {
                val all = listAll(albumIds, albumsOf)
                DeviceChanges(all, emptyList(), mapOf(TOKEN_KEY to newToken), listing = listingOf(all, coversAll, wantListing))
            }
        }

    private fun listingOf(inChoice: List<DeviceAsset>, coversAll: Boolean, wantListing: Boolean): DeviceListing {
        val inChoiceIds = inChoice.mapTo(mutableSetOf()) { it.id }
        val onDevice = if (coversAll || wantListing) libraryIds() + inChoiceIds else null
        return DeviceListing(onDevice, inChoiceIds)
    }

    private fun libraryIds(): Set<String> = fetchLibrary(CHOOSABLE_SOURCES or PHAssetSourceTypeCloudShared).localIdentifiers()

    // Without source types PhotoKit leaves out synced albums' assets, which the album picker offers.
    private fun fetchLibrary(sourceTypes: PHAssetSourceType): PHFetchResult =
        PHAsset.fetchAssetsWithOptions(PHFetchOptions().apply { includeAssetSourceTypes = sourceTypes })

    private fun PHFetchResult.localIdentifiers(): Set<String> =
        (0 until count.toInt()).mapTo(mutableSetOf()) { (objectAtIndex(it.toULong()) as PHAsset).localIdentifier }

    override suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset = withContext(cpuDispatcher()) {
        val asset = PHAsset.fetchAssetsWithLocalIdentifiers(listOf(assetId), null).firstObject as? PHAsset
            ?: throw AssetPermanentlyUnavailableException("asset gone")
        val resources = PHAssetResource.assetResourcesForAsset(asset).filterIsInstance<PHAssetResource>()
        val parts = when (mediaType) {
            BackupMediaType.Image -> listOfNotNull(PhotoLibraryResources.pick(resources, PHAssetResourceTypeFullSizePhoto, PHAssetResourceTypePhoto)?.let { ExportedPartRole.Primary to it })
            BackupMediaType.Video -> listOfNotNull(PhotoLibraryResources.pick(resources, PHAssetResourceTypeFullSizeVideo, PHAssetResourceTypeVideo)?.let { ExportedPartRole.Primary to it })
            BackupMediaType.LivePhoto -> listOfNotNull(
                PhotoLibraryResources.pick(resources, PHAssetResourceTypeFullSizePhoto, PHAssetResourceTypePhoto)?.let { ExportedPartRole.Primary to it },
                PhotoLibraryResources.pick(resources, PHAssetResourceTypeFullSizePairedVideo, PHAssetResourceTypePairedVideo)?.let { ExportedPartRole.PairedVideo to it },
            )
        }
        val expected = if (mediaType == BackupMediaType.LivePhoto) 2 else 1
        if (parts.size != expected) throw AssetPermanentlyUnavailableException("asset has no exportable original")
        val mayDownload = currentCoroutineContext()[NoCloudDownloads] == null
        val exported = mutableListOf<ExportedPart>()
        try {
            for ((role, resource) in parts) {
                val path = fileOps.createUploadTempPath("photo_export_", ".bin")
                try {
                    PhotoLibraryResources.write(resource, path, mayDownload) { AssetNotOnDeviceException() }
                } catch (e: Throwable) {
                    runCatching { fileOps.deleteTempFile(path) }
                    throw e
                }
                exported += ExportedPart(role, path, PhotoLibraryResources.contentTypeOf(resource), isTemporary = true)
            }
        } catch (e: Throwable) {
            exported.forEach { runCatching { fileOps.deleteTempFile(it.path) } }
            throw e
        }
        ExportedAsset(exported, parts.first().second.originalFilename, facts = factsOf(asset))
    }

    private fun factsOf(asset: PHAsset): LibraryFacts {
        val subtypes = asset.mediaSubtypes
        val kinds = SUBTYPE_KINDS.filter { (subtype, _) -> subtypes and subtype != 0uL }.mapTo(mutableSetOf()) { it.second }
        if (asset.representsBurst) kinds += PhotoKinds.BURST
        return LibraryFacts(kinds = kinds, favorite = asset.favorite)
    }

    override suspend fun albums(): List<DeviceAlbum> = withContext(Dispatchers.Default) {
        val photosAndVideos = PHFetchOptions().apply {
            predicate = NSPredicate.predicateWithFormat("mediaType == $PHAssetMediaTypeImage OR mediaType == $PHAssetMediaTypeVideo")
        }
        userAlbums().map { album ->
            DeviceAlbum(album.localIdentifier, album.localizedTitle.orEmpty(), PHAsset.fetchAssetsInAssetCollection(album, photosAndVideos).count.toInt())
        }
    }

    private fun userAlbums(): List<PHAssetCollection> {
        val albums = PHAssetCollection.fetchAssetCollectionsWithType(PHAssetCollectionTypeAlbum, PHAssetCollectionSubtypeAny, null)
        return (0 until albums.count.toInt())
            .map { albums.objectAtIndex(it.toULong()) as PHAssetCollection }
            .filter { it.assetCollectionSubtype != PHAssetCollectionSubtypeAlbumCloudShared }
    }

    private fun albumsByAsset(): Map<String, List<String>> {
        val started = TimeSource.Monotonic.markNow()
        val albumsOf = HashMap<String, MutableList<String>>()
        var members = 0
        val albums = userAlbums()
        for (album in albums) {
            val assets = PHAsset.fetchAssetsInAssetCollection(album, null)
            for (index in 0 until assets.count.toInt()) {
                val asset = assets.objectAtIndex(index.toULong()) as PHAsset
                albumsOf.getOrPut(asset.localIdentifier) { mutableListOf() } += album.localIdentifier
                members++
            }
        }
        Logger.i(tag = TAG) { "album members: ${albums.size} albums, $members members in ${started.elapsedNow().inWholeMilliseconds} ms" }
        return albumsOf
    }

    private class Delta(val inserted: Set<String>, val updated: Set<String>, val deleted: Set<String>)

    private fun deltaSince(token: PHPersistentChangeToken): Delta? = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        val result: PHPersistentChangeFetchResult = library.fetchPersistentChangesSinceToken(token, error.ptr) ?: return null
        val inserted = mutableSetOf<String>()
        val updated = mutableSetOf<String>()
        val deleted = mutableSetOf<String>()
        var complete = true
        result.enumerateChangesWithBlock { change, _ ->
            val details = change?.changeDetailsForObjectType(PHObjectTypeAsset, error.ptr)
            if (details == null) {
                complete = false
            } else {
                details.insertedLocalIdentifiers.mapTo(inserted) { it as String }
                details.updatedLocalIdentifiers.mapTo(updated) { it as String }
                details.deletedLocalIdentifiers.mapTo(deleted) { it as String }
            }
        }
        if (!complete) return null
        Delta(inserted, updated, deleted)
    }

    private fun assets(ids: Set<String>, albumsOf: Lazy<Map<String, List<String>>>): List<DeviceAsset> {
        if (ids.isEmpty()) return emptyList()
        return PHAsset.fetchAssetsWithLocalIdentifiers(ids.toList(), null).toDeviceAssets(albumsOf)
    }

    private fun listAll(albumIds: Set<String>, albumsOf: Lazy<Map<String, List<String>>>): List<DeviceAsset> {
        val scope = AlbumScope.of(albumIds)
        if (scope.coversAll(cameraCoversAllAlbums)) return fetchLibrary(CHOOSABLE_SOURCES).toDeviceAssets(albumsOf)
        val albums = PHAssetCollection.fetchAssetCollectionsWithLocalIdentifiers(scope.albumIds.toList(), null)
        val assets = linkedMapOf<String, DeviceAsset>()
        for (index in 0 until albums.count.toInt()) {
            val album = albums.objectAtIndex(index.toULong()) as PHAssetCollection
            PHAsset.fetchAssetsInAssetCollection(album, null).toDeviceAssets(lazyOf(emptyMap())).forEach { asset ->
                val known = assets[asset.id]
                assets[asset.id] = asset.copy(albumIds = known?.albumIds.orEmpty() + album.localIdentifier)
            }
        }
        return assets.values.toList()
    }

    private fun PHFetchResult.toDeviceAssets(albumsOf: Lazy<Map<String, List<String>>>): List<DeviceAsset> = buildList(count.toInt()) {
        for (index in 0 until count.toInt()) {
            val asset = objectAtIndex(index.toULong()) as PHAsset
            val mediaType = when {
                asset.mediaType == PHAssetMediaTypeVideo -> BackupMediaType.Video
                asset.mediaType != PHAssetMediaTypeImage -> continue
                asset.mediaSubtypes and PHAssetMediaSubtypePhotoLive != 0uL -> BackupMediaType.LivePhoto
                else -> BackupMediaType.Image
            }
            add(
                DeviceAsset(
                    id = asset.localIdentifier,
                    mediaType = mediaType,
                    createdAtMs = ((asset.creationDate?.timeIntervalSince1970 ?: 0.0) * 1000).toLong(),
                    // Favourites, albums and system analysis move modificationDate too, but an unedited original can't change.
                    modifiedAtMs = if (asset.hasAdjustments) ((asset.modificationDate?.timeIntervalSince1970 ?: 0.0) * 1000).toLong() else UNEDITED,
                    // PhotoKit has no public size.
                    sizeBytes = null,
                    albumIds = albumsOf.value[asset.localIdentifier].orEmpty(),
                ),
            )
        }
    }

    private fun encode(token: PHPersistentChangeToken): String = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        val data = NSKeyedArchiver.archivedDataWithRootObject(token, requiringSecureCoding = true, error = error.ptr)
            ?: error("could not archive change token: ${error.value?.localizedDescription}")
        data.base64EncodedStringWithOptions(0u)
    }

    private fun decode(encoded: String): PHPersistentChangeToken? = memScoped {
        val data = NSData.create(base64EncodedString = encoded, options = 0u) ?: return null
        val error = alloc<ObjCObjectVar<NSError?>>()
        NSKeyedUnarchiver.unarchivedObjectOfClass(PHPersistentChangeToken, fromData = data, error = error.ptr) as? PHPersistentChangeToken
    }

    private companion object {
        // iCloud shared albums are left out, as the album picker leaves them out.
        val CHOOSABLE_SOURCES: PHAssetSourceType = PHAssetSourceTypeUserLibrary or PHAssetSourceTypeiTunesSynced
        val SUBTYPE_KINDS = listOf(
            PHAssetMediaSubtypePhotoScreenshot to PhotoKinds.SCREENSHOT,
            PHAssetMediaSubtypePhotoPanorama to PhotoKinds.PANORAMA,
            PHAssetMediaSubtypePhotoDepthEffect to PhotoKinds.PORTRAIT,
            PHAssetMediaSubtypeVideoHighFrameRate to PhotoKinds.SLOW_MOTION,
            PHAssetMediaSubtypeVideoTimelapse to PhotoKinds.TIMELAPSE,
            PHAssetMediaSubtypeVideoCinematic to PhotoKinds.CINEMATIC,
        )
        const val TAG = "IosDeviceChangeSource"
        // A new key forces one full listing, which gives rows listed without their albums those albums.
        const val TOKEN_KEY = "ios.changeToken.albums"
        const val UNEDITED = 0L
    }
}
