package id.homebase.core.ui.screens.vault

import co.touchlab.kermit.Logger
import id.homebase.core.config.vaultDefaultSections
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.vault.model.VaultSectionContent
import kotlinx.coroutines.flow.StateFlow
import kotlin.uuid.Uuid

private const val TAG = "VaultInstall"

internal suspend fun DriveRegistry.hasVault(): Boolean {
    val drives = bootstrap()
    val found = drives.any { it.drive.alias == vaultLabeledDrive.drive.alias }
    Logger.i(tag = TAG) { "hasVault: $found (registry has ${drives.size} drive(s))" }
    return found
}

/**
 * Mounts the Vault drive; its default sections come with the first mount only. Whether it's the first is decided before
 * the mount writes the registry, and kept until the sections are made: a run that fails between makes them on the retry,
 * on the same sign-in only.
 */
internal class VaultInstall(
    private val isMounted: () -> Boolean,
    private val registered: suspend () -> Boolean,
    private val mount: suspend () -> Unit,
    private val sectionIds: suspend () -> Set<Uuid>,
    private val createSection: suspend (id: Uuid, content: VaultSectionContent) -> Boolean,
    private val signIn: () -> String?,
) {
    constructor(
        activation: OptionalDriveActivation,
        registry: DriveRegistry,
        stream: VaultStream,
        service: VaultService,
        signIn: StateFlow<String?>,
    ) : this(
        isMounted = { activation.isActivated(vaultLabeledDrive) },
        registered = { registry.hasVault() },
        mount = { activation.activate(vaultLabeledDrive) },
        sectionIds = { stream.loadAll(); stream.sections.value.map { it.sectionId }.toSet() },
        createSection = { id, content -> service.createSection(id, content) },
        signIn = { signIn.value },
    )

    private var sectionsOwedOn: String? = null

    suspend operator fun invoke() {
        val on = signIn()
        if (!isMounted()) {
            if (!registered()) sectionsOwedOn = on
            Logger.i(tag = TAG) { "activation: mounting drive (first time=${sectionsOwedOn != null && sectionsOwedOn == on})" }
            mount()
        }
        if (on == null || sectionsOwedOn != on) {
            sectionsOwedOn = null
            return
        }
        val existing = sectionIds()
        val made = vaultDefaultSections.withIndex().all { (index, section) ->
            section.first in existing || createSection(section.first, VaultSectionContent(section.second, index))
        }
        // The gate's Try again runs this again.
        check(made) { "Vault's default sections weren't all made" }
        sectionsOwedOn = null
    }
}
