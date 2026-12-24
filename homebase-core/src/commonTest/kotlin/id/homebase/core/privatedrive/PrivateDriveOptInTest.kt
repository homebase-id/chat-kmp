@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.privatedrive

import id.homebase.core.filesync.FilesyncProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class PrivateDriveOptInTest {

    private val back = "http://localhost:52870/permission-callback?for=filesync"

    @Test
    fun filesyncAsksTheConsoleToConvertItsDriveById() {
        assertEquals(
            "https://frodo.dotyou.cloud/owner/login?redeal=drive-private&drive=cfceb937-b868-496b-91cb-3402f18320f8&model=selectiveShare" +
                "&returnUrl=http%3A%2F%2Flocalhost%3A52870%2Fpermission-callback%3Ffor%3Dfilesync",
            makePrivateUrl("frodo.dotyou.cloud", FilesyncPrivateDrive, back),
        )
        assertEquals(Uuid.parse("cfceb937-b868-496b-91cb-3402f18320f8"), FilesyncProtocol.DriveAlias)
    }

    @Test
    fun emailAsksTheConsoleForAPrivateDrive() {
        assertEquals(
            "https://frodo.dotyou.cloud/owner/login?redeal=drive-private&drive=92bbcad8-3558-417b-9376-9976c086a674&model=private" +
                "&returnUrl=http%3A%2F%2Flocalhost%2Fpermission-callback%3Ffor%3Demail",
            makePrivateUrl("frodo.dotyou.cloud", EmailPrivateDrive, "http://localhost/permission-callback?for=email"),
        )
    }

    @Test
    fun vaultKeepsItsOwnReason() {
        assertEquals(
            "https://frodo.dotyou.cloud/owner/login?redeal=vault-private&returnUrl=http%3A%2F%2Flocalhost%2Fpermission-callback%3Ffor%3Dvault",
            makePrivateUrl("frodo.dotyou.cloud", VaultPrivateDrive, "http://localhost/permission-callback?for=vault"),
        )
    }

    @Test
    fun makingPrivateIsOfferedOnlyWithTheDeveloperMenuAndOnlyUntilTheDriveIsPrivate() {
        val alias = Uuid.random()
        val drive = PrivateDrive(alias, emptyList())
        assertEquals(PrivateDriveState(offerMakePrivate = true), privateDriveState(drive, emptySet(), emptySet(), developer = true))
        assertEquals(PrivateDriveState(), privateDriveState(drive, emptySet(), emptySet(), developer = false))
        assertEquals(PrivateDriveState(), privateDriveState(drive, emptySet(), setOf(alias), developer = true))
        assertEquals(PrivateDriveState(offerMakePrivate = true), privateDriveState(drive, emptySet(), setOf(Uuid.random()), developer = true))
    }

    @Test
    fun locationOffersMakingPrivateToEveryoneUntilItIsPrivate() {
        val alias = LocationPrivateDrive.alias
        assertEquals(PrivateDriveState(offerMakePrivate = true), privateDriveState(LocationPrivateDrive, emptySet(), emptySet(), developer = false))
        assertEquals(PrivateDriveState(), privateDriveState(LocationPrivateDrive, emptySet(), setOf(alias), developer = false))
    }

    @Test
    fun locationIsConvertedToPrivateShare() {
        assertEquals(
            "https://frodo.dotyou.cloud/owner/login?redeal=drive-private&drive=${LocationPrivateDrive.alias}&model=selectiveShare" +
                "&returnUrl=http%3A%2F%2Flocalhost%2Fpermission-callback%3Ffor%3Dlocation",
            makePrivateUrl("frodo.dotyou.cloud", LocationPrivateDrive, "http://localhost/permission-callback?for=location"),
        )
    }

    @Test
    fun aPrivateDriveWithoutItsKeyAsksForASignIn() {
        val alias = Uuid.random()
        val drive = PrivateDrive(alias, emptyList())
        assertEquals(PrivateDriveState(needsSignIn = true), privateDriveState(drive, setOf(alias), setOf(alias), developer = false))
        assertEquals(PrivateDriveState(), privateDriveState(drive, setOf(Uuid.random()), setOf(alias), developer = false))
    }

    @Test
    fun aScreenOpensWithTheBannersLastShownBeforeTheGrantIsRead() = runTest {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = VaultPrivateDrive.alias
        val grantRead = CompletableDeferred<Unit>()
        val live = flow {
            grantRead.await()
            emit(ReadDriveState("token-1", PrivateDriveState(offerMakePrivate = true)))
        }

        // The first start: nothing known, and the banner is learnt from the grant.
        grantRead.complete(Unit)
        assertEquals(listOf(PrivateDriveState(offerMakePrivate = true)), live.shownFirst({ shown.of("frodo.dotyou.cloud", alias, "token-1") }) { signIn, state ->
            shown.remember("frodo.dotyou.cloud", alias, signIn, state)
        }.toList())

        // The next start: shown before the grant answers, which never comes here.
        val nextStart = flow<ReadDriveState> { CompletableDeferred<Unit>().await() }
        assertEquals(PrivateDriveState(offerMakePrivate = true), nextStart.shownFirst({ shown.of("frodo.dotyou.cloud", alias, "token-1") }) { _, _ -> }.first())
        assertEquals(null, shown.of("samwise.dotyou.cloud", alias, "token-1"))
    }

    @Test
    fun aChangedBannerReplacesTheOneShownAndIsRememberedForTheNextStart() = runTest {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = FilesyncPrivateDrive.alias
        shown.remember("frodo.dotyou.cloud", alias, "token-1", PrivateDriveState(offerMakePrivate = true))

        val states = flow { emit(ReadDriveState("token-1", PrivateDriveState(needsSignIn = true))) }
            .shownFirst({ shown.of("frodo.dotyou.cloud", alias, "token-1") }) { signIn, state -> shown.remember("frodo.dotyou.cloud", alias, signIn, state) }.toList()

        assertEquals(listOf(PrivateDriveState(offerMakePrivate = true), PrivateDriveState(needsSignIn = true)), states)
        assertEquals(PrivateDriveState(needsSignIn = true), shown.of("frodo.dotyou.cloud", alias, "token-1"))
    }

    @Test
    fun aGrantThatCouldNotBeReadKeepsTheBannersShown() = runTest {
        val offline = flow { emit(ReadDriveState("token-1", null)) }

        assertEquals(listOf(PrivateDriveState(offerMakePrivate = true)), offline.shownFirst({ PrivateDriveState(offerMakePrivate = true) }) { _, _ -> }.toList())
        assertEquals(listOf(PrivateDriveState()), offline.shownFirst({ null }) { _, _ -> }.toList())
    }

    @Test
    fun aGrantThatCouldNotBeReadLaterKeepsTheNewestBannersNotTheStartsOnes() = runTest {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = VaultPrivateDrive.alias
        shown.remember("frodo.dotyou.cloud", alias, "token-1", PrivateDriveState(offerMakePrivate = true))

        val states = flow { emit(ReadDriveState("token-1", PrivateDriveState())); emit(ReadDriveState("token-1", null)) }
            .shownFirst({ shown.of("frodo.dotyou.cloud", alias, "token-1") }) { signIn, state -> shown.remember("frodo.dotyou.cloud", alias, signIn, state) }.toList()

        assertEquals(listOf(PrivateDriveState(offerMakePrivate = true), PrivateDriveState()), states)
    }

    @Test
    fun aFailedReadsGuessIsShownButTheNextStartOpensWithTheLastRealRead() = runTest {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = EmailPrivateDrive.alias
        shown.remember("frodo.dotyou.cloud", alias, "token-1", PrivateDriveState(offerMakePrivate = true))

        val states = flow { emit(ReadDriveState("token-1", PrivateDriveState(), known = false)) }
            .shownFirst({ shown.of("frodo.dotyou.cloud", alias, "token-1") }) { signIn, state -> shown.remember("frodo.dotyou.cloud", alias, signIn, state) }.toList()

        assertEquals(listOf(PrivateDriveState(offerMakePrivate = true), PrivateDriveState()), states)
        assertEquals(PrivateDriveState(offerMakePrivate = true), shown.of("frodo.dotyou.cloud", alias, "token-1"))
    }

    @Test
    fun aScreenThatComesBackOpensWithWhatWasRememberedSince() = runTest {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = VaultPrivateDrive.alias
        shown.remember("frodo.dotyou.cloud", alias, "token-1", PrivateDriveState(offerMakePrivate = true))
        val made = PrivateDriveState()
        var live = ReadDriveState("token-1", made)
        val states = flow { emit(live) }.shownFirst({ shown.of("frodo.dotyou.cloud", alias, "token-1") }) { signIn, state -> shown.remember("frodo.dotyou.cloud", alias, signIn, state) }

        states.toList()
        live = ReadDriveState("token-1", null)

        assertEquals(listOf(made), states.toList())
    }

    @Test
    fun aNewSignInOpensWithoutTheBannersOfTheOldOneButAStartNotYetReadKeepsThem() {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = VaultPrivateDrive.alias
        shown.remember("frodo.dotyou.cloud", alias, "token-1", PrivateDriveState(needsSignIn = true))

        assertEquals(null, shown.of("frodo.dotyou.cloud", alias, "token-2"))
        assertEquals(PrivateDriveState(needsSignIn = true), shown.of("frodo.dotyou.cloud", alias, null))
        assertEquals(false, stored.values.single().contains("token-1"))
    }

    @Test
    fun aReadStartingAgainUnderTheSameSignInKeepsWhatItShowedEvenAGuess() = runTest {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = FilesyncPrivateDrive.alias
        shown.remember("frodo.dotyou.cloud", alias, "token-1", PrivateDriveState(needsSignIn = true))

        val states = flow { emit(ReadDriveState("token-1", PrivateDriveState(), known = false)); emit(ReadDriveState("token-1", null)) }
            .shownFirst({ shown.of("frodo.dotyou.cloud", alias, "token-1") }) { signIn, state -> shown.remember("frodo.dotyou.cloud", alias, signIn, state) }.toList()

        assertEquals(listOf(PrivateDriveState(needsSignIn = true), PrivateDriveState()), states)
    }

    @Test
    fun anUnreachableGrantUnderANewSignInDropsTheOldSignInsBanners() = runTest {
        val stored = mutableMapOf<String, String>()
        val shown = ShownPrivateDrives(stored::get) { key, value -> stored[key] = value }
        val alias = VaultPrivateDrive.alias
        shown.remember("frodo.dotyou.cloud", alias, "token-1", PrivateDriveState(needsSignIn = true))
        var signIn: String? = null

        val states = flow { signIn = "token-2"; emit(ReadDriveState("token-2", null)) }
            .shownFirst({ shown.of("frodo.dotyou.cloud", alias, signIn) }) { _, _ -> }.toList()

        assertEquals(listOf(PrivateDriveState(needsSignIn = true), PrivateDriveState()), states)
    }

    @Test
    fun aRememberedOfferToMakePrivateFollowsTheDeveloperMenu() {
        val notPrivate = PrivateDriveState(needsSignIn = true, offerMakePrivate = true)

        assertEquals(notPrivate, notPrivate.offeredTo(VaultPrivateDrive, developer = true))
        assertEquals(PrivateDriveState(needsSignIn = true), notPrivate.offeredTo(VaultPrivateDrive, developer = false))
        assertEquals(notPrivate, notPrivate.offeredTo(LocationPrivateDrive, developer = false))
    }
}
