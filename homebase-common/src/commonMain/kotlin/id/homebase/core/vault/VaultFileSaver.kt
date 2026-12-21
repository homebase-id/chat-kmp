package id.homebase.core.vault

/** Opens Vault's share flow, which asks for the section. [localPath], an UploadTemp export, is gone when this returns. */
interface VaultFileSaver {
    suspend fun openInVault(localPath: String, contentType: String, entryName: String): Boolean
}
