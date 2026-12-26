package id.homebase.core.ui.screens.vault

import co.touchlab.kermit.Logger
import id.homebase.core.config.vaultDefaultSections
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.vault.model.VaultSectionContent
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.files.DriveFileProvider
import kotlin.uuid.Uuid

private const val TAG = "VaultInstall"

internal suspend fun DriveRegistry.hasVault(): Boolean {
    val drives = bootstrap().drives
    val found = drives.any { it.drive.alias == vaultLabeledDrive.drive.alias }
    Logger.i(tag = TAG) { "hasVault: $found (registry has ${drives.size} drive(s))" }
    return found
}

/**
 * Mounts the Vault drive; its default sections come with the first mount only. Whether it's the first is decided before
 * the mount writes the registry, and kept until the sections are made: a run that fails between makes them on the retry,
 * also after a new Vault sign-in, for the same identity only.
 */
internal class VaultInstall(
    private val mount: suspend (first: suspend () -> Unit) -> Unit,
    /** Throws when the server can't be asked. */
    private val registeredOnServer: suspend () -> Boolean,
    private val sectionIds: suspend () -> Set<Uuid>,
    /** Throws when the server can't say. */
    private val sectionOnServer: suspend (id: Uuid) -> Boolean,
    private val createSection: suspend (id: Uuid, content: VaultSectionContent) -> Boolean,
    private val identity: suspend () -> String?,
) {
    constructor(
        activation: OptionalDriveActivation,
        registry: DriveRegistry,
        stream: VaultStream,
        service: VaultService,
        credentials: CredentialsManager,
        files: DriveFileProvider,
    ) : this(
        mount = { first -> activation.mountOnInstall(vaultLabeledDrive, first) },
        registeredOnServer = { registry.serverHasDrive(vaultLabeledDrive.drive.alias) },
        sectionIds = { stream.loadAll(); stream.sections.value.map { it.sectionId }.toSet() },
        sectionOnServer = { id -> files.getFileHeaderByUid(vaultLabeledDrive.drive.alias, id, identityNotFoundOnly = true) != null },
        createSection = { id, content -> service.createSection(id, content) },
        identity = { credentials.getActiveCredentials()?.domain?.domainName },
    )

    private var sectionsOwedOn: String? = null

    suspend operator fun invoke() {
        val on = identity()
        // This device's registry may not have another device's vault yet: only the server's says it's new, and
        // without it nothing is mounted, so the gate's Try again decides again.
        mount {
            if (!registeredOnServer()) {
                sectionsOwedOn = on
                Logger.i(tag = TAG) { "activation: mounting the drive for the first time" }
            }
        }
        if (on == null || sectionsOwedOn != on) {
            sectionsOwedOn = null
            return
        }
        val existing = sectionIds()
        val made = vaultDefaultSections.withIndex().all { (index, section) ->
            // A default section's uniqueId is fixed: one already on the server (renamed, perhaps) is never overwritten.
            section.first in existing || onServer(section.first) || createSection(section.first, VaultSectionContent(section.second, index))
        }
        // The gate's Try again runs this again.
        check(made) { "Vault's default sections weren't all made" }
        sectionsOwedOn = null
    }

    // One this sign-in can't open is there all the same.
    private suspend fun onServer(id: Uuid) = try {
        sectionOnServer(id)
    } catch (e: FileDecryptionException) {
        true
    }
}
