package id.homebase.core.di

import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.ui.screens.feed.PostComposeShareFlowState
import org.koin.core.Koin
import org.koin.core.error.NoDefinitionFoundException
import org.koin.dsl.koinApplication
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/**
 * The registration contract behind the share-into-app crash (#1584): an identity-scoped
 * definition lives only in the identity scope, so a bare `by inject()` — which resolves from
 * `_root_` — throws NoDefinitionFoundException at the first read.
 *
 * This pins the graph, not the call site: it passed before #1584 and after it, because the
 * registration was never the bug. It exists so the next reader of AppModule's
 * `scope(IdentitySessionQualifier) { scoped { PostComposeShareFlowState(get()) } }` can see, rather than
 * assume, that root resolution is not a supported path. The rule that catches the mistake itself
 * is ArchitectureTest's `IdentityScoped types are never injected from the root scope`.
 */
class IdentityScopedResolutionTest {

    private lateinit var koin: Koin
    private lateinit var session: IdentitySessionScope

    @BeforeTest
    fun setUp() {
        // createEagerInstances = false: only the definitions are needed, and the eager ones (the cache
        // audit, the image loader) do real work on start.
        koin = koinApplication(createEagerInstances = false) { modules(allModules) }.koin
        session = IdentitySessionScope(koin)
    }

    @AfterTest
    fun tearDown() = koin.close()

    @Test
    fun `an identity-scoped definition is not resolvable from the root scope`() {
        session.open("frodo.dotyou.cloud")

        assertFailsWith<NoDefinitionFoundException>(
            "root resolution must fail loudly — a silent fallback would hand every identity the same draft",
        ) {
            koin.get<PostComposeShareFlowState>()
        }
    }

    @Test
    fun `an identity-scoped definition resolves from the identity scope`() {
        session.open("frodo.dotyou.cloud")

        val first = session.requireScope().get<PostComposeShareFlowState>()
        assertNotNull(first)
        assertSame(
            first,
            session.requireScope().get<PostComposeShareFlowState>(),
            "the draft must be one instance per identity, or the share router and the composer hold different ones",
        )
    }
}
