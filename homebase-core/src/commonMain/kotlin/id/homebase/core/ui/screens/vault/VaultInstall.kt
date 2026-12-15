package id.homebase.core.ui.screens.vault

import co.touchlab.kermit.Logger
import id.homebase.core.config.vaultDefaultSections
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.vault.model.VaultSectionContent

private const val TAG = "VaultInstall"

internal suspend fun DriveRegistry.hasVault(): Boolean {
    val drives = bootstrap()
    val found = drives.any { it.drive.alias == vaultLabeledDrive.drive.alias }
    Logger.i(tag = TAG) { "hasVault: $found (registry has ${drives.size} drive(s))" }
    return found
}

/** Mounts the Vault drive; its default sections come with the first mount only. */
internal suspend fun installVault(
    optionalDriveActivation: OptionalDriveActivation,
    driveRegistry: DriveRegistry,
    vaultStream: VaultStream,
    vaultService: VaultService,
) {
    if (optionalDriveActivation.isActivated(vaultLabeledDrive)) return
    val firstTime = !driveRegistry.hasVault()
    Logger.i(tag = TAG) { "activation: mounting drive (first time=$firstTime)" }
    optionalDriveActivation.activate(vaultLabeledDrive)
    if (!firstTime) return
    vaultStream.loadAll()
    val existingIds = vaultStream.sections.value.map { it.sectionId }.toSet()
    vaultDefaultSections.forEachIndexed { index, (id, title) ->
        if (id !in existingIds) vaultService.createSection(id, VaultSectionContent(title, index))
    }
}
