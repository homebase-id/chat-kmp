package id.homebase.core.vault

/**
 * Hands a file that is already on this device to Vault's add flow, the one a share from another app opens:
 * Vault unlocks, asks for the section, and adds the entry there. [localPath] must be an UploadTemp export;
 * it is always deleted before this returns. Returns false when the file couldn't be handed over.
 */
interface VaultFileSaver {
    suspend fun openInVault(localPath: String, contentType: String, entryName: String): Boolean
}
