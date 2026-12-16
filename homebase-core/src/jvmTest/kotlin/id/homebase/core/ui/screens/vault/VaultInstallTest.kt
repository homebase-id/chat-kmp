package id.homebase.core.ui.screens.vault

import id.homebase.core.config.vaultDefaultSections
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
    private var signIn: String? = "a"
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
        createSection = { id, _ -> (failCreates-- <= 0).also { if (it) made += id } },
        signIn = { signIn },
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
    fun aFailedFirstRunIsNotMadeUpOnAnotherSignIn() = runBlocking {
        failCreates = 1
        assertFailsWith<IllegalStateException> { install() }

        signIn = "b"
        install()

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
