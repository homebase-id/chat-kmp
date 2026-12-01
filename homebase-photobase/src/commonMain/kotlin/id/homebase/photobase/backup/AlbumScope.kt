package id.homebase.photobase.backup

/**
 * What a backup's album choice ([BackupSettings.albumIds]) covers: the camera roll, every album, and albums by id, in any
 * mix. Empty is the camera roll, which is what settings saved before these choices mean.
 */
data class AlbumScope(val all: Boolean, val camera: Boolean, val albumIds: Set<String>) {
    companion object {
        const val CAMERA = "camera-roll"
        const val ALL = "all-albums"

        fun of(albumIds: Set<String>): AlbumScope =
            AlbumScope(all = ALL in albumIds, camera = albumIds.isEmpty() || CAMERA in albumIds, albumIds = albumIds - CAMERA - ALL)
    }
}

/** Everything is backed up: all albums, or the camera roll where it holds every album (iOS). */
fun AlbumScope.coversAll(cameraCoversAllAlbums: Boolean): Boolean = all || (cameraCoversAllAlbums && camera)

/** The albums [albumIds] leaves out; none where the camera roll holds every album, as iOS albums overlap and miss photos. */
fun albumsLeftOut(albumIds: Set<String>, albums: List<DeviceAlbum>, cameraCoversAllAlbums: Boolean): List<DeviceAlbum> {
    val scope = AlbumScope.of(albumIds)
    if (scope.all || cameraCoversAllAlbums) return emptyList()
    return albums.filter { it.id !in scope.albumIds && it.itemCount > 0 }
}

/** The choice after adding [id]; the rest of the choice, the camera roll included, stays. */
fun addBackupAlbum(albumIds: Set<String>, id: String): Set<String> =
    if (id in AlbumScope.of(albumIds).albumIds) albumIds else toggleBackupAlbum(albumIds, id)

/**
 * The choice after tapping [id] in the picker; never empty. Where the camera roll holds every album (iOS), Camera and
 * albums are either/or: an album replaces Camera, and Camera replaces the albums.
 */
fun toggleBackupAlbum(albumIds: Set<String>, id: String, cameraCoversAllAlbums: Boolean = false): Set<String> {
    if (cameraCoversAllAlbums) {
        val scope = AlbumScope.of(albumIds)
        return when {
            id == AlbumScope.CAMERA -> emptySet()
            scope.camera -> setOf(id)
            else -> if (id in scope.albumIds) scope.albumIds - id else scope.albumIds + id
        }
    }
    val current = albumIds.ifEmpty { setOf(AlbumScope.CAMERA) }
    val next = if (id in current) current - id else current + id
    return if (next == setOf(AlbumScope.CAMERA)) emptySet() else next
}
