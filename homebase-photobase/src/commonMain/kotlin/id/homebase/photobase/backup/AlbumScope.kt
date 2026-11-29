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

/** The choice after tapping [id] in the picker; never empty, which would read as the camera roll anyway. */
fun toggleBackupAlbum(albumIds: Set<String>, id: String): Set<String> {
    val current = albumIds.ifEmpty { setOf(AlbumScope.CAMERA) }
    val next = if (id in current) current - id else current + id
    // The camera roll alone is stored as empty, as settings saved before these choices have it.
    return if (next == setOf(AlbumScope.CAMERA)) emptySet() else next
}
