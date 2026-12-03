package id.homebase.api.file

// A PHAsset localIdentifier: the asset's UUID, then "/L0/" and a resource number.
private val LOCAL_IDENTIFIER = Regex("[0-9A-Fa-f]{8}(-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}/L0/[0-9]+")

/** The iOS Photos-library identifier [path] names, `ph://<id>` or a bare local identifier; null for any other path. */
fun photoLibraryAssetId(path: String): String? = when {
    path.startsWith("ph://") -> path.removePrefix("ph://")
    LOCAL_IDENTIFIER.matches(path) -> path
    else -> null
}

internal fun isPhotoLibraryPath(path: String): Boolean = photoLibraryAssetId(path) != null
