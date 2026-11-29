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

/** The choice after tapping [id] in the picker; never empty. */
fun toggleBackupAlbum(albumIds: Set<String>, id: String): Set<String> {
    val current = albumIds.ifEmpty { setOf(AlbumScope.CAMERA) }
    val next = if (id in current) current - id else current + id
    return if (next == setOf(AlbumScope.CAMERA)) emptySet() else next
}
