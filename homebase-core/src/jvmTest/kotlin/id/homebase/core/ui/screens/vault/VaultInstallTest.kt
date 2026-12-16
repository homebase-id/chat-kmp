package id.homebase.core.ui.screens.vault

import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.core.config.vaultDefaultSections
import id.homebase.core.config.vaultLabeledDrive
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class VaultInstallTest {
    private var mounted = false
    private var registered = false
    private var onServer: Boolean? = false
    private var failCreates = 0
    private val made = mutableSetOf<Uuid>()
    private val onServerSections = mutableSetOf<Uuid>()
    private var serverUnsure = false
    private val unopenedSections = mutableSetOf<Uuid>()
    private var identity: String? = "frodo.example.com"
    private val install = VaultInstall(
        mount = { first ->
            if (!mounted && !registered) {
                first()
                mounted = true
                registered = true
            }
        },
        registeredOnServer = { onServer ?: throw IllegalStateException("offline") },
        sectionIds = { made.toSet() },
        sectionOnServer = { id ->
            if (serverUnsure) throw IllegalStateException("a proxy's 404")
            if (id in unopenedSections) throw FileDecryptionException.NoDriveKey(vaultLabeledDrive.drive.alias)
            id in onServerSections
        },
        createSection = { id, _ -> (failCreates-- <= 0).also { if (it) made += id } },
        identity = { identity },
    )
    private val defaults = vaultDefaultSections.map { it.first }.toSet()

    @Test
    fun theFirstMountMakesTheDefaultSections() = runBlocking {
        install()

        assertTrue(mounted)
        assertEquals(defaults, made)
    }

    @Test
    fun aFirstRunFailingAfterTheMountStillMakesThemOnTheRetry() = runBlocking {
        failCreates = 1
        assertFailsWith<IllegalStateException> { install() }
        assertTrue(registered, "the mount wrote the registry")

        install()

        assertEquals(defaults, made)
    }

    @Test
    fun aFailedFirstRunIsNotMadeUpForAnotherIdentity() = runBlocking {
        failCreates = 1
        assertFailsWith<IllegalStateException> { install() }

        identity = "samwise.example.com"
        install()

        assertEquals(emptySet(), made)
    }

    @Test
    fun aDefaultSectionAlreadyOnTheServerIsNotMadeAgain() = runBlocking {
        val renamed = defaults.first()
        onServerSections += renamed

        install()

        assertEquals(defaults - renamed, made, "the section on the server keeps its title and order")
    }

    @Test
    fun aDefaultSectionThisSignInCantOpenIsNotMadeAgain() = runBlocking {
        val unopened = vaultDefaultSections.first().first
        unopenedSections += unopened

        install()

        assertFalse(unopened in made)
    }

    @Test
    fun aServerThatCantSayWhetherASectionIsThereFailsTheHook() = runBlocking {
        serverUnsure = true

        assertFailsWith<IllegalStateException> { install() }
        assertEquals(emptySet(), made)
    }

    @Test
    fun aVaultAlreadyRegisteredGetsNoSections() = runBlocking {
        registered = true

        install()

        assertEquals(emptySet(), made)
    }

    @Test
    fun aVaultOnlyTheServerKnowsGetsNoSections() = runBlocking {
        onServer = true

        install()

        assertTrue(mounted)
        assertEquals(emptySet(), made)
    }

    @Test
    fun withoutTheServerNothingIsMountedOrMade() = runBlocking {
        onServer = null

        assertFailsWith<IllegalStateException> { install() }

        assertFalse(mounted)
        assertEquals(emptySet(), made)
    }

    @Test
    fun aMountedVaultIsLeftAlone() = runBlocking {
        mounted = true

        install()

        assertEquals(emptySet(), made)
    }
}
