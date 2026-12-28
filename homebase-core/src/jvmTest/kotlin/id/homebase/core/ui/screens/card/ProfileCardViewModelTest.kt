package id.homebase.core.ui.screens.card

import id.homebase.core.config.FAMILY_CIRCLE_ID
import id.homebase.core.config.FRIENDS_CIRCLE_ID
import id.homebase.core.config.WORK_CIRCLE_ID
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import org.jetbrains.skia.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import id.homebase.api.client.ClientException
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.AppPermissionType
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.profilecard.CardRecipients
import id.homebase.chat.profilecard.CardSendOutcome
import id.homebase.chat.profilecard.CardSending
import id.homebase.chat.profilecard.ProfileCardDescriptor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import id.homebase.api.client.connections.CircleWithMembers
import id.homebase.api.client.connections.RedactedCircleDefinition
import id.homebase.core.config.CONTACTS_APP_ID
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileRepository
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.client.profile.ProfileWriteOptions
import id.homebase.api.common.OdinId
import id.homebase.api.image.ArgbImage
import id.homebase.api.image.ImageResult
import id.homebase.api.image.ImageSize
import id.homebase.imageeditor.ui.CropResultBus
import io.github.vinceglb.filekit.PlatformFile
import id.homebase.api.image.ImageUtils
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.screens.profile.ProfileAudience
import id.homebase.core.ui.screens.profile.restoreAcl
import id.homebase.core.ui.screens.profile.saveWithAudience
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import id.homebase.core.share.ShareDestination
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalEncodingApi::class)
class ProfileCardViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    internal class FakeHost : CardHost {
        val emitted = MutableSharedFlow<CardEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<CardEvent> = emitted
        override val isLoaded = MutableStateFlow(true)
        val rendered = CopyOnWriteArrayList<CardPayload>()
        var onExport: () -> Unit = {}
        var disposed = false

        var onRender: (CardPayload) -> Unit = {}

        override fun render(payload: CardPayload) {
            rendered += payload
            onRender(payload)
        }

        override fun exportPng() = onExport()
        var edgeProbes = 0
        override fun probeEdges() {
            edgeProbes++
        }
        var onPaintRequest: () -> Unit = {}
        override fun requestPaint() = onPaintRequest()
        var snapshots = 0
        override suspend fun snapshot(): ImageBitmap {
            snapshots++
            // ImageBitmap(2, 2) needs a graphics implementation that only a Compose scene registers.
            return Bitmap().apply { allocN32Pixels(2, 2) }.asComposeImageBitmap()
        }
        override fun dispose() {
            disposed = true
        }
        var stale = false
        var reloads = 0
        override fun isPageStale() = stale
        override fun reload() {
            reloads++
            stale = false
            isLoaded.value = false
        }

        fun send(event: CardEvent) = check(emitted.tryEmit(event))
    }

    internal class OpenedInApp(val destination: ShareDestination, val png: ByteArray, val fileName: String, val text: String)

    internal class FakeSource(
        var attributes: List<ProfileAttribute>,
        private val defaults: suspend () -> CardSiteDefaults = { CardSiteDefaults() },
        private val posts: suspend () -> List<CardPostEntry> = { emptyList() },
        private val cardRepository: CardRepository? = null,
    ) : ProfileCardSource {
        val imageRequests = mutableListOf<String>()
        val imageEdges = mutableMapOf<String, Int>()
        val written = mutableListOf<ByteArray>()
        var postLoads = 0

        override suspend fun odinId() = OdinId("frodo.dotyou.cloud")
        var liveCards: (suspend () -> List<ProfileAttribute>)? = null
        var attributeLoads = 0
        override suspend fun attributes(): List<ProfileAttribute> {
            attributeLoads++
            return attributes + liveCards?.invoke().orEmpty()
        }

        var circleList: List<CardCircle> = listOf(CardCircle(FRIENDS_CIRCLE_ID, "Friends"), CardCircle(FAMILY_CIRCLE_ID, "Family"))
        override val supportsCircleCards: Boolean get() = cardRepository?.supportsCircleCards ?: true
        var circlesFail = false
        override suspend fun circles(): List<CardCircle> {
            check(!circlesFail) { "circles read failed" }
            return circleList
        }
        val deletedCircles = mutableListOf<Pair<String, Boolean>>()
        var deleteFails = false
        override suspend fun deleteCircle(circleId: String, removeMembers: Boolean) {
            check(!deleteFails) { "delete failed" }
            deletedCircles += circleId to removeMembers
            circleList = circleList.filterNot { it.id == circleId }
        }
        var serverCircles: Set<String>? = null
        var serverCircleReads = 0
        override suspend fun serverCircleIds(): Set<String> {
            serverCircleReads++
            return serverCircles ?: circleList.map { it.id }.toSet()
        }
        override suspend fun saveCircleCard(card: ProfileCard) = cardRepository?.saveCircle(card)
        var profileRepository: ProfileRepository? = null
        override suspend fun saveProfileAttribute(
            type: String,
            data: JsonObject,
            audience: ProfileAudience,
            existing: ProfileAttribute?,
        ) = profileRepository!!.saveWithAudience(type, data, audience, existing)
        override suspend fun restoreProfileAttribute(current: ProfileAttribute, previous: ProfileAttribute) =
            profileRepository!!.restoreAcl(current, previous)
        override suspend fun deleteProfileAttribute(attribute: ProfileAttribute) =
            profileRepository!!.delete(attribute.id, attribute.versionTag)
        var pageImageBytes: ByteArray? = null
        override suspend fun pageImage(url: String) = pageImageBytes
        override suspend fun siteDefaults(odinId: OdinId): CardSiteDefaults {
            siteDefaultLoads++
            return defaults()
        }

        override suspend fun posts(odinId: OdinId): List<CardPostEntry> {
            postLoads++
            return posts()
        }

        override suspend fun imageSrc(image: HomebaseImageData, maxEdge: Int): String {
            imageRequests += image.payloadKey
            imageEdges[image.payloadKey] = maxEdge
            return "data:image/jpeg;base64,${image.payloadKey}"
        }

        override suspend fun writeShareImage(png: ByteArray): String {
            written += png
            return "/cache/share_outbound/share_1.png"
        }

        override val inAppDestinations = listOf(ShareDestination.Feed)
        val openedInApp = mutableListOf<OpenedInApp>()
        var opensInApp = true
        override suspend fun openInApp(destination: ShareDestination, png: ByteArray, fileName: String, text: String): Boolean {
            openedInApp += OpenedInApp(destination, png, fileName, text)
            return opensInApp
        }

        val tiles = mutableMapOf<String, StoredTile>()
        override suspend fun storedTiles(owner: String): Map<String, StoredTile> = tiles.toMap()
        override suspend fun storeTile(owner: String, key: String, payloadHash: String, image: ImageBitmap) {
            tiles[key] = StoredTile(payloadHash, image)
        }
        override suspend fun retainTiles(owner: String, keys: Set<String>) {
            tiles.keys.retainAll(keys)
        }

        val savedDesigns = mutableListOf<String>()
        var onSaveDesign: suspend (String) -> Unit = {}

        override suspend fun savedDesign(): String? = savedDesigns.lastOrNull()

        override suspend fun saveDesign(design: String) {
            onSaveDesign(design)
            savedDesigns += design
        }

        var siteDefaultLoads = 0

        override suspend fun savePublicCard(design: String, overrides: CardOverrides?, known: List<ProfileCard>?) =
            cardRepository?.savePublicCard(design, overrides, known)
    }

    private fun photo(visibility: ProfileVisibility, payloadKey: String) = ProfileAttribute(
        id = Uuid.random(),
        type = ProfileAttributeTypes.PHOTO,
        versionTag = Uuid.random(),
        visibility = visibility,
        data = JsonObject(mapOf(ProfileAttributeTypes.KEY_PROFILE_IMAGE to JsonPrimitive(payloadKey))),
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        keyHeader = KeyHeader.empty(),
        payloads = listOf(PayloadDescriptor(key = payloadKey, lastModified = 1L)),
    )

    private fun name(visibility: ProfileVisibility, givenName: String) = ProfileAttribute(
        id = Uuid.random(),
        type = ProfileAttributeTypes.NAME,
        versionTag = Uuid.random(),
        visibility = visibility,
        data = JsonObject(mapOf(ProfileAttributeTypes.KEY_GIVEN_NAME to JsonPrimitive(givenName))),
    )

    internal val profile = listOf(
        name(ProfileVisibility.ANONYMOUS, "Frodo"),
        name(ProfileVisibility.CONNECTED, "Mr. Frodo"),
        photo(ProfileVisibility.ANONYMOUS, "pub_photo"),
        photo(ProfileVisibility.CONNECTED, "vet_photo"),
    )

    private fun cardPost(slug: String, imageKey: String? = null) = CardPostEntry(
        post = CardPost(id = slug, href = "https://frodo.dotyou.cloud/posts/public-posts/$slug", date = 1),
        image = imageKey?.let {
            HomebaseImageData(driveId = Uuid.random(), fileId = Uuid.random(), payloadKey = it, keyHeader = KeyHeader.empty())
        },
    )

    private fun viewModel(host: CardHost, source: ProfileCardSource) =
        ProfileCardViewModel(source) { host }.also { it.startHost() }

    private fun pngBase64(): String = Base64.encode(
        ImageUtils.encodeArgbToPng(ArgbImage(IntArray(4 * 6) { 0xFF3366CC.toInt() }, 4, 6)),
    )

    @Test
    fun aSentCircleCardIsOpenedOnceTheCirclesAreReadAfterAFailedRead() = runTest(dispatcher) {
        val source = FakeSource(profile).apply { circlesFail = true }
        val vm = viewModel(FakeHost(), source)

        assertFalse(vm.onSentCardOpened(FRIENDS_CIRCLE_ID))
        assertEquals(CardAudience.Public, vm.uiState.value.selectedAudience)

        source.circlesFail = false
        vm.onRetry()
        assertTrue(vm.onSentCardOpened(FRIENDS_CIRCLE_ID))
        assertEquals(FRIENDS_CIRCLE_ID, (vm.uiState.value.selectedAudience as CardAudience.Circle).id)
    }

    @Test
    fun rendersThePublicCardInItsTemplateAsSoonAsDataIsReady() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile)
        viewModel(host, source)

        val payload = host.rendered.single()
        assertEquals(CardDesign.LINKS, payload.design)
        assertEquals("Frodo", payload.data.firstName)
        assertEquals("data:image/jpeg;base64,pub_photo", payload.data.photo?.src)
        assertEquals(listOf("pub_photo"), source.imageRequests)
        assertEquals(true, payload.visitorPreview)
        assertTrue("\"visitorPreview\":true" in payload.toJson())
    }

    @Test
    fun theHostIsBuiltOnceWhenStartedAndGetsTheCardThatWasAlreadyBuilt() = runTest(dispatcher) {
        val host = FakeHost()
        val builtFor = mutableListOf<String>()
        val vm = ProfileCardViewModel(FakeSource(profile)) { odinId -> builtFor += odinId; host }

        assertTrue(builtFor.isEmpty())
        assertNull(vm.host.value)

        vm.startHost()
        vm.startHost()

        assertEquals(listOf("frodo.dotyou.cloud"), builtFor)
        assertEquals(host, vm.host.value)
        assertEquals(listOf("Frodo"), host.rendered.map { it.data.firstName })
    }

    @Test
    fun showingTheCardScreenStartsTheHost() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = ProfileCardViewModel(FakeSource(profile)) { host }

        vm.onScreenShown()

        assertEquals(host, vm.host.value)
        assertEquals(1, host.rendered.size)
    }

    @Test
    fun clearingBeforeTheHostStartedBuildsNothing() = runTest(dispatcher) {
        var built = 0
        val store = ViewModelStore()
        ViewModelProvider.create(
            store,
            viewModelFactory { initializer { ProfileCardViewModel(FakeSource(profile)) { built++; FakeHost() } } },
        )[ProfileCardViewModel::class]

        store.clear()

        assertEquals(0, built)
    }

    @Test
    fun designSwitchRerendersWithoutReencoding() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile)
        val vm = viewModel(host, source)
        val requestsAfterLoad = source.imageRequests.toList()

        vm.onDesignSelected(CardDesign.DOSSIER)
        vm.onDesignSelected(CardDesign.DOSSIER)

        assertEquals(listOf(CardDesign.LINKS, CardDesign.DOSSIER), host.rendered.map { it.design })
        assertEquals(requestsAfterLoad, source.imageRequests)
    }

    @Test
    fun aThemeKeepsTheLayoutAndUndoTakesItBack() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        advanceUntilIdle()
        val before = vm.uiState.value.overrides
        val broadsheet = CARD_THEMES.first { it.id == "broadsheet" }

        vm.onThemeSelected(broadsheet)
        advanceUntilIdle()

        assertEquals(CardDesign.LINKS, vm.uiState.value.design)
        assertEquals(before.withTheme(broadsheet, CardDesign.LINKS), vm.uiState.value.overrides)
        assertTrue(vm.uiState.value.overrides.isTheme(broadsheet, CardDesign.LINKS))
        assertEquals(CardDesign.LINKS, host.rendered.last().design)
        assertEquals("newsreader", host.rendered.last().overrides?.type?.display)

        vm.onUndo()
        advanceUntilIdle()
        assertEquals(before, vm.uiState.value.overrides)
    }

    @Test
    fun shuffleRollsTheLookOnTheSameLayoutMarksNothingAndOneUndoTakesItBack() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        advanceUntilIdle()
        val orchard = CARD_THEMES.first { it.id == "orchard" }
        vm.onThemeSelected(orchard)
        advanceUntilIdle()

        repeat(5) {
            val previous = vm.uiState.value.overrides
            vm.onShuffle()
            advanceUntilIdle()
            assertEquals(CardDesign.LINKS, vm.uiState.value.design)
            assertTrue(vm.uiState.value.shuffled)
            assertTrue(vm.uiState.value.overrides.isReadable(CardDesign.LINKS))
            assertNotEquals(previous, vm.uiState.value.overrides)
        }

        val rolled = vm.uiState.value.overrides
        vm.onShuffle()
        advanceUntilIdle()
        vm.onUndo()
        advanceUntilIdle()
        assertEquals(rolled, vm.uiState.value.overrides)
        assertEquals(CardDesign.LINKS, vm.uiState.value.design)
    }

    @Test
    fun undoKeepsTheFieldsSavedSinceThatStep() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile, posts = { listOf(cardPost("p1")) }))
        advanceUntilIdle()
        vm.onThemeSelected(CARD_THEMES.first { it.id == "orchard" })
        vm.onThemeSelected(CARD_THEMES.first { it.id == "broadsheet" })
        advanceUntilIdle()

        vm.onSectionShown(CARD_SECTION_POSTS, false)
        advanceUntilIdle()
        vm.onUndo()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.overrides.isTheme(CARD_THEMES.first { it.id == "orchard" }, CardDesign.LINKS))
        assertEquals(listOf(CARD_SECTION_POSTS), vm.uiState.value.overrides.fields?.hiddenSections)
        assertEquals(emptyList(), host.rendered.last().data.posts)
    }

    @Test
    fun aLayoutKeepsTheLookAndUndoTakesItBack() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        advanceUntilIdle()
        val orchard = CARD_THEMES.first { it.id == "orchard" }
        vm.onThemeSelected(orchard)
        advanceUntilIdle()
        val themed = vm.uiState.value.overrides

        vm.onDesignSelected(CardDesign.BOARD)
        advanceUntilIdle()

        assertEquals(CardDesign.BOARD, vm.uiState.value.design)
        assertEquals(themed.switchedTo(CardDesign.BOARD).readableOn(CardDesign.BOARD), vm.uiState.value.overrides)
        assertEquals(themed.palette, vm.uiState.value.overrides.palette)
        assertEquals(themed.type, vm.uiState.value.overrides.type)
        assertEquals(themed.buttons, vm.uiState.value.overrides.buttons)
        assertTrue(vm.uiState.value.overrides.isTheme(orchard, CardDesign.BOARD), "the same look on another layout is still that theme")

        vm.onUndo()
        advanceUntilIdle()
        assertEquals(CardDesign.LINKS, vm.uiState.value.design)
        assertEquals(themed, vm.uiState.value.overrides)
    }

    @Test
    fun aDesignPickedBeforeTheSiteDefaultsArriveIsKept() = runTest(dispatcher) {
        val host = FakeHost()
        val defaults = CompletableDeferred<CardSiteDefaults>()
        val vm = viewModel(host, FakeSource(profile, defaults = { defaults.await() }))

        vm.onDesignSelected(CardDesign.COLLAGE)
        defaults.complete(CardSiteDefaults(design = CardDesign.POSTER))
        advanceUntilIdle()

        assertEquals(CardDesign.COLLAGE, vm.uiState.value.design)
        assertEquals(listOf(CardDesign.COLLAGE), host.rendered.map { it.design })
    }

    @Test
    fun anUnsavedEditorPreviewRevertsWhenDiscarded() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))

        vm.onDesignSelected(CardDesign.DOSSIER)
        assertEquals(CardDesign.DOSSIER, vm.uiState.value.design)
        assertEquals(CardDesign.LINKS, vm.uiState.value.savedDesign)
        assertTrue(vm.uiState.value.canSaveDesign)

        vm.onPreviewDiscarded()

        assertEquals(CardDesign.LINKS, vm.uiState.value.design)
        assertFalse(vm.uiState.value.canSaveDesign)
        assertEquals(listOf(CardDesign.LINKS, CardDesign.DOSSIER, CardDesign.LINKS), host.rendered.map { it.design })
    }

    @Test
    fun aSavedDesignOutlivesTheSiteDefaultOnTheNextShowing() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile)
        val vm = viewModel(host, source)
        vm.onDesignSelected(CardDesign.COLLAGE)

        val event = async { vm.events.first() }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaved, event.await())
        assertEquals(listOf(CardDesign.COLLAGE), source.savedDesigns)
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.savedDesign)
        assertNull(vm.uiState.value.previewDesign)
        assertFalse(vm.uiState.value.isSavingDesign)

        vm.onScreenShown()
        advanceUntilIdle()

        assertEquals(CardDesign.COLLAGE, vm.uiState.value.design)
        assertEquals(CardDesign.COLLAGE, host.rendered.last().design)
    }

    private fun cardAttribute(design: String) = profileCardAttribute(JsonObject(mapOf("design" to JsonPrimitive(design))))

    @Test
    fun aStoredPublicCardBeatsTheLocalAndSiteDesign() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile + cardAttribute(CardDesign.DOSSIER)))

        assertEquals(CardDesign.DOSSIER, vm.uiState.value.savedDesign)
        assertEquals(CardDesign.DOSSIER, host.rendered.single().design)
    }

    private fun openCardSavedWith(palette: String): ProfileCardViewModel {
        val data = Json.parseToJsonElement("""{"design":"links","overrides":{"palette":{$palette}}}""").jsonObject
        val store = FakeCardStore(keepWrites = true, attributes = listOf(profileCardAttribute(data)))
        val source = FakeSource(profile, cardRepository = CardRepository(store)).apply { liveCards = { store.attributes } }
        return viewModel(FakeHost(), source)
    }

    private val oldCloudPalette =
        """"ground":"#F1F3F6","ink":"#1B1F24","muted":"#5C6673","surface":"#FFFFFF","surfaceInk":"#1B1F24""""

    @Test
    fun aCardSavedWithTheOldCloudPaletteStillLoadsAsTheDefaultStyle() = runTest(dispatcher) {
        val vm = openCardSavedWith(oldCloudPalette)

        val overrides = vm.uiState.value.overrides
        assertEquals(CardDesign.LINKS, vm.uiState.value.design)
        val styles = cardStylesFor(CardDesign.LINKS)
        val matched = styles.first { it.matches(overrides) }
        assertEquals(DEFAULT_STYLE_ID, matched.id)
        assertTrue(matched.isDefault)
        assertNull(customStyle(styles, overrides, CardDesign.LINKS))
    }

    @Test
    fun theSameOldCloudCardWithAnAccentStillShowsTheDefaultColours() = runTest(dispatcher) {
        val vm = openCardSavedWith("""$oldCloudPalette,"accent":"#2E6FB5"""")

        val overrides = vm.uiState.value.overrides
        assertEquals(CardDesign.LINKS, vm.uiState.value.design)
        val styles = cardStylesFor(CardDesign.LINKS)
        assertEquals("#2E6FB5", overrides.valueOf(CardOption.ACCENT))
        assertEquals(DEFAULT_STYLE_ID, styles.single { it.matches(overrides) }.id)
        assertNull(customStyle(styles, overrides, CardDesign.LINKS))
    }

    @Test
    fun anUnknownStoredDesignFallsBackToTheTemplate() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile + cardAttribute("hologram")))

        assertEquals(CardDesign.LINKS, vm.uiState.value.savedDesign)
    }

    private suspend fun CardWireHarness.awaitPuts(n: Int) = settle { puts >= n }


    internal class FakePhotoStore : CardPhotoStore {
        val deleted = MutableStateFlow(emptyList<CardOwnPhoto>())
        private var uploads = 0
        override suspend fun upload(bytes: ByteArray, audience: CardAudience) = CardOwnPhoto("photo-${++uploads}", "key")
        val linkThumbAcls = mutableListOf<AccessControlList>()
        var failDeletes = 0
        val uploadStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        var uploadGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var failLinkThumbUploads = false
        override suspend fun uploadLinkThumb(bytes: ByteArray, acl: AccessControlList): CardOwnPhoto {
            if (failLinkThumbUploads) error("upload failed")
            linkThumbAcls += acl
            uploadGate?.let { uploadStarted.complete(Unit); it.await() }
            return CardOwnPhoto("thumb-${++uploads}", LINK_THUMB_KEY)
        }
        override suspend fun bytes(photo: CardOwnPhoto) = byteArrayOf(1)
        override suspend fun image(photo: CardOwnPhoto) =
            HomebaseImageData(driveId = Uuid.random(), fileId = Uuid.random(), payloadKey = photo.fileId, keyHeader = KeyHeader.empty())
        override suspend fun delete(photo: CardOwnPhoto) {
            if (failDeletes > 0) {
                failDeletes--
                error("delete failed")
            }
            deleted.update { it + photo }
        }
    }

    // The picked file is read on IO. An unconfined Main would carry the ViewModel on there, rendering from two threads at once.
    private fun confinedMain() = StandardTestDispatcher().also { Dispatchers.setMain(it) }

    // Reading the picked file hops to IO, so the upload waits on the state, not on idle.
    private suspend fun ProfileCardViewModel.uploadOwnPhoto(bus: CropResultBus, file: PlatformFile, fileId: String, use: OwnPhotoUse = OwnPhotoUse.BACKGROUND) {
        val cropper = CoroutineScope(Dispatchers.Unconfined).async { events.first { it is ProfileCardEvent.NavigateToCropper } }
        onOwnPhotoPicked(file, use)
        val request = (cropper.await() as ProfileCardEvent.NavigateToCropper).requestId
        bus.postResult(request, ImageResult(byteArrayOf(1), ImageSize(1, 1), ImageSize(1, 1)))
        uiState.first { !it.isUploadingOwnPhoto && it.overrides.ownPhoto?.fileId == fileId }
    }

    @Test
    fun undoingBackToAnEarlierUploadSavesThatPhotoAndDeletesTheLaterOne() = runTest(confinedMain()) {
        val photos = FakePhotoStore()
        val bus = CropResultBus()
        val vm = ProfileCardViewModel(FakeSource(profile), photos, bus) { FakeHost() }.also { it.startHost() }
        val file = PlatformFile(kotlin.io.path.createTempFile().toFile().apply { writeBytes(byteArrayOf(1)) })

        vm.uploadOwnPhoto(bus, file, "photo-1")
        vm.uploadOwnPhoto(bus, file, "photo-2")
        vm.onUndo()
        assertEquals("photo-1", vm.uiState.value.overrides.ownPhoto?.fileId)
        val saved = async { vm.events.first { it == ProfileCardEvent.DesignSaved } }
        vm.onSaveDesign()
        saved.await()

        assertEquals(listOf(CardOwnPhoto("photo-2", "key")), photos.deleted.first { it.isNotEmpty() })
        assertEquals(CardOwnPhoto("photo-1", "key"), vm.uiState.value.savedOverrides.ownPhoto)
    }

    @Test
    fun aBannerUploadOnABannerDesignWithNoStoredBannerPutsThePhotoInTheBanner() = runTest(confinedMain()) {
        val cover = HomebaseImageData(driveId = Uuid.random(), fileId = Uuid.random(), payloadKey = "hdr", keyHeader = KeyHeader.empty())
        val bus = CropResultBus()
        val vm = ProfileCardViewModel(FakeSource(profile, defaults = { CardSiteDefaults(header = cover) }), FakePhotoStore(), bus) { FakeHost() }.also { it.startHost() }
        advanceUntilIdle()
        vm.onDesignSelected(CardDesign.BENTO)
        advanceUntilIdle()
        assertNull(vm.uiState.value.overrides.header)
        val file = PlatformFile(kotlin.io.path.createTempFile().toFile().apply { writeBytes(byteArrayOf(1)) })

        vm.uploadOwnPhoto(bus, file, "photo-1", OwnPhotoUse.BANNER)

        assertEquals(CardHeader(CardHeaders.BANNER, CardHeaders.OWN), vm.uiState.value.overrides.header)
    }

    @Test
    fun aReplacedPublicPhotoIsDeletedThoughACircleCardBorrowsThePublicCard() = runTest(confinedMain()) {
        val photos = FakePhotoStore()
        val bus = CropResultBus()
        val store = FakeCardStore(keepWrites = true)
        val source = FakeSource(profile, cardRepository = CardRepository(store)).apply {
            liveCards = { store.attributes }
            circleList = listOf(CardCircle("book-club", "Book club"))
        }
        val vm = ProfileCardViewModel(source, photos, bus) { FakeHost() }.also { it.startHost() }
        advanceUntilIdle()
        val file = PlatformFile(kotlin.io.path.createTempFile().toFile().apply { writeBytes(byteArrayOf(1)) })

        vm.uploadOwnPhoto(bus, file, "photo-1")
        val first = async { vm.events.first { it == ProfileCardEvent.DesignSaved } }
        vm.onSaveDesign()
        first.await()
        vm.onPhotoChanged()
        vm.uiState.first { s -> s.cards.any { it.audience is CardAudience.Circle && it.overrides.ownPhoto?.fileId == "photo-1" } }
        vm.uploadOwnPhoto(bus, file, "photo-2")
        val second = async { vm.events.first { it == ProfileCardEvent.DesignSaved } }
        vm.onSaveDesign()
        second.await()

        assertEquals(listOf(CardOwnPhoto("photo-1", "key")), photos.deleted.first { it.isNotEmpty() })
    }

    @Test
    fun leavingTheEditorWhileASaveIsUnderWayKeepsThePhotoBeingSaved() = runTest(confinedMain()) {
        val photos = FakePhotoStore()
        val bus = CropResultBus()
        val gate = CompletableDeferred<Unit>()
        val source = FakeSource(profile).apply { onSaveDesign = { gate.await() } }
        val vm = ProfileCardViewModel(source, photos, bus) { FakeHost() }.also { it.startHost() }
        advanceUntilIdle()
        val file = PlatformFile(kotlin.io.path.createTempFile().toFile().apply { writeBytes(byteArrayOf(1)) })
        vm.uploadOwnPhoto(bus, file, "photo-1")

        val saved = async { vm.events.first { it == ProfileCardEvent.DesignSaved } }
        vm.onSaveDesign()
        vm.onPreviewDiscarded()
        gate.complete(Unit)
        saved.await()
        advanceUntilIdle()

        assertEquals(CardOwnPhoto("photo-1", "key"), vm.uiState.value.savedOverrides.ownPhoto)
        assertEquals(emptyList(), photos.deleted.value)
    }

    private fun TestScope.assertOwnSrc(host: FakeHost, src: String) {
        advanceUntilIdle()
        assertEquals(src, host.rendered.last().data.own?.src, "rendered ${host.rendered.map { it.data.own?.src }}")
    }

    @Test
    fun undoingAReplacedOwnPhotoDrawsTheEarlierPhotoAgain() = runTest(confinedMain()) {
        val host = FakeHost()
        val bus = CropResultBus()
        val vm = ProfileCardViewModel(FakeSource(profile), FakePhotoStore(), bus) { host }.also { it.startHost() }
        advanceUntilIdle()
        val file = PlatformFile(kotlin.io.path.createTempFile().toFile().apply { writeBytes(byteArrayOf(1)) })
        vm.uploadOwnPhoto(bus, file, "photo-1")
        vm.uploadOwnPhoto(bus, file, "photo-2")
        assertOwnSrc(host, "data:image/jpeg;base64,photo-2")

        vm.onUndo()

        assertOwnSrc(host, "data:image/jpeg;base64,photo-1")
    }

    @Test
    fun aSaveThatFailsAfterTheEditorWasLeftDeletesTheEditsPhotos() = runTest(confinedMain()) {
        val photos = FakePhotoStore()
        val bus = CropResultBus()
        val gate = CompletableDeferred<Unit>()
        val source = FakeSource(profile).apply { onSaveDesign = { gate.await(); error("offline") } }
        val vm = ProfileCardViewModel(source, photos, bus) { FakeHost() }.also { it.startHost() }
        advanceUntilIdle()
        val file = PlatformFile(kotlin.io.path.createTempFile().toFile().apply { writeBytes(byteArrayOf(1)) })
        vm.uploadOwnPhoto(bus, file, "photo-1")

        val failed = async { vm.events.first { it == ProfileCardEvent.DesignSaveFailed } }
        vm.onSaveDesign()
        vm.onPreviewDiscarded()
        gate.complete(Unit)
        failed.await()

        assertEquals(listOf(CardOwnPhoto("photo-1", "key")), photos.deleted.first { it.isNotEmpty() })
    }

    @Test
    fun saveWaitsForAnOwnPhotoUpload() {
        val state = ProfileCardUiState(previewOverrides = CardOverrides(socials = "bar"))
        assertTrue(state.canSaveDesign)
        assertFalse(state.copy(isUploadingOwnPhoto = true).canSaveDesign)
    }

    @Test
    fun savingOnASupportingServerWritesTheCard() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val source = FakeSource(profile, cardRepository = wire.cardRepository())
        val vm = viewModel(FakeHost(), source)
        vm.onDesignSelected(CardDesign.COLLAGE)

        val event = async { vm.events.first() }
        vm.onSaveDesign()
        event.await()
        wire.awaitPuts(1)

        val body = wire.putBodies.single().jsonObject
        assertEquals(ProfileAttributeTypes.PROFILE_CARD, body["type"]?.jsonPrimitive?.content)
        assertEquals("anonymous", body["visibility"]?.jsonPrimitive?.content)
        assertEquals(1000, body["priority"]?.jsonPrimitive?.int)
        assertEquals(JsonPrimitive("collage"), body["data"]!!.jsonObject["design"])
        assertEquals(listOf(CardDesign.COLLAGE), source.savedDesigns)
    }

    @Test
    fun onAnUnsupportedServerOnlyTheOldPathRunsAndNoErrorShows() = runTest(dispatcher) {
        val wire = CardWireHarness { CardWireHarness.Reply.Problem(400, CardWireHarness.UNKNOWN_CARD_TYPE_400) }
        val source = FakeSource(profile, cardRepository = wire.cardRepository())
        val vm = viewModel(FakeHost(), source)
        vm.onDesignSelected(CardDesign.COLLAGE)

        val event = async { vm.events.first() }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaved, event.await())
        assertFalse(vm.uiState.value.loadFailed)
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.savedDesign)
        assertEquals(1, wire.puts)

        vm.onDesignSelected(CardDesign.POSTER)
        val second = async { vm.events.first() }
        vm.onSaveDesign()
        assertEquals(ProfileCardEvent.DesignSaved, second.await())
        assertEquals(1, wire.puts, "the unsupported answer must be remembered, not retried")
    }

    @Test
    fun anOfflinePublicSaveIsReportedKeepsTheEditAndLandsWhenSavedAgain() = runTest(dispatcher) {
        val store = FakeCardStore(listOf(cardAttribute(CardDesign.BOARD)), keepWrites = true).apply { failWith = RuntimeException("offline") }
        fun openCard() = viewModel(FakeHost(), FakeSource(profile, cardRepository = CardRepository(store)).apply { liveCards = { store.attributes } })
        val vm = openCard()
        vm.onDesignSelected(CardDesign.COLLAGE)

        val failed = async { vm.events.first() }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaveFailed, failed.await())
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.design)
        assertEquals(CardDesign.BOARD, vm.uiState.value.savedDesign)
        assertTrue(vm.uiState.value.canSaveDesign)
        assertEquals(CardDesign.BOARD, openCard().uiState.value.savedDesign)

        store.failWith = null
        val saved = async { vm.events.first() }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaved, saved.await())
        assertEquals(CardDesign.COLLAGE, openCard().uiState.value.savedDesign)
    }

    @Test
    fun aLocalWriteFailingAfterTheCardLandedStillSaves() = runTest(dispatcher) {
        val store = FakeCardStore()
        val source = FakeSource(profile, cardRepository = CardRepository(store)).apply { onSaveDesign = { error("disk full") } }
        val vm = viewModel(FakeHost(), source)
        vm.onDesignSelected(CardDesign.COLLAGE)

        val event = async { vm.events.first() }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaved, event.await())
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.savedDesign)
        assertEquals(1, store.writes.size)
    }

    @Test
    fun aPublicSaveWaitsForTheCardWrite() = runTest(dispatcher) {
        val store = FakeCardStore().apply { gate = CompletableDeferred() }
        val source = FakeSource(profile, cardRepository = CardRepository(store))
        val vm = viewModel(FakeHost(), source)
        vm.onDesignSelected(CardDesign.COLLAGE)

        val event = async { vm.events.first() }
        vm.onSaveDesign()

        assertTrue(vm.uiState.value.isSavingDesign)
        assertFalse(event.isCompleted)
        assertTrue(source.savedDesigns.isEmpty())
        store.gate!!.complete(Unit)
        assertEquals(ProfileCardEvent.DesignSaved, event.await())
        assertFalse(vm.uiState.value.isSavingDesign)
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.savedDesign)
        assertEquals(1, store.writes.size)
    }

    private suspend fun TestScope.saveCollectingEvents(
        vm: ProfileCardViewModel,
        design: String,
    ): List<ProfileCardEvent> {
        val events = mutableListOf<ProfileCardEvent>()
        val collector = backgroundScope.launch { vm.events.collect { events += it } }
        vm.onDesignSelected(design)
        vm.onSaveDesign()
        advanceUntilIdle()
        collector.cancel()
        return events
    }

    @Test
    fun savingDoesNotRefetchTheSiteDefaults() = runTest(dispatcher) {
        val source = FakeSource(profile)
        val vm = viewModel(FakeHost(), source)
        assertEquals(1, source.siteDefaultLoads)

        val events = saveCollectingEvents(vm, CardDesign.COLLAGE)

        assertEquals(listOf<ProfileCardEvent>(ProfileCardEvent.DesignSaved), events)
        assertEquals(listOf(CardDesign.COLLAGE), source.savedDesigns)

        vm.onScreenShown()
        advanceUntilIdle()
        assertEquals(1, source.siteDefaultLoads)
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.savedDesign)
    }

    @Test
    fun aDesignSavedEarlierWinsOverTheSiteDesign() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile).apply { savedDesigns += CardDesign.DOSSIER }
        val vm = viewModel(host, source)

        assertEquals(CardDesign.DOSSIER, vm.uiState.value.savedDesign)
        assertEquals(listOf(CardDesign.DOSSIER), host.rendered.map { it.design })
    }

    @Test
    fun aLocallySavedBoardWithNoCardAttributeKeepsEmptyPublicOverrides() = runTest(dispatcher) {
        val source = FakeSource(profile).apply { savedDesigns += CardDesign.BOARD }
        val vm = viewModel(FakeHost(), source)

        val publicCard = vm.uiState.value.cards.single { it.audience == CardAudience.Public }
        assertEquals(CardDesign.BOARD, publicCard.design)
        assertEquals(CardOverrides.EMPTY, publicCard.overrides)
    }

    @Test
    fun edgesAreProbedOnlyOnceTheRenderHasPaintedAndFollowTheirDesign() = runTest(dispatcher) {
        val host = FakeHost().apply { onPaintRequest = { send(CardEvent.Painted) } }
        val vm = viewModel(host, FakeSource(profile))
        var paints = 0
        backgroundScope.launch { vm.paintWhileAttached { paints++ } }

        assertEquals(0, host.edgeProbes)
        host.send(CardEvent.Ready(layout = CardDesign.LINKS, ms = 1))
        assertEquals(1, host.edgeProbes)
        assertEquals(1, paints)
        host.send(CardEvent.Edges(topArgb = 0xFF111111.toInt(), bottomArgb = 0xFF222222.toInt()))
        assertEquals(0xFF222222.toInt(), vm.uiState.value.cardBottomArgb)

        // Poster drops the light colours, so its edges are unknown until it paints.
        vm.onDesignSelected(CardDesign.POSTER)
        assertNull(vm.uiState.value.cardBottomArgb)
        assertEquals(0xFF222222.toInt(), vm.uiState.value.paintedBottomArgb)
        host.send(CardEvent.Edges(topArgb = 0xFF333333.toInt(), bottomArgb = 0xFF444444.toInt()))
        assertEquals(0xFF444444.toInt(), vm.uiState.value.paintedBottomArgb)
        vm.onDesignSelected(CardDesign.LINKS)
        assertEquals(0xFF111111.toInt(), vm.uiState.value.cardTopArgb)
        assertEquals(0xFF222222.toInt(), vm.uiState.value.cardBottomArgb)
    }

    @Test
    fun aPageThatNeverAnswersThePaintRequestStillGoesLive() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        var paints = 0
        backgroundScope.launch { vm.paintWhileAttached { paints++ } }

        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 1))
        advanceTimeBy(2.seconds)

        assertEquals(1, paints)
        assertEquals(1, host.edgeProbes)
    }

    @Test
    fun theCoverIsCapturedOncePerPaintAndDroppedWhenTheSavedDesignChanges() = runTest(dispatcher) {
        val host = FakeHost().apply { onPaintRequest = { send(CardEvent.Painted) } }
        val vm = viewModel(host, FakeSource(profile))
        backgroundScope.launch { vm.paintWhileAttached {} }

        vm.captureCover()
        assertEquals(0, host.snapshots)

        host.send(CardEvent.Ready(layout = CardDesign.LINKS, ms = 1))
        vm.captureCover()
        vm.captureCover()
        assertEquals(1, host.snapshots)
        assertEquals(CardDesign.LINKS, assertNotNull(vm.cover.value).design)

        vm.onDesignSelected(CardDesign.DOSSIER)
        vm.onSaveDesign()
        assertNull(vm.cover.value)
    }

    @Test
    fun aDesignSwitchHoldsAStillOfTheOutgoingDesignUntilTheNewOnePaints() = runTest(dispatcher) {
        val host = FakeHost().apply { onPaintRequest = { send(CardEvent.Painted) } }
        val vm = viewModel(host, FakeSource(profile))
        backgroundScope.launch { vm.paintWhileAttached {} }
        vm.onDesignCoverDrawn(true)
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 1))
        assertNull(vm.designCover.value)
        val outgoing = vm.uiState.value.design

        vm.onDesignSelected(CardDesign.DOSSIER)

        assertEquals(1, host.snapshots)
        val cover = assertNotNull(vm.designCover.value)
        assertTrue(vm.uiState.value.isSwitchingDesign)
        assertEquals(outgoing, host.rendered.last().design, "the new design waits for the cover")

        vm.onDesignCoverShown(cover)
        assertEquals(CardDesign.DOSSIER, host.rendered.last().design)

        host.send(CardEvent.Ready(layout = CardDesign.DOSSIER, ms = 1))
        assertTrue(vm.uiState.value.isSwitchingDesign)
        host.send(CardEvent.Edges(topArgb = null, bottomArgb = null))

        assertFalse(vm.uiState.value.isSwitchingDesign)
    }

    @Test
    fun anUndoBeforeTheSwitchedDesignRendersLiftsItsStill() = runTest(dispatcher) {
        val host = FakeHost().apply { onPaintRequest = { send(CardEvent.Painted) } }
        val vm = viewModel(host, FakeSource(profile))
        backgroundScope.launch { vm.paintWhileAttached {} }
        vm.onDesignCoverDrawn(true)
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 1))
        val rendered = host.rendered.size

        vm.onDesignSelected(CardDesign.DOSSIER)
        vm.onUndo()
        vm.onDesignCoverShown(assertNotNull(vm.designCover.value))

        assertEquals(rendered, host.rendered.size, "the card already shows the design undone to")
        assertFalse(vm.uiState.value.isSwitchingDesign, "no paint is coming, so the still must not stay over the card")
    }

    @Test
    fun aDesignSwitchBeforeTheCardIsReadyTakesNoStill() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))

        vm.onDesignSelected(CardDesign.DOSSIER)

        assertEquals(0, host.snapshots)
        assertNull(vm.designCover.value)
        assertFalse(vm.uiState.value.isSwitchingDesign)
    }

    @Test
    fun theCardLinkIsTheIdentitysCardPage() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile))
        advanceUntilIdle()

        assertEquals("https://frodo.dotyou.cloud/card", vm.uiState.value.cardLink)
    }

    private suspend fun TestScope.saveFromTheEditor(vm: ProfileCardViewModel, design: String): ProfileCardEvent {
        vm.onContentEditorShown()
        vm.onDesignSelected(design)
        val event = async { vm.events.first() }
        vm.onSaveDesign()
        return event.await().also { advanceUntilIdle() }
    }

    @Test
    fun theSharePanelOpensOnTheReturnFromAnEditorThatSavedToTheServer() = runTest(dispatcher) {
        val store = FakeCardStore()
        val vm = viewModel(FakeHost(), FakeSource(profile, cardRepository = CardRepository(store)))
        vm.onLeftForEditor()

        assertEquals(ProfileCardEvent.DesignSaved, saveFromTheEditor(vm, CardDesign.COLLAGE))
        assertEquals(1, store.writes.size)
        assertFalse(vm.uiState.value.isSharePanelOpen)

        assertTrue(vm.takeSheetOpenOnReturn())
        assertTrue(vm.uiState.value.isSharePanelOpen)
        vm.onSharePanelClosed()
        assertFalse(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun aPublicSaveOpensTheSharePanelOnTheReturnOnlyOnceTheServerConfirmsIt() = runTest(dispatcher) {
        val store = FakeCardStore().apply { gate = CompletableDeferred() }
        val vm = viewModel(FakeHost(), FakeSource(profile, cardRepository = CardRepository(store)))
        vm.onLeftForEditor()
        vm.onContentEditorShown()
        vm.onDesignSelected(CardDesign.COLLAGE)
        val event = async { vm.events.first() }
        vm.onSaveDesign()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isSavingDesign)
        assertFalse(event.isCompleted)

        store.gate!!.complete(Unit)
        assertEquals(ProfileCardEvent.DesignSaved, event.await())
        assertTrue(vm.takeSheetOpenOnReturn())
        assertTrue(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun theCardLinkCarriesTheDesignThePhoneKeeps() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile, cardRepository = CardRepository(FakeCardStore())))

        saveFromTheEditor(vm, CardDesign.COLLAGE)

        assertEquals("https://frodo.dotyou.cloud/card?design=${CardDesign.COLLAGE}", vm.uiState.value.cardLink)
    }

    @Test
    fun aPublicSaveTheServerRefusesOpensNoSharePanelOnTheReturn() = runTest(dispatcher) {
        val store = FakeCardStore().apply { failWith = IllegalStateException("offline") }
        val vm = viewModel(FakeHost(), FakeSource(profile, cardRepository = CardRepository(store)))
        vm.onLeftForEditor()

        assertEquals(ProfileCardEvent.DesignSaveFailed, saveFromTheEditor(vm, CardDesign.COLLAGE))

        assertTrue(vm.takeSheetOpenOnReturn())
        assertFalse(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun theSharePanelStaysShutAfterAFailedSaveOnAServerWithoutTheCardType() = runTest(dispatcher) {
        // Without the card type the local design is the only copy, so its failure fails the save.
        val source = FakeSource(profile).apply { onSaveDesign = { throw IllegalStateException("disk full") } }
        val vm = viewModel(FakeHost(), source)
        vm.onLeftForEditor()

        assertEquals(ProfileCardEvent.DesignSaveFailed, saveFromTheEditor(vm, CardDesign.DOSSIER))

        vm.takeSheetOpenOnReturn()
        assertFalse(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun theSharePanelStaysShutAfterASaveFromAnEditorNotOpenedFromTheCard() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile, cardRepository = CardRepository(FakeCardStore())))

        assertEquals(ProfileCardEvent.DesignSaved, saveFromTheEditor(vm, CardDesign.COLLAGE))

        assertFalse(vm.takeSheetOpenOnReturn())
        assertFalse(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun anEditorLeftForElsewhereOpensNoSharePanelOnALaterVisitToTheCard() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile, cardRepository = CardRepository(FakeCardStore())))
        vm.onLeftForEditor()
        vm.onContentEditorShown()
        vm.onEditorLeft()

        assertEquals(ProfileCardEvent.DesignSaved, saveFromTheEditor(vm, CardDesign.COLLAGE))
        vm.onEditorLeft()

        vm.takeSheetOpenOnReturn()
        assertFalse(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun theShareActionOpensTheSharePanel() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile))

        vm.onShareCardClicked()

        assertTrue(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun aFailedSaveKeepsThePreviewAndTheSavedDesign() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile).apply { onSaveDesign = { throw IllegalStateException("offline") } }
        val vm = viewModel(host, source)
        vm.onDesignSelected(CardDesign.DOSSIER)

        val event = async { vm.events.first() }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaveFailed, event.await())
        val state = vm.uiState.value
        assertEquals(CardDesign.DOSSIER, state.design)
        assertEquals(CardDesign.LINKS, state.savedDesign)
        assertFalse(state.isSavingDesign)
        assertTrue(state.canSaveDesign)
    }

    @Test
    fun savingShowsProgressAndIgnoresARepeatTap() = runTest(dispatcher) {
        val host = FakeHost()
        val gate = CompletableDeferred<Unit>()
        val source = FakeSource(profile).apply { onSaveDesign = { gate.await() } }
        val vm = viewModel(host, source)
        vm.onDesignSelected(CardDesign.POSTER)

        vm.onSaveDesign()
        vm.onSaveDesign()
        assertTrue(vm.uiState.value.isSavingDesign)
        assertFalse(vm.uiState.value.canSaveDesign)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSavingDesign)
        assertEquals(listOf(CardDesign.POSTER), source.savedDesigns)
    }

    @Test
    fun pickingADesignIsADraftUntilSaveAndDiscardKeepsTheOldOne() = runTest(dispatcher) {
        val source = FakeSource(profile)
        val vm = viewModel(FakeHost(), source)

        vm.onDesignSelected(CardDesign.DOSSIER)
        advanceUntilIdle()

        assertTrue(source.savedDesigns.isEmpty())
        assertEquals(CardDesign.DOSSIER, vm.uiState.value.design)
        assertTrue(vm.uiState.value.canSaveDesign)

        vm.onPreviewDiscarded()

        assertEquals(CardDesign.LINKS, vm.uiState.value.design)
        assertTrue(source.savedDesigns.isEmpty())

        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(listOf(CardDesign.POSTER), source.savedDesigns)
    }

    @Test
    fun savingTheUnchangedDesignDoesNothing() = runTest(dispatcher) {
        val source = FakeSource(profile)
        val vm = viewModel(FakeHost(), source)

        vm.onSaveDesign()

        assertTrue(source.savedDesigns.isEmpty())
        assertFalse(vm.uiState.value.isSavingDesign)
    }

    @Test
    fun shareDecodesThePngAndHandsTheCachedFileOn() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile)
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))
        val png = pngBase64()
        host.onExport = { host.send(CardEvent.Png(png, 4, 6)) }

        val event = async { vm.events.first() }
        vm.onShareClicked()

        val share = assertIs<ProfileCardEvent.ShareImage>(event.await())
        assertEquals("/cache/share_outbound/share_1.png", share.path)
        assertEquals("frodo.dotyou.cloud-card.png", share.fileName)
        assertContentEquals(Base64.decode(png), source.written.single())
        vm.uiState.first { !it.isExporting }
    }

    @Test
    fun aNewPostGetsTheCardPictureAndLink() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile)
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))
        val png = pngBase64()
        host.onExport = { host.send(CardEvent.Png(png, 4, 6)) }

        vm.onShareInApp(ShareDestination.Feed)
        vm.uiState.first { !it.isExporting }

        val opened = source.openedInApp.single()
        assertEquals(ShareDestination.Feed, opened.destination)
        assertEquals("frodo.dotyou.cloud-card.png", opened.fileName)
        assertEquals("https://frodo.dotyou.cloud/card", opened.text)
        assertContentEquals(Base64.decode(png), opened.png)
    }

    @Test
    fun leavingTheCardBeforeTheExportEndsOpensNoComposer() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile)
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))

        vm.onShareInApp(ShareDestination.Feed)
        assertTrue(vm.uiState.value.isExporting)
        vm.onCardLeft()
        advanceUntilIdle()

        assertTrue(source.openedInApp.isEmpty())
        assertFalse(vm.uiState.value.isExporting)
    }

    @Test
    fun aPostFeedCantTakeIsReported() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile).apply { opensInApp = false }
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))
        host.onExport = { host.send(CardEvent.Png(pngBase64(), 4, 6)) }

        val event = async { vm.events.first() }
        vm.onShareInApp(ShareDestination.Feed)

        assertEquals(ProfileCardEvent.ShareFailed, event.await())
        assertEquals(ShareDestination.Feed, source.openedInApp.single().destination)
    }

    @Test
    fun anUndecodableExportIsNeverShared() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile)
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))
        host.onExport = { host.send(CardEvent.Png("not base64 !!", 1080, 2338)) }

        val event = async { vm.events.first() }
        vm.onShareClicked()

        assertEquals(ProfileCardEvent.ShareFailed, event.await())
        assertTrue(source.written.isEmpty())
    }

    @Test
    fun anExportThatNeverAnswersFailsAfterTheTimeout() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))
        val events = mutableListOf<ProfileCardEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        vm.onShareClicked()
        assertTrue(vm.uiState.value.isExporting)
        vm.onShareClicked()
        advanceTimeBy(31.seconds)

        assertEquals(listOf<ProfileCardEvent>(ProfileCardEvent.ShareFailed), events)
        assertFalse(vm.uiState.value.isExporting)
    }

    @Test
    fun shareWaitsForTheCardToBeReady() = runTest(dispatcher) {
        val host = FakeHost()
        var exports = 0
        host.onExport = { exports++ }
        val vm = viewModel(host, FakeSource(profile))

        vm.onShareClicked()

        assertEquals(0, exports)
        assertFalse(vm.uiState.value.canShare)
    }

    private class FakeCardSending(private val scope: CoroutineScope) : CardSending {
        val started = CompletableDeferred<Unit>()
        val outcome = CompletableDeferred<CardSendOutcome>()
        override fun recipients(circleId: String?, self: String) = flowOf<CardRecipients?>(CardRecipients.Listed(emptyList()))
        var card: ProfileCardDescriptor? = null
        override fun send(recipients: List<RecipientModel>, png: ByteArray, card: ProfileCardDescriptor, report: (CardSendOutcome) -> Unit) {
            this.card = card
            scope.launch { started.complete(Unit); report(outcome.await()) }
        }
    }

    // The export decodes on Default, which virtual time would skip past.
    private suspend fun <T> inRealTime(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(5_000) { block() } }

    private fun sendingViewModel(host: FakeHost, sender: CardSending, store: ViewModelStore, source: ProfileCardSource = FakeSource(profile)) = ViewModelProvider.create(
        store,
        viewModelFactory { initializer { ProfileCardViewModel(source, cardSender = sender) { host }.also { it.startHost() } } },
    )[ProfileCardViewModel::class].also { host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12)) }

    @Test
    fun aSendThatEndsAfterTheCardIsLeftIsReportedByTheApp() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val vm = sendingViewModel(host, sender, ViewModelStore())
        vm.onCardShown()
        val outlived = async { OutlivedCardSends.outcomes.first() }

        vm.onSendInChat(emptyList())
        inRealTime { sender.started.await() }
        vm.onCardLeft()
        sender.outcome.complete(CardSendOutcome(sent = 2, failed = 1))

        assertEquals(CardSendEvent.Sent(chats = 2, failed = 1), inRealTime { outlived.await() })
    }

    @Test
    fun aCircleCardNeverEditedIsStoredBeforeItIsSentAndItsMessageNamesIt() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val store = FakeCardStore(keepWrites = true)
        val vm = sendingViewModel(host, sender, ViewModelStore(), FakeSource(profile, cardRepository = CardRepository(store)))
        vm.onSentCardOpened(FRIENDS_CIRCLE_ID)
        assertTrue(vm.uiState.value.isUnsavedCard)

        vm.onSendInChat(emptyList())
        inRealTime { sender.started.await() }

        val stored = store.attributes.single()
        assertEquals(listOf(FRIENDS_CIRCLE_ID), stored.acl.circleIdList)
        assertEquals(ProfileCardDescriptor(circleId = FRIENDS_CIRCLE_ID, cardId = stored.id.toString()), sender.card)
    }

    @Test
    fun aCircleCardThatCannotBeStoredIsNotSent() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val store = FakeCardStore().apply { failWith = IllegalStateException("offline") }
        val vm = sendingViewModel(host, sender, ViewModelStore(), FakeSource(profile, cardRepository = CardRepository(store)))
        vm.onCardShown()
        vm.onSentCardOpened(FRIENDS_CIRCLE_ID)
        val shown = async { vm.sendEvents.first() }

        vm.onSendInChat(emptyList())

        assertEquals(CardSendEvent.Failed, inRealTime { shown.await() })
        assertFalse(sender.started.isCompleted)
    }

    @Test
    fun aReadStartedBeforeACircleCardWasStoredForSendingDoesNotLoseIt() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val store = FakeCardStore(keepWrites = true)
        val source = FakeSource(profile, cardRepository = CardRepository(store))
        val vm = sendingViewModel(host, sender, ViewModelStore(), source)
        vm.onSentCardOpened(FRIENDS_CIRCLE_ID)
        val slowRead = CompletableDeferred<Unit>()
        source.liveCards = { store.attributes.also { slowRead.await() } }
        vm.onPhotoChanged()

        vm.onSendInChat(emptyList())
        inRealTime { sender.started.await() }
        slowRead.complete(Unit)

        assertEquals(store.attributes.single().id, vm.uiState.value.cards.single { it.audience.isSameAs(CardAudience.Circle(FRIENDS_CIRCLE_ID, "")) }.id)
    }

    @Test
    fun aCircleThatBorrowsThePublicCardIsSentAsItRightAfterThePublicCardsFieldsChanged() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val store = FakeCardStore(keepWrites = true)
        val source = FakeSource(profile, cardRepository = CardRepository(store)).apply { circleList = listOf(CardCircle("office", "Office")) }
        val vm = sendingViewModel(host, sender, ViewModelStore(), source)
        vm.onSectionShown("moments", false)
        vm.onSentCardOpened("office")

        vm.onSendInChat(emptyList())
        inRealTime { sender.started.await() }

        assertEquals("office", sender.card?.circleId)
        assertEquals(vm.uiState.value.cards.publicCard()?.id.toString(), sender.card?.cardId)
    }

    @Test
    fun aCircleCardWhoseEditCouldNotBeStoredIsNotSentAsThePublicCard() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val store = FakeCardStore().apply { gate = CompletableDeferred() }
        val source = FakeSource(profile, cardRepository = CardRepository(store)).apply { circleList = listOf(CardCircle("office", "Office")) }
        val vm = sendingViewModel(host, sender, ViewModelStore(), source)
        vm.onCardShown()
        vm.onSentCardOpened("office")
        vm.onSectionShown("moments", false)
        store.failWith = IllegalStateException("offline")
        val shown = async { vm.sendEvents.first() }

        vm.onSendInChat(emptyList())
        store.gate?.complete(Unit)

        assertEquals(CardSendEvent.Failed, inRealTime { shown.await() })
        assertFalse(sender.started.isCompleted)
    }

    @Test
    fun aPublicCardNeverSavedIsSentAsNeverStored() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val vm = sendingViewModel(host, sender, ViewModelStore())

        vm.onSendInChat(emptyList())
        inRealTime { sender.started.await() }

        assertEquals(ProfileCardDescriptor(cardId = Uuid.NIL.toString()), sender.card)
    }

    @Test
    fun aSendThatEndsWithTheCardOpenIsReportedOnTheCardAndClosesThePicker() = runTest(dispatcher) {
        val host = FakeHost().apply { onExport = { send(CardEvent.Png(pngBase64(), 4, 6)) } }
        val sender = FakeCardSending(backgroundScope)
        val vm = sendingViewModel(host, sender, ViewModelStore())
        vm.onCardShown()
        val shown = async { vm.sendEvents.first() }
        vm.onSendInChatClicked()

        vm.onSendInChat(emptyList())
        inRealTime { sender.started.await() }
        sender.outcome.complete(CardSendOutcome(sent = 1, failed = 0))

        assertEquals(CardSendEvent.Sent(chats = 1, failed = 0), inRealTime { shown.await() })
        assertFalse(vm.uiState.value.isSendPickerOpen)
    }

    @Test
    fun aSendWhosePictureFailsAfterTheCardIsLeftIsReportedByTheApp() = runTest(dispatcher) {
        val host = FakeHost()
        val sender = FakeCardSending(backgroundScope)
        val vm = sendingViewModel(host, sender, ViewModelStore())
        vm.onCardShown()
        host.onExport = { vm.onCardLeft(); host.send(CardEvent.Error("render failed")) }
        val outlived = async { OutlivedCardSends.outcomes.first() }

        vm.onSendInChat(emptyList())

        assertEquals(CardSendEvent.Failed, inRealTime { outlived.await() })
        assertFalse(sender.started.isCompleted)
    }

    @Test
    fun aSendWhoseCardIsLeftBeforeItsPictureIsReadyIsReportedAsNotSent() = runTest(dispatcher) {
        val sender = FakeCardSending(backgroundScope)
        val store = ViewModelStore()
        val vm = sendingViewModel(FakeHost(), sender, store)
        vm.onCardShown()
        val outlived = async { OutlivedCardSends.outcomes.first() }

        vm.onSendInChat(emptyList())
        store.clear()

        assertEquals(CardSendEvent.Failed, inRealTime { outlived.await() })
        assertFalse(sender.started.isCompleted)
    }

    @Test
    fun aCardErrorWithNoSendUnderWayKeepsTheChatPickerOpen() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))
        vm.onSendInChatClicked()

        host.send(CardEvent.Error("render failed"))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isSendPickerOpen)
    }

    @Test
    fun aCardErrorBecomesASnackbarEventAndMarksTheUnreadyCardFailed() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        val events = mutableListOf<ProfileCardEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        host.send(CardEvent.Error("blocked navigation to https://elsewhere.example"))

        assertEquals(listOf<ProfileCardEvent>(ProfileCardEvent.CardFailed), events)
        assertTrue(vm.uiState.value.cardFailed)

        host.send(CardEvent.Ready(layout = CardDesign.POSTER, ms = 12))
        assertTrue(vm.uiState.value.isCardReady)
        assertFalse(vm.uiState.value.cardFailed)
    }

    @Test
    fun anUnsupportedServerShowsItsOwnMessageWithoutASnackbar() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        val events = mutableListOf<ProfileCardEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        host.send(CardEvent.Error("no loaded event", unsupported = true))

        assertTrue(vm.uiState.value.cardUnsupported)
        assertFalse(vm.uiState.value.isCardReady)
        assertTrue(events.isEmpty(), "$events")
    }

    @Test
    fun onlyWebLinksAreOpened() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        val events = mutableListOf<ProfileCardEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        host.send(CardEvent.Link("javascript:alert(1)"))
        host.send(CardEvent.Link("https://twitter.com/frodo"))

        assertEquals(listOf<ProfileCardEvent>(ProfileCardEvent.OpenLink("https://twitter.com/frodo")), events)
    }

    @Test
    fun clearingTheOwningStoreDisposesTheHost() = runTest(dispatcher) {
        val host = FakeHost()
        val store = ViewModelStore()
        ViewModelProvider.create(
            store,
            viewModelFactory { initializer { viewModel(host, FakeSource(profile)) } },
        )[ProfileCardViewModel::class]

        assertFalse(host.disposed)
        store.clear()
        assertTrue(host.disposed)
    }

    @Test
    fun postsRenderWithSmallThumbnailsEncodedOnce() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile, posts = { listOf(cardPost("pictured", imageKey = "post_img"), cardPost("plain")) })
        val vm = viewModel(host, source)

        val posts = host.rendered.last().data.posts
        assertEquals(listOf("pictured", "plain"), posts.map { it.id })
        assertEquals(CardImage("data:image/jpeg;base64,post_img"), posts[0].image)
        assertNull(posts[1].image)

        vm.onDesignSelected(CardDesign.DOSSIER)
        assertEquals(1, source.postLoads)
        assertEquals(1, source.imageRequests.count { it == "post_img" })
        assertEquals(CARD_POST_IMAGE_MAX_EDGE, source.imageEdges["post_img"])
        assertEquals(CARD_IMAGE_MAX_EDGE, source.imageEdges["pub_photo"])
    }

    @Test
    fun switchingTheFeedSectionOffSendsNoPostsAndOnBringsThemBack() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile, posts = { listOf(cardPost("p1")) }))
        assertEquals(listOf("p1"), host.rendered.last().data.posts.map { it.id })

        vm.onSectionShown(CARD_SECTION_POSTS, false)
        assertEquals(emptyList(), host.rendered.last().data.posts)
        assertEquals(listOf(CARD_SECTION_POSTS), vm.uiState.value.selectedCard!!.overrides.fields?.hiddenSections)

        vm.onSectionShown(CARD_SECTION_POSTS, true)
        assertEquals(listOf("p1"), host.rendered.last().data.posts.map { it.id })
        assertNull(vm.uiState.value.selectedCard!!.overrides.fields)
    }

    @Test
    fun thePreWarmPostsServeTheFirstShowingAndALaterOneRefetches() = runTest(dispatcher) {
        val source = FakeSource(profile, posts = { listOf(cardPost("p1")) })
        val vm = viewModel(FakeHost(), source)
        assertEquals(1, source.postLoads)

        vm.onScreenShown()
        assertEquals(1, source.postLoads)

        vm.onScreenShown()
        assertEquals(2, source.postLoads)
    }

    @Test
    fun aFailedPostLoadStillRendersTheCardAndRetriesOnTheNextLoad() = runTest(dispatcher) {
        val host = FakeHost()
        var fail = true
        val source = FakeSource(profile, posts = {
            if (fail) error("channel drives unavailable")
            listOf(cardPost("p1"))
        })
        val vm = viewModel(host, source)
        assertEquals(emptyList(), host.rendered.last().data.posts)
        assertEquals("Frodo", host.rendered.last().data.firstName)

        fail = false
        vm.onRetry()

        assertEquals(2, source.postLoads)
        assertEquals(listOf("p1"), host.rendered.last().data.posts.map { it.id })
    }

    @Test
    fun aRetryOrAReopeningLoadsAPageThatFailedToLoadAgain() = runTest(dispatcher) {
        for (again in listOf(ProfileCardViewModel::onRetry, ProfileCardViewModel::onScreenShown)) {
            val host = FakeHost().apply { isLoaded.value = false }
            val vm = viewModel(host, FakeSource(profile))
            host.send(CardEvent.Error("net::ERR_INTERNET_DISCONNECTED"))
            assertTrue(vm.uiState.value.cardFailed)

            again(vm)

            assertEquals(1, host.reloads, again.name)
            assertFalse(vm.uiState.value.cardFailed, again.name)
        }
    }

    @Test
    fun aRetryFetchesThePictureThatFailedToLoadAgain() = runTest(dispatcher) {
        var offline = true
        val source = object : ProfileCardSource by FakeSource(profile) {
            override suspend fun imageSrc(image: HomebaseImageData, maxEdge: Int): String? = if (offline) error("offline") else "data:photo"
        }
        val host = FakeHost()
        val vm = viewModel(host, source)
        assertNull(host.rendered.last().data.photo)

        offline = false
        vm.onRetry()

        assertEquals("data:photo", host.rendered.last().data.photo?.src)
    }

    @Test
    fun aRetryOnALoadedPageRendersTheCardAgainWithoutReloading() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile))
        host.send(CardEvent.Error("render failed"))
        assertTrue(vm.uiState.value.cardFailed)

        vm.onRetry()

        assertEquals(0, host.reloads)
        assertEquals(2, host.rendered.size)
        assertFalse(vm.uiState.value.cardFailed)
    }

    @Test
    fun decodeCardPngAcceptsOnlyAPng() {
        val png = pngBase64()
        assertContentEquals(Base64.decode(png), assertNotNull(decodeCardPng(png)))
        assertNull(decodeCardPng(""))
        assertNull(decodeCardPng("%%%"))
        assertNull(decodeCardPng(Base64.encode("GIF89a not a png at all".encodeToByteArray())))
    }

    private fun cardAttribute(card: ProfileCard, visibility: ProfileVisibility, circleId: String? = null) =
        profileCardAttribute(card.toData(), visibility, circleId?.let { listOf(it) }, card.priority)

    internal val publicCardAttribute = cardAttribute(
        ProfileCard(Uuid.NIL, Uuid.NIL, CardAudience.Public, CardDesign.BOARD),
        ProfileVisibility.ANONYMOUS,
    )

    internal fun circleCardAttribute(id: String, label: String, design: String, priority: Int, overrides: CardOverrides = CardOverrides.EMPTY) =
        cardAttribute(
            ProfileCard(Uuid.NIL, Uuid.NIL, CardAudience.Circle(id, label), design, overrides, priority),
            ProfileVisibility.CONNECTED,
            id,
        )

    @Test
    fun aSinglePublicCardShowsPublicAndIsNotSwitchable() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile + publicCardAttribute).apply { circleList = emptyList() })

        val state = vm.uiState.value
        assertEquals(CardAudience.Public, state.selectedAudience)
        assertEquals(1, state.cards.size)
        assertEquals("public", host.rendered.last().audience?.kind)
    }

    @Test
    fun noStoredCardStillShowsPublic() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile).apply { circleList = emptyList() })

        assertEquals(listOf<CardAudience>(CardAudience.Public), vm.uiState.value.cards.map { it.audience })
    }

    @Test
    fun tilesAreStillsOfEachRealCardAndTheHostGoesBackToTheViewedCard() = runTest(dispatcher) {
        val host = FakeHost()
        host.onRender = { host.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        host.onPaintRequest = { host.send(CardEvent.Painted) }
        val vm = viewModel(
            host,
            FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0, CardOverrides.EMPTY)),
        )
        val before = host.rendered.size

        vm.captureEditorTiles()

        val labels = host.rendered.drop(before).map { it.audience?.kind ?: "none" }
        assertEquals(listOf("public", "circle", "circle", "public"), labels)
        assertEquals(setOf("public", FAMILY_CIRCLE_ID.lowercase(), FRIENDS_CIRCLE_ID.lowercase()), vm.introTiles.value.keys)
        assertEquals(CardDesign.DOSSIER, host.rendered.drop(before)[2].design)

        val rendersAfterFirstPass = host.rendered.size
        vm.captureEditorTiles()
        assertEquals(rendersAfterFirstPass, host.rendered.size)
    }

    @Test
    fun aStoredTileShowsAtOnceAndIsRecapturedOnlyWhenItsPayloadChanges() = runTest(dispatcher) {
        val source = FakeSource(profile).apply { circleList = emptyList() }
        val first = FakeHost()
        first.onRender = { first.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        first.onPaintRequest = { first.send(CardEvent.Painted) }
        viewModel(first, source).captureEditorTiles()
        advanceUntilIdle()
        assertEquals(1, first.snapshots)

        val second = FakeHost()
        second.onRender = { second.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        second.onPaintRequest = { second.send(CardEvent.Painted) }
        val vm = viewModel(second, source)
        assertEquals(setOf("public"), vm.introTiles.value.keys)
        vm.captureEditorTiles()
        assertEquals(0, second.snapshots)

        source.attributes = profile.map { if (it.type == ProfileAttributeTypes.NAME) name(it.visibility, "Bilbo") else it }
        viewModel(second, source).captureEditorTiles()
        assertEquals(1, second.snapshots)
    }

    @Test
    fun noSnapshotLeavesTheTilesAsPlaceholders() = runTest(dispatcher) {
        val fake = FakeHost()
        fake.onRender = { fake.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        fake.onPaintRequest = { fake.send(CardEvent.Painted) }
        val host = object : CardHost by fake {
            override suspend fun snapshot(): ImageBitmap? = null
        }
        val vm = viewModel(host, FakeSource(profile))

        vm.captureEditorTiles()

        assertTrue(vm.introTiles.value.isEmpty())
    }

    @Test
    fun noSnapshotTakesTheTileFromThePagesExport() = runTest(dispatcher) {
        val fake = FakeHost()
        fake.onRender = { fake.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        fake.onPaintRequest = { fake.send(CardEvent.Painted) }
        fake.onExport = { fake.send(CardEvent.Png(base64 = ONE_PIXEL_PNG, width = 1, height = 1)) }
        val host = object : CardHost by fake {
            override suspend fun snapshot(): ImageBitmap? = null
        }
        val vm = viewModel(host, FakeSource(profile))

        vm.captureEditorTiles()

        assertEquals(1, vm.introTiles.value["public"]?.width)
    }

    @Test
    fun aServerWithoutTheCardTypeMakesTheCircleCardsReadOnlyOnceTheTemplateWriteIsRefused() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute)).apply {
            failWith = ClientException(status = 400, message = unknownCardType, correlationId = null, problem = ProblemDetails(status = 400, title = unknownCardType))
        }
        val (vm, _, _) = circleVm(store)

        vm.onCardOpened(friends)
        advanceUntilIdle()
        assertTrue(store.writes.isEmpty())
        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.circleCardsSupported)
        assertTrue(vm.uiState.value.isCircleReadOnly)
        assertFalse(vm.uiState.value.canSaveDesign)
        assertEquals(1, store.saveCalls)
    }

    @Test
    fun openingAnUnsavedFixedCircleCardWritesNothingAndRendersItsTemplate() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val (vm, _, host) = circleVm(store)
        vm.onCardOpened(friends)
        advanceUntilIdle()

        assertTrue(store.writes.isEmpty())
        assertEquals(Uuid.NIL, vm.uiState.value.selectedCard?.id)
        assertEquals(NEW_CARD_TEMPLATE.design, vm.uiState.value.design)
        assertEquals(NEW_CARD_TEMPLATE.design, host.rendered.last().design)
    }

    @Test
    fun theSheetComesBackOpenOnlyOnceAfterLeavingForTheEditor() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile))
        assertFalse(vm.takeSheetOpenOnReturn())

        vm.onLeftForEditor()

        assertTrue(vm.takeSheetOpenOnReturn())
        assertFalse(vm.takeSheetOpenOnReturn())
    }

    @Test
    fun theEditorCapturesTilesEvenThoughTheViewerIsStillOpen() = runTest(dispatcher) {
        val host = FakeHost()
        host.onRender = { host.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        host.onPaintRequest = { host.send(CardEvent.Painted) }
        val vm = viewModel(host, FakeSource(profile))
        vm.onCardOpened(CardAudience.Public)

        vm.captureEditorTiles()

        assertTrue("public" in vm.introTiles.value.keys)
    }

    @Test
    fun switchingCardChangesAudienceDesignAndOverrides() = runTest(dispatcher) {
        val host = FakeHost()
        val friends = CardAudience.Circle(FRIENDS_CIRCLE_ID, "Friends")
        val overrides = CardOverrides(palette = CardPalette(accent = "#ff0000"))
        val vm = viewModel(
            host,
            FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0, overrides)),
        )
        assertEquals(3, vm.uiState.value.cards.size)
        assertEquals(CardDesign.BOARD, vm.uiState.value.design)
        assertTrue(vm.uiState.value.overrides.isEmpty())

        vm.onCardOpened(friends)

        assertEquals(friends, vm.uiState.value.selectedAudience)
        assertEquals(CardDesign.DOSSIER, vm.uiState.value.design)
        assertEquals(overrides, vm.uiState.value.overrides)
        assertEquals(CardDesign.BOARD, vm.uiState.value.savedDesign)
        val payload = host.rendered.last()
        assertEquals(CardDesign.DOSSIER, payload.design)
        assertEquals("circle", payload.audience?.kind)
        assertEquals(overrides, payload.overrides)
        assertTrue(payload.toJson().contains(""""overrides":{"palette":{"accent":"#ff0000"}}"""))
        assertTrue(payload.toJson().contains(""""audience":{"kind":"circle"}"""))

        vm.onCardOpened(CardAudience.Public)

        assertEquals(CardDesign.BOARD, vm.uiState.value.design)
        assertTrue(vm.uiState.value.overrides.isEmpty())
        assertEquals("public", host.rendered.last().audience?.kind)
        assertNull(host.rendered.last().overrides)
    }

    private class StoredCardsOverWire(private val stored: List<ProfileAttribute>, private val wire: ProfileRepositoryCardStore) : CardAttributeStore {
        override suspend fun load() = stored
        override suspend fun save(data: JsonObject, visibility: ProfileVisibility, id: Uuid?, versionTag: Uuid?, options: ProfileWriteOptions) =
            wire.save(data, visibility, id, versionTag, options)
        override suspend fun delete(id: Uuid, versionTag: Uuid) = wire.delete(id, versionTag)
    }

    @Test
    fun switchingDesignDropsOverridesTheTargetDoesNotExposeInThePayloadAndOnThePut() = runTest(dispatcher) {
        val stored = cardAttribute(
            ProfileCard(
                Uuid.NIL, Uuid.NIL, CardAudience.Public, CardDesign.DOSSIER,
                CardOverrides(
                    palette = CardPalette(accent = "#ABCDEF"),
                    type = CardTypeface(display = "caveat"),
                    portraits = listOf(CardPortrait(shape = "circle")),
                    socials = "bar",
                ),
            ),
            ProfileVisibility.ANONYMOUS,
        )
        val wire = CardWireHarness()
        val repository = CardRepository(StoredCardsOverWire(listOf(stored), ProfileRepositoryCardStore(wire.profileRepository())))
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile + stored, cardRepository = repository))
        assertEquals(CardDesign.DOSSIER, vm.uiState.value.design)
        assertEquals("#ABCDEF", host.rendered.last().overrides?.palette?.accent)

        vm.onDesignSelected(CardDesign.POSTER)

        val surviving = Json.parseToJsonElement("""{"type":{"display":"caveat"},"socials":"bar"}""")
        assertEquals(CardDesign.POSTER, host.rendered.last().design)
        val rendered = Json.parseToJsonElement(host.rendered.last().toJson()).jsonObject
        assertEquals(surviving, rendered["overrides"])

        val event = async { vm.events.first() }
        vm.onSaveDesign()
        event.await()
        wire.awaitPuts(1)

        val data = wire.putBodies.single().jsonObject["data"]!!.jsonObject
        assertEquals(JsonPrimitive("poster"), data["design"])
        assertEquals(surviving, data["overrides"])

        vm.onDesignSelected(CardDesign.DOSSIER)
        val back = Json.parseToJsonElement(host.rendered.last().toJson()).jsonObject
        assertEquals(CardDesign.DOSSIER, host.rendered.last().design)
        assertEquals(surviving, back["overrides"])
        assertNull(vm.uiState.value.overrides.palette)
        assertNull(vm.uiState.value.overrides.portraits)
    }

    @Test
    fun anUnswitchedCardSendsItsStoredOverridesUnchangedAndAPreviewSwitchPrunesThem() = runTest(dispatcher) {
        val stored = cardAttribute(
            ProfileCard(
                Uuid.NIL, Uuid.NIL, CardAudience.Public, CardDesign.BOARD,
                CardOverrides(
                    palette = CardPalette(ground = "#101010"),
                    portraits = listOf(CardPortrait(shape = "circle", tilt = 2.5)),
                ),
            ),
            ProfileVisibility.ANONYMOUS,
        )
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile + stored))
        val expected = Json.parseToJsonElement("""{"palette":{"ground":"#101010"},"portraits":[{"shape":"circle","tilt":2.5}]}""")
        assertEquals(CardDesign.BOARD, host.rendered.last().design)
        assertEquals(expected, Json.parseToJsonElement(host.rendered.last().toJson()).jsonObject["overrides"])

        vm.onDesignSelected(CardDesign.POSTER)

        assertEquals(CardDesign.POSTER, host.rendered.last().design)
        assertNull(Json.parseToJsonElement(host.rendered.last().toJson()).jsonObject["overrides"])
    }

    @Test
    fun selectingAnUnknownAudienceIsIgnored() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile + publicCardAttribute))
        val renders = host.rendered.size

        vm.onCardOpened(CardAudience.Circle("nope", "Nope"))

        assertEquals(CardAudience.Public, vm.uiState.value.selectedAudience)
        assertEquals(renders, host.rendered.size)
    }

    private val friends = CardAudience.Circle(FRIENDS_CIRCLE_ID, "Friends")

    @Test
    fun aCircleCardWithAnUnknownDesignShowsThePublicDesignUntilItsNextSave() = runTest(dispatcher) {
        val vm = viewModel(
            FakeHost(),
            FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", "hologram", 0) + circleCardAttribute(FAMILY_CIRCLE_ID, "Family", CardDesign.POSTER, 1)),
        )

        assertEquals(listOf<CardAudience>(CardAudience.Public, CardAudience.Circle(FAMILY_CIRCLE_ID, "Family"), friends), vm.uiState.value.cards.map { it.audience })
        assertEquals(CardDesign.BOARD, vm.uiState.value.cards.last().design)
    }

    @Test
    fun aReloadKeepsTheSelectedCircleCardWhileItStillExists() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0))
        val vm = viewModel(host, source)
        vm.onCardOpened(friends)

        vm.onScreenShown()
        advanceUntilIdle()

        assertEquals(friends, vm.uiState.value.selectedAudience)
        assertEquals(CardDesign.DOSSIER, vm.uiState.value.design)
        assertEquals("circle", host.rendered.last().audience?.kind)
    }

    @Test
    fun aBannerLayoutOnACircleCardStartsOnThePhotoOrNoBannerNeverTheCoverItCantShow() = runTest(dispatcher) {
        for ((attributes, expected) in listOf(profile to CardHeaders.PHOTO, profile.take(2) to CardHeaders.NONE)) {
            val vm = viewModel(FakeHost(), FakeSource(attributes + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.LINKS, 0)))
            vm.onCardOpened(friends)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.coverAvailable)

            vm.onDesignSelected(CardDesign.COVER)
            advanceUntilIdle()

            assertEquals(expected, vm.uiState.value.overrides.header?.source, expected)
            assertEquals(expected, vm.uiState.value.bannerSource)
        }
    }

    @Test
    fun theBannerDefaultDoesNotFollowTheCircleCardBackToAHeaderLayout() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.LINKS, 0)))
        vm.onCardOpened(friends)
        advanceUntilIdle()

        vm.onDesignSelected(CardDesign.COVER)
        advanceUntilIdle()
        vm.onDesignSelected(CardDesign.LINKS)
        advanceUntilIdle()

        assertNull(vm.uiState.value.overrides.header)
    }

    @Test
    fun aSavedBannerDefaultDoesNotFollowTheCardBackToAHeaderLayout() = runTest(dispatcher) {
        val vm = viewModel(FakeHost(), FakeSource(profile + publicCardAttribute))
        advanceUntilIdle()
        assertFalse(vm.uiState.value.coverAvailable)
        vm.onDesignSelected(CardDesign.COVER)
        vm.onSaveDesign()
        advanceUntilIdle()
        assertEquals(CardHeader(CardHeaders.BANNER, CardHeaders.PHOTO), vm.uiState.value.savedOverrides.header)

        vm.onDesignSelected(CardDesign.LINKS)
        advanceUntilIdle()

        assertNull(vm.uiState.value.overrides.header)
    }

    @Test
    fun aFirstBannerTakesTheCoverInOneUndoStep() = runTest(dispatcher) {
        val cover = HomebaseImageData(driveId = Uuid.random(), fileId = Uuid.random(), payloadKey = "hdr", keyHeader = KeyHeader.empty())
        val vm = viewModel(FakeHost(), FakeSource(profile, defaults = { CardSiteDefaults(header = cover) }))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.coverAvailable)
        val before = vm.uiState.value.overrides

        vm.onOptionSelected(CardOption.HEADER_LAYOUT, CardHeaders.BANNER)
        assertEquals(CardHeader(CardHeaders.BANNER, CardHeaders.COVER), vm.uiState.value.overrides.header)

        vm.onUndo()
        assertEquals(before, vm.uiState.value.overrides)
    }

    @Test
    fun noBannerIsStoredAsNoneAndUndoTakesItBack() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()
        advanceUntilIdle()
        vm.onOptionSelected(CardOption.HEADER_LAYOUT, CardHeaders.BANNER)
        val before = vm.uiState.value.overrides

        vm.onOptionSelected(CardOption.HEADER_SOURCE, CardHeaders.NONE)
        val none = vm.uiState.value.overrides
        assertEquals(CardHeader(CardHeaders.BANNER, CardHeaders.NONE), none.header)
        assertEquals(none.header, CardOverrides.fromJson(none.toJson()).header)

        vm.onUndo()
        assertEquals(before, vm.uiState.value.overrides)
    }

    @Test
    fun aReloadAfterTheSelectedCircleCardVanishedFallsBackToPublic() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0))
        val vm = viewModel(host, source)
        vm.onCardOpened(friends)
        assertEquals("circle", host.rendered.last().audience?.kind)

        source.circleList = listOf(family)
        vm.onScreenShown()
        advanceUntilIdle()

        assertEquals(CardAudience.Public, vm.uiState.value.selectedAudience)
        assertEquals(CardDesign.BOARD, vm.uiState.value.design)
        assertEquals(CardDesign.BOARD, host.rendered.last().design)
        assertEquals("public", host.rendered.last().audience?.kind)
    }

    private val climbing = CardCircle("9e22b42952f74d2580e11250b651d343", "Climbing", deletable = true, memberCount = 2)

    @Test
    fun deletingTheSelectedCircleCardCallsTheServiceDropsTheCardAndSelectsPublic() = runTest(dispatcher) {
        val source = FakeSource(profile + publicCardAttribute).apply { circleList = listOf(friendsCircle, climbing) }
        val vm = viewModel(FakeHost(), source)
        val audience = CardAudience.Circle(climbing.id, climbing.name)
        vm.onCardOpened(audience)
        assertEquals(climbing, vm.uiState.value.deletableCircle)

        vm.onDeleteCircleConfirmed()
        advanceUntilIdle()

        assertEquals(listOf(climbing.id to true), source.deletedCircles)
        assertTrue(vm.uiState.value.cards.none { it.audience == audience })
        assertEquals(CardAudience.Public, vm.uiState.value.selectedAudience)
        assertFalse(vm.uiState.value.isDeletingCircle)
    }

    @Test
    fun aFailedCircleDeleteKeepsTheCardAndEmitsTheFailureEvent() = runTest(dispatcher) {
        val source = FakeSource(profile + publicCardAttribute).apply {
            circleList = listOf(friendsCircle, climbing)
            deleteFails = true
        }
        val vm = viewModel(FakeHost(), source)
        val audience = CardAudience.Circle(climbing.id, climbing.name)
        vm.onCardOpened(audience)
        val events = mutableListOf<ProfileCardEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        vm.onDeleteCircleConfirmed()
        advanceUntilIdle()

        assertTrue(ProfileCardEvent.CircleDeleteFailed in events)
        assertEquals(audience, vm.uiState.value.selectedAudience)
        assertTrue(vm.uiState.value.cards.any { it.audience == audience })
        assertFalse(vm.uiState.value.isDeletingCircle)
    }

    @Test
    fun builtInAndPublicCardsAreNotDeletable() = runTest(dispatcher) {
        val source = FakeSource(profile + publicCardAttribute).apply { circleList = listOf(friendsCircle, climbing) }
        val vm = viewModel(FakeHost(), source)
        assertNull(vm.uiState.value.deletableCircle)
        vm.onDeleteCircleConfirmed()

        vm.onCardOpened(friends)
        assertNull(vm.uiState.value.deletableCircle)
        vm.onDeleteCircleConfirmed()
        advanceUntilIdle()

        assertTrue(source.deletedCircles.isEmpty())
        assertTrue(contactsCircles(listOf(circleDef("Friends", CONTACTS_APP_ID))) { true }.none { it.deletable })
    }

    @Test
    fun exportingWithACircleCardSelectedSharesThePublicRenderAndRestoresTheSelection() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0))
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        vm.onCardOpened(friends)
        host.send(CardEvent.Ready(layout = CardDesign.DOSSIER, ms = 1))
        assertEquals("circle", host.rendered.last().audience?.kind)

        val atExport = mutableListOf<CardPayload>()
        host.onRender = { host.send(CardEvent.Ready(layout = it.design, ms = 1)) }
        host.onExport = {
            atExport += host.rendered.last()
            host.send(CardEvent.Png(pngBase64(), 4, 6))
        }
        val event = async { vm.events.first() }
        vm.onShareClicked()
        advanceUntilIdle()

        assertIs<ProfileCardEvent.ShareImage>(event.await())
        val exported = atExport.single()
        assertEquals(CardDesign.BOARD, exported.design)
        assertEquals("public", exported.audience?.kind)
        assertEquals("circle", host.rendered.last().audience?.kind)
        assertEquals(CardDesign.DOSSIER, host.rendered.last().design)
        assertEquals(friends, vm.uiState.value.selectedAudience)
    }

    @Test
    fun pickingAnotherCardMidExportNeverRendersItIntoTheSharedImage() = runTest(dispatcher) {
        val host = FakeHost()
        val source = FakeSource(
            profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0) +
                circleCardAttribute(FAMILY_CIRCLE_ID, "Family", CardDesign.COLLAGE, 1),
        )
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        vm.onCardOpened(friends)
        host.send(CardEvent.Ready(layout = CardDesign.DOSSIER, ms = 1))

        val atExport = mutableListOf<CardPayload>()
        host.onExport = {
            atExport += host.rendered.last()
            host.send(CardEvent.Png(pngBase64(), 4, 6))
        }
        val renderedBefore = host.rendered.size
        val event = async { vm.events.first() }
        vm.onShareClicked()
        assertTrue(vm.uiState.value.isExporting)

        vm.onCardOpened(CardAudience.Circle(FAMILY_CIRCLE_ID, "Family"))
        assertEquals(friends, vm.uiState.value.selectedAudience)

        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        advanceUntilIdle()

        assertIs<ProfileCardEvent.ShareImage>(event.await())
        assertEquals("public", atExport.single().audience?.kind)
        val duringExport = host.rendered.drop(renderedBefore)
        assertEquals("public", duringExport.first().audience?.kind)
        assertEquals(listOf("public", "circle"), duringExport.map { it.audience?.kind })
        assertEquals(CardDesign.DOSSIER, duringExport.last().design)
        assertEquals(friends, vm.uiState.value.selectedAudience)
    }

    @Test
    fun aPostsLoadLandingMidExportNeverRendersTheCircleCardIntoTheSharedImage() = runTest(dispatcher) {
        val host = FakeHost()
        val gate = CompletableDeferred<Unit>()
        var loads = 0
        val source = FakeSource(
            profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0),
            posts = {
                if (++loads == 1) gate.await()
                listOf(cardPost("p1"))
            },
        )
        val vm = viewModel(host, source)
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        vm.onCardOpened(friends)
        host.send(CardEvent.Ready(layout = CardDesign.DOSSIER, ms = 1))

        val atExport = mutableListOf<CardPayload>()
        host.onExport = {
            atExport += host.rendered.last()
            host.send(CardEvent.Png(pngBase64(), 4, 6))
        }
        val renderedBefore = host.rendered.size
        val event = async { vm.events.first() }
        vm.onShareClicked()
        assertTrue(vm.uiState.value.isExporting)

        gate.complete(Unit)
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        advanceUntilIdle()

        assertIs<ProfileCardEvent.ShareImage>(event.await())
        assertEquals("public", atExport.single().audience?.kind)
        assertEquals(listOf("public", "circle"), host.rendered.drop(renderedBefore).map { it.audience?.kind })
        assertEquals(listOf("p1"), host.rendered.last().data.posts.map { it.id })
        assertEquals(friends, vm.uiState.value.selectedAudience)
    }

    private val unknownCardType = "Unknown profile attribute type ${ProfileAttributeTypes.PROFILE_CARD}"
    private val family = CardCircle(FAMILY_CIRCLE_ID, "Family")
    private val friendsCircle = CardCircle(FRIENDS_CIRCLE_ID, "Friends")

    private fun circleVm(
        store: FakeCardStore,
        host: FakeHost = FakeHost(),
        configure: FakeSource.() -> Unit = {},
    ): Triple<ProfileCardViewModel, FakeSource, FakeHost> {
        val source = FakeSource(profile, cardRepository = CardRepository(store)).apply {
            liveCards = { store.attributes }
            circleList = listOf(friendsCircle, family)
            configure()
        }
        return Triple(viewModel(host, source), source, host)
    }

    @Test
    fun theCardSetIsPublicPlusOneCardPerContactsCircleInPriorityOrder() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val work = CardCircle(WORK_CIRCLE_ID, "Work")
        val (vm, _, _) = circleVm(store) { circleList = listOf(work, friendsCircle, family) }

        assertEquals(
            listOf<CardAudience>(CardAudience.Public, CardAudience.Circle(FAMILY_CIRCLE_ID, "Family"), friends, CardAudience.Circle(WORK_CIRCLE_ID, "Work")),
            vm.uiState.value.cards.map { it.audience },
        )
        assertEquals(listOf(PUBLIC_CARD_PRIORITY, 10, 20, 30), vm.uiState.value.cards.map { it.priority })
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun anUnsavedCircleCardShowsThePublicDesignAndOverridesAndIsWrittenOnFirstSave() = runTest(dispatcher) {
        val overrides = CardOverrides(socials = "bar")
        val public = cardAttribute(ProfileCard(Uuid.NIL, Uuid.NIL, CardAudience.Public, CardDesign.DOSSIER, overrides), ProfileVisibility.ANONYMOUS)
        val store = FakeCardStore(keepWrites = true, attributes = listOf(public))
        val book = CardCircle("7c1f0a52-3b8e-4d6a-9e21-5a4b8c9d0e11", "Book club")
        val bookCard = CardAudience.Circle(book.id, "Book club")
        val (vm, _, host) = circleVm(store) { circleList = listOf(friendsCircle, family, book) }

        vm.onCardOpened(bookCard)
        assertEquals(CardDesign.DOSSIER, vm.uiState.value.design)
        assertEquals(overrides, vm.uiState.value.overrides)
        assertEquals(CardDesign.DOSSIER, host.rendered.last().design)
        assertTrue(store.writes.isEmpty())

        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()

        val save = store.writes.single()
        assertNull(save.id)
        assertEquals(vm.uiState.value.cards.first { it.audience == bookCard }.priority, save.priority)
        assertEquals(listOf(book.id), save.circleIds)
        assertEquals(ProfileVisibility.CONNECTED, save.visibility)
        assertFalse("label" in save.data)
        assertEquals(JsonPrimitive(CardDesign.POSTER), save.data["design"])
        assertEquals(bookCard, vm.uiState.value.selectedAudience)
    }

    @Test
    fun savingASecondTimeAfterTheFirstUpdatesTheSameAttribute() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val (vm, _, _) = circleVm(store)
        vm.onCardOpened(friends)
        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()
        vm.onDesignSelected(CardDesign.COLLAGE)
        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(2, store.writes.size)
        assertNull(store.writes[0].id)
        assertNotNull(store.writes[1].id)
        assertEquals(1, store.attributes.count { it.acl.circleIdList != null })
    }

    @Test
    fun aCircleCardOnACircleThatIsNotContactsOwnedIsNeitherShownNorDeleted() = runTest(dispatcher) {
        val leftover = circleCardAttribute("c-chat", "Chat", CardDesign.POSTER, 0)
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, leftover))
        val (vm, _, _) = circleVm(store)
        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.cards.none { (it.audience as? CardAudience.Circle)?.id == "c-chat" })
        assertTrue(store.deleted.isEmpty())
        assertTrue(leftover.id in store.attributes.map { it.id })
    }

    @Test
    fun aStoredCircleCardWithAnotherPriorityIsRewrittenWithTheFixedOneOnItsNextSave() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, circleCardAttribute(FAMILY_CIRCLE_ID, "Family", CardDesign.BOARD, 7)))
        val (vm, _, _) = circleVm(store)
        val familyCard = CardAudience.Circle(FAMILY_CIRCLE_ID, "Family")
        assertEquals(10, vm.uiState.value.cards.first { it.audience == familyCard }.priority)
        vm.onCardOpened(familyCard)
        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(10, store.writes.single().priority)
    }

    private fun circleDef(name: String, appId: String?, disabled: Boolean = false, id: String = "id-${name.lowercase()}") = CircleWithMembers(
        RedactedCircleDefinition(
            id = id,
            name = name,
            disabled = disabled,
            appId = appId?.let { Uuid.parse(it) },
        ),
        members = listOf(OdinId("sam.dotyou.cloud")),
    )

    @Test
    fun aCircleMadeInThisAppGetsAStoredNewCardAndOpensOnTheCardNotTheEditor() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val (vm, source, _) = circleVm(store)
        val made = CardCircle("9e22b42952f74d2580e11250b651d343", "Climbing")
        val events = mutableListOf<ProfileCardEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        source.circleList = source.circleList + made
        vm.onCircleCreated(made.id)
        advanceUntilIdle()

        val audience = CardAudience.Circle(made.id, "Climbing")
        val card = vm.uiState.value.cards.single { it.audience == audience }
        assertEquals(audience, vm.uiState.value.selectedAudience)
        assertEquals(NEW_CARD_TEMPLATE.design, card.design)
        assertEquals(NEW_CARD_TEMPLATE.overrides.buttons, card.overrides.buttons)
        assertFalse(card.isDefault, "stored, so /card serves the circle this card and not the public one")
        assertEquals(1, store.writes.size)
    }

    @Test
    fun creatingFromTheSwitcherSelectsTheNewCardWithoutLeavingTheEditor() = runTest(dispatcher) {
        val (vm, source, _) = circleVm(FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute)))
        val made = CardCircle("9e22b42952f74d2580e11250b651d343", "Climbing")
        val events = mutableListOf<ProfileCardEvent>()
        backgroundScope.launch { vm.events.collect { events += it } }

        source.circleList = source.circleList + made
        vm.onCircleCreated(made.id)
        advanceUntilIdle()

        assertEquals(CardAudience.Circle(made.id, "Climbing"), vm.uiState.value.selectedAudience)
    }

    @Test
    fun aNewCircleCardStartsWithOnlyThePhotoAndNameAndLeavesTheOtherCardsAlone() = runTest(dispatcher) {
        val status = ProfileAttribute(
            id = Uuid.random(),
            type = ProfileAttributeTypes.STATUS,
            versionTag = Uuid.random(),
            visibility = ProfileVisibility.ANONYMOUS,
            data = JsonObject(mapOf(ProfileAttributeTypes.KEY_STATUS to JsonPrimitive("Off to the mountains"))),
        )
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val source = FakeSource(profile + status, cardRepository = CardRepository(store)).apply {
            liveCards = { store.attributes }
            circleList = listOf(friendsCircle, family)
        }
        val vm = viewModel(FakeHost(), source)
        val made = CardCircle("9e22b42952f74d2580e11250b651d343", "Climbing")

        source.circleList = source.circleList + made
        vm.onCircleCreated(made.id)
        advanceUntilIdle()

        val state = vm.uiState.value
        val items = state.contentItems
        assertEquals(listOf(ProfileAttributeTypes.NAME), items.filter { it.onCard }.map { it.type }.distinct())
        assertTrue(items.single { it.id == status.id }.let { it.shown && it.hidden })
        assertEquals(listOf(status.id.toString()), state.selectedCard?.overrides?.fields?.hidden)
        assertEquals(1, store.writes.size)
        assertNull(state.cards.first { it.audience.isSameAs(CardAudience.Circle(FAMILY_CIRCLE_ID, "")) }.overrides.fields)
        assertNull(state.cards.first { it.audience == CardAudience.Public }.overrides.fields)
    }

    @Test
    fun aNewCircleCardHidesWhatThePublicCardCantShowButTheCircleCan() = runTest(dispatcher) {
        val status = ProfileAttribute(
            id = Uuid.random(),
            type = ProfileAttributeTypes.STATUS,
            versionTag = Uuid.random(),
            visibility = ProfileVisibility.CONNECTED,
            data = JsonObject(mapOf(ProfileAttributeTypes.KEY_STATUS to JsonPrimitive("Off to the mountains"))),
        )
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val source = FakeSource(profile + status, cardRepository = CardRepository(store)).apply {
            liveCards = { store.attributes }
            circleList = listOf(friendsCircle, family)
        }
        val vm = viewModel(FakeHost(), source)
        val made = CardCircle("9e22b42952f74d2580e11250b651d343", "Climbing")

        source.circleList = source.circleList + made
        vm.onCircleCreated(made.id)
        advanceUntilIdle()

        assertEquals(listOf(status.id.toString()), vm.uiState.value.selectedCard?.overrides?.fields?.hidden)
    }

    @Test
    fun theRealContactsCircleFilterLeavesExactlyPublicFamilyFriendsAndWork() = runTest(dispatcher) {
        val other = "11111111-2222-4333-8444-555555555555"
        val all = listOf(
            circleDef("Friends", CONTACTS_APP_ID, id = FRIENDS_CIRCLE_ID),
            circleDef("Familie", CONTACTS_APP_ID, id = FAMILY_CIRCLE_ID),
            circleDef("Work", CONTACTS_APP_ID, id = WORK_CIRCLE_ID),
            circleDef("Book club", null),
            circleDef("Chat", other),
            circleDef("Email", other),
            circleDef("Vault", other),
            circleDef("Old crowd", CONTACTS_APP_ID, disabled = true),
        )
        val (vm, _, _) = circleVm(FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))) { circleList = contactsCircles(all) { true } }

        assertEquals(
            listOf<CardAudience>(
                CardAudience.Public,
                CardAudience.Circle(FAMILY_CIRCLE_ID, "Familie"),
                CardAudience.Circle(FRIENDS_CIRCLE_ID, "Friends"),
                CardAudience.Circle(WORK_CIRCLE_ID, "Work"),
            ),
            vm.uiState.value.cards.map { it.audience },
        )
        assertEquals(listOf(PUBLIC_CARD_PRIORITY, 10, 20, 30), vm.uiState.value.cards.map { it.priority })
    }

    @Test
    fun theSharePanelOpensOnTheReturnFromACircleCardSave() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.BOARD, 2)))
        val (vm, _, _) = circleVm(store)
        vm.onCardOpened(friends)
        vm.onLeftForEditor()

        assertEquals(ProfileCardEvent.DesignSaved, saveFromTheEditor(vm, CardDesign.POSTER))

        assertTrue(vm.takeSheetOpenOnReturn())
        assertTrue(vm.uiState.value.isSharePanelOpen)
    }

    @Test
    fun editingACircleCardSavesItScopedAndNeverTouchesThePublicCard() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.BOARD, 2)))
        val (vm, source, host) = circleVm(store)
        vm.onCardOpened(friends)

        vm.onDesignSelected(CardDesign.POSTER)
        vm.onOptionSelected(CardOption.SOCIALS_STYLE, "bar")
        assertTrue(vm.uiState.value.canSaveDesign)
        val event = async { vm.events.first() }
        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(ProfileCardEvent.DesignSaved, event.await())
        val save = store.writes.single()
        assertEquals(listOf(FRIENDS_CIRCLE_ID), save.circleIds)
        assertEquals(20, save.priority)
        assertEquals(ProfileVisibility.CONNECTED, save.visibility)
        assertEquals(JsonPrimitive(CardDesign.POSTER), save.data["design"])
        assertFalse("label" in save.data)
        assertEquals("bar", (save.data["overrides"] as JsonObject)["socials"]?.jsonPrimitive?.content)
        assertTrue(source.savedDesigns.isEmpty())
        assertEquals(CardDesign.BOARD, vm.uiState.value.savedDesign)
        assertEquals(CardDesign.POSTER, vm.uiState.value.design)
        assertFalse(vm.uiState.value.hasUnsavedChanges)
        assertEquals(CardDesign.POSTER, host.rendered.last().design)
        assertEquals(friends, vm.uiState.value.selectedAudience)
    }

    @Test
    fun anOptionChangeOnACircleCardRendersBeforeSave() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.POSTER, 0)))
        val (vm, _, host) = circleVm(store)
        vm.onCardOpened(friends)
        advanceUntilIdle()

        vm.onOptionSelected(CardOption.SOCIALS_STYLE, "bar")
        advanceUntilIdle()

        assertTrue(store.writes.isEmpty())
        assertEquals("bar", host.rendered.last().overrides?.socials)
    }

    @Test
    fun anOptionChangeReusesTheLastPayloadsData() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        advanceUntilIdle()
        val full = host.rendered.last()

        vm.onOptionSelected(CardOption.ACCENT, "#F26B5B")

        val sent = host.rendered.last()
        assertSame(full.data, sent.data)
        assertEquals("#F26B5B", sent.overrides?.palette?.accent)
    }

    @Test
    fun gradientNoiseAndAnimateAreEachAStepUndoAndRedoCover() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        advanceUntilIdle()
        val faint = GRADIENTS.first { (f, t) -> !readsOn(androidx.compose.ui.graphics.Color(hexToArgb(vm.uiState.value.overrides.pickedColours(CardDesign.BOARD).ink!!)), null, f, t) }
        val gradient = CardBackdrop(from = faint.first, to = faint.second, direction = "down")

        vm.onBackdropSelected(CardBackgrounds.GRADIENT, gradient)
        assertEquals(gradient, vm.uiState.value.overrides.backdrop, "a picked ready-made gradient stays, even one the ink reads faintly on")
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, gradient.copy(noise = true))
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, gradient.copy(noise = true, animate = true))
        val sent = host.rendered.last().overrides!!.toJson()["backdrop"]!!.jsonObject
        assertEquals(JsonPrimitive(true), sent["noise"])
        assertEquals(JsonPrimitive(true), sent["animate"])

        vm.onUndo()
        assertEquals(gradient.copy(noise = true), vm.uiState.value.overrides.backdrop)
        vm.onUndo()
        assertEquals(gradient, vm.uiState.value.overrides.backdrop)
        assertTrue("noise" !in host.rendered.last().overrides!!.toJson()["backdrop"]!!.jsonObject)
        vm.onRedo()
        assertEquals(gradient.copy(noise = true), vm.uiState.value.overrides.backdrop)

        vm.onBackdropSelected(CardBackgrounds.GRADIENT, gradient.copy(direction = "glow"))
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, gradient.copy(direction = "across"))
        vm.onUndo()
        assertEquals(gradient.copy(direction = "glow"), vm.uiState.value.overrides.backdrop, "an edit right after a flip is a step of its own")
    }

    @Test
    fun aStrengthDragWritesNumbersAndUndoesAsOneStep() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        advanceUntilIdle()
        vm.onOptionSelected(CardOption.BACKGROUND, "dots")

        listOf(0.35, 0.42, 0.57).forEach { vm.onBackdropSelected("dots", CardBackdrop(strength = it)) }
        assertEquals(0.57, vm.uiState.value.overrides.backdrop?.strength)
        assertEquals(JsonPrimitive(0.57), host.rendered.last().overrides!!.toJson()["backdrop"]!!.jsonObject["strength"])

        vm.onUndo()
        assertEquals("dots", vm.uiState.value.overrides.background)
        assertNull(vm.uiState.value.overrides.backdrop, "the drag is one step")
    }

    @Test
    fun aPatternColourIsWrittenKeptByAStrengthChangeAndUndone() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        advanceUntilIdle()
        vm.onOptionSelected(CardOption.BACKGROUND, "dots")
        val before = vm.uiState.value.overrides
        assertEquals(before.shownAccent(CardDesign.BOARD), before.patternColour(CardDesign.BOARD), "unset, the pattern is shown in the accent")

        vm.onBackdropSelected("dots", CardBackdrop(colour = "#3D5AFE"))
        assertEquals("#3D5AFE", vm.uiState.value.overrides.patternColour(CardDesign.BOARD))
        assertEquals(JsonPrimitive("#3D5AFE"), host.rendered.last().overrides!!.toJson()["backdrop"]!!.jsonObject["colour"])

        vm.onUndo()
        assertEquals(before, vm.uiState.value.overrides)
        assertTrue(host.rendered.last().overrides!!.toJson()["backdrop"]?.jsonObject?.get("colour") == null)

        vm.onRedo()
        vm.onBackdropSelected("dots", vm.uiState.value.overrides.backdrop!!.copy(strength = 0.45))
        assertEquals(CardBackdrop(strength = 0.45, colour = "#3D5AFE"), vm.uiState.value.overrides.backdrop)
    }

    @Test
    fun aCardSavedWithANamedStrengthOpensAtItsNumber() = runTest(dispatcher) {
        val stored = Json.parseToJsonElement("""{"design":"board","overrides":{"background":"dots","backdrop":{"strength":"medium"}}}""").jsonObject
        val (vm, host, _) = boardVm(FakeCardStore(listOf(profileCardAttribute(stored))))
        advanceUntilIdle()

        assertEquals(0.6, vm.uiState.value.overrides.backdrop?.strength)
        vm.onOptionSelected(CardOption.DISPLAY_FONT, "caveat")
        assertEquals(JsonPrimitive(0.6), host.rendered.last().overrides!!.toJson()["backdrop"]!!.jsonObject["strength"])
    }

    @Test
    fun aMeshPickWritesItsStopsAndATwoColourOrCustomGradientRemovesThem() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        advanceUntilIdle()
        val mesh = MESH_GRADIENTS.first()

        vm.onBackdropSelected(CardBackgrounds.GRADIENT, mesh.backdrop(CardBackdrop()))
        val picked = vm.uiState.value.overrides.backdrop!!
        assertEquals(mesh.stops, picked.stops)
        assertEquals(mesh.stops.first(), picked.from)
        assertEquals(mesh.stops.last(), picked.to)
        assertEquals(mesh.direction, picked.direction)
        val sent = host.rendered.last().overrides!!.toJson()["backdrop"]!!.jsonObject
        assertEquals(mesh.stops.map(::JsonPrimitive), sent["stops"]!!.jsonArray.toList())

        vm.onUndo()
        assertNull(vm.uiState.value.overrides.backdrop, "the mesh pick is one step")
        vm.onRedo()

        val (from, to) = GRADIENTS.first()
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, picked.copy(from = from, to = to, stops = null))
        assertNull(vm.uiState.value.overrides.backdrop?.stops)
        assertTrue("stops" !in host.rendered.last().overrides!!.toJson()["backdrop"]!!.jsonObject, "no stops are sent for a two-colour gradient")

        vm.onBackdropSelected(CardBackgrounds.GRADIENT, mesh.backdrop(CardBackdrop()))
        val custom = vm.uiState.value.overrides.customGradient(CardDesign.BOARD, "#336699")
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, custom)
        assertNull(vm.uiState.value.overrides.backdrop?.stops, "a custom gradient is two colours")
        assertEquals("#336699", vm.uiState.value.overrides.backdrop?.from)
    }

    @Test
    fun aMeshTheInkMissesOnAnyStopIsSwappedForATwoColourOneThatReads() {
        val dark = androidx.compose.ui.graphics.Color(0xFF111111)
        val mesh = MeshGradient(listOf("#FFFFFF", "#000000", "#FFFFFF"), "down").backdrop(CardBackdrop())
        assertTrue(readsOn(dark, null, mesh.from!!, mesh.to!!), "the ends alone read")
        val swapped = assertNotNull(mesh.readableWith(dark, null))
        assertNull(swapped.stops)
        assertTrue(readsOn(dark, null, swapped.from!!, swapped.to!!))
    }

    @Test
    fun aFaintGradientsFixIsOneStepThatLeavesTheGradientReadable() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()
        advanceUntilIdle()
        vm.onOptionSelected(CardOption.ACCENT, "#1A3A8A")
        val start = vm.uiState.value.overrides
        val accent = start.shownAccent(CardDesign.BOARD)
        val ink = androidx.compose.ui.graphics.Color(hexToArgb(start.pickedColours(CardDesign.BOARD).ink!!))
        val mesh = MESH_GRADIENTS.first { !readsOn(ink, null, *it.stops.toTypedArray()) && faintness(start.pickedColours(CardDesign.BOARD).ink!!, accent, it.stops)?.fix?.let { f -> f.ink != null && f.accent == null } == true }
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, mesh.backdrop(CardBackdrop()))
        val before = vm.uiState.value.overrides
        val fix = before.faintness(CardDesign.BOARD)?.fix!!

        vm.onColourFix(fix)
        val after = vm.uiState.value.overrides
        assertEquals(mesh.stops, after.backdrop?.stops, "the picked mesh stays")
        assertTrue(readsOn(androidx.compose.ui.graphics.Color(hexToArgb(after.pickedColours(CardDesign.BOARD).ink!!)), accent?.let { androidx.compose.ui.graphics.Color(hexToArgb(it)) }, *mesh.stops.toTypedArray()))

        vm.onUndo()
        assertEquals(before, vm.uiState.value.overrides)
    }

    @Test
    fun aFaintAccentAndTextAreFixedTogetherInOneStep() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()
        advanceUntilIdle()
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, CardBackdrop(from = "#3B2418", to = "#5C3A24"))
        vm.onOptionSelected(CardOption.ACCENT, "#5A3A2A")
        val before = vm.uiState.value.overrides
        val fix = assertNotNull(before.faintness(CardDesign.BOARD)?.fix)
        assertNotNull(fix.accent)

        vm.onColourFix(fix)
        val after = vm.uiState.value.overrides
        assertNull(after.faintness(CardDesign.BOARD))
        assertEquals(CardBackgrounds.GRADIENT, after.background)

        vm.onUndo()
        assertEquals(before, vm.uiState.value.overrides)
    }

    @Test
    fun fixingTextAndAccentTogetherKeepsAPickedPresetGradient() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()
        advanceUntilIdle()
        val ink = vm.uiState.value.overrides.pickedColours(CardDesign.BOARD).ink!!
        // An accent the colour of the gradient's start fails there for sure.
        val (from, to) = assertNotNull(GRADIENTS.firstOrNull { (f, t) -> faintness(ink, f, listOf(f, t))?.fix?.let { it.ink != null && it.accent != null } == true })
        vm.onOptionSelected(CardOption.ACCENT, from)
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, CardBackdrop(from = from, to = to))
        val fix = assertNotNull(vm.uiState.value.overrides.faintness(CardDesign.BOARD)?.fix)

        vm.onColourFix(fix)

        assertEquals(listOf(from, to), vm.uiState.value.overrides.backdrop?.gradientStops())
        assertNull(vm.uiState.value.overrides.faintness(CardDesign.BOARD))
    }

    @Test
    fun aPickedFaintGradientIsSwappedOnlyWhenTheInkOrAccentChanges() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()
        advanceUntilIdle()
        val colours = vm.uiState.value.overrides.pickedColours(CardDesign.BOARD)
        val faint = GRADIENTS.first { (f, t) -> !readsOn(androidx.compose.ui.graphics.Color(hexToArgb(colours.ink!!)), null, f, t) }
        val gradient = CardBackdrop(from = faint.first, to = faint.second, direction = "down")
        vm.onBackdropSelected(CardBackgrounds.GRADIENT, gradient)

        vm.onCustomColours(colours.copy(surface = "#123456"))
        assertEquals(gradient, vm.uiState.value.overrides.backdrop, "a surface change leaves the picked pair alone")

        val newInk = if (colours.ink.equals("#111111", true)) "#EEEEEE" else "#111111"
        vm.onCustomColours(colours.copy(surface = "#123456", ink = newInk))
        val after = vm.uiState.value.overrides
        val swapped = after.backdrop
        val accent = after.shownAccent(CardDesign.BOARD)?.let { androidx.compose.ui.graphics.Color(hexToArgb(it)) }
        assertTrue(swapped != gradient, "an ink change doesn't keep the pair as picked")
        swapped?.let { assertTrue(readsOn(androidx.compose.ui.graphics.Color(hexToArgb(newInk)), accent, it.from!!, it.to!!), "and what replaces it reads") }
    }

    @Test
    fun savingACircleCardDoesNotReloadTheProfile() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.BOARD, 2)))
        val (vm, source, _) = circleVm(store)
        vm.onCardOpened(friends)
        advanceUntilIdle()
        val loads = source.attributeLoads

        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(1, store.writes.size)
        assertEquals(loads, source.attributeLoads)
    }

    @Test
    fun aPublicCardWriteReadsNoProfileAndAnEditUsesTheTagItWrote() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val (vm, _, _) = circleVm(store)
        advanceUntilIdle()
        val loads = store.loads

        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        advanceUntilIdle()
        vm.onDesignSelected(CardDesign.BOARD)
        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(loads, store.loads)
        val (first, second) = store.writes
        assertEquals(publicCardAttribute.id, first.id)
        assertEquals(publicCardAttribute.versionTag, first.versionTag)
        assertEquals(publicCardAttribute.id, second.id)
        assertTrue(second.versionTag != publicCardAttribute.versionTag)
    }

    @Test
    fun aReloadReadBeforeTheCardWriteLandsDoesNotBringBackTheOldCard() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val (vm, source, host) = circleVm(store)
        advanceUntilIdle()
        val write = CompletableDeferred<Unit>().also { store.gate = it }
        val reply = CompletableDeferred<Unit>()
        source.liveCards = { store.attributes.also { reply.await() } }

        vm.onOptionSelected(CardOption.ACCENT, "#8B7CF6")
        vm.onSaveDesign()
        vm.onScreenShown()
        write.complete(Unit)
        reply.complete(Unit)
        advanceUntilIdle()

        assertEquals("#8B7CF6", vm.uiState.value.savedOverrides.palette?.accent)
        assertEquals("#8B7CF6", host.rendered.last().overrides?.palette?.accent)
    }

    @Test
    fun aReloadReadBeforeTheFieldsWriteLandsKeepsTheStarredLink() = runTest(dispatcher) {
        val links = listOf("test", "github").map { text ->
            ProfileAttribute(
                id = Uuid.random(),
                type = ProfileAttributeTypes.LINK,
                versionTag = Uuid.random(),
                visibility = ProfileVisibility.ANONYMOUS,
                data = JsonObject(mapOf(
                    ProfileAttributeTypes.KEY_LINK_TEXT to JsonPrimitive(text),
                    ProfileAttributeTypes.KEY_LINK_TARGET to JsonPrimitive("https://$text.example"),
                )),
            )
        }
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute))
        val (vm, source, host) = circleVm(store) { attributes = profile + links }
        advanceUntilIdle()
        val write = CompletableDeferred<Unit>().also { store.gate = it }
        val reply = CompletableDeferred<Unit>()
        source.liveCards = { store.attributes.also { reply.await() } }

        vm.onLinkFeatured(links[1].id, true)
        vm.onScreenShown()
        write.complete(Unit)
        reply.complete(Unit)
        advanceUntilIdle()

        assertEquals(links[1].id.toString(), vm.uiState.value.savedOverrides.fields?.featured)
        assertEquals(listOf("github"), host.rendered.last().data.links.filter { it.featured == true }.map { it.text })
    }

    @Test
    fun aFailedCircleCardSaveKeepsThePreview() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.BOARD, 0)))
        val (vm, _, _) = circleVm(store)
        vm.onCardOpened(friends)
        vm.onDesignSelected(CardDesign.POSTER)
        store.failWith = IllegalStateException("offline")
        val event = async { vm.events.first() }

        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(ProfileCardEvent.DesignSaveFailed, event.await())
        assertEquals(CardDesign.POSTER, vm.uiState.value.previewDesign)
        assertTrue(vm.uiState.value.hasUnsavedChanges)
    }

    private suspend fun wireCircleVm(
        wire: CardWireHarness,
        seeded: List<ProfileAttribute>,
        host: FakeHost = FakeHost(),
        circles: List<CardCircle> = listOf(friendsCircle, family),
        defaults: suspend () -> CardSiteDefaults = { CardSiteDefaults() },
    ): Pair<ProfileCardViewModel, FakeHost> {
        seeded.forEach { wire.seed(it.id, it.versionTag, it.type, it.visibility.wireValue, it.data, it.priority, it.acl.circleIdList) }
        val profileRepository = wire.profileRepository()
        val source = FakeSource(profile, defaults = defaults, cardRepository = CardRepository(ProfileRepositoryCardStore(profileRepository))).apply {
            liveCards = { profileRepository.loadAttributes() }
            circleList = circles
        }
        return viewModel(host, source) to host
    }

    private fun JsonObject.putGround() =
        getValue("data").jsonObject.getValue("overrides").jsonObject.getValue("palette").jsonObject["ground"]?.jsonPrimitive?.content

    @Test
    fun anUnsavedCircleCardOverTheWireIsCreatedByItsFirstSaveAndEditedInPlaceAfter() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val (vm, host) = wireCircleVm(wire, listOf(publicCardAttribute))
        settle { vm.uiState.value.cards.size == 3 }
        vm.onCardOpened(friends)
        settle { vm.uiState.value.selectedAudience == friends }
        assertEquals(0, wire.puts)
        assertEquals(NEW_CARD_TEMPLATE.design, vm.uiState.value.design)
        settle { host.rendered.lastOrNull()?.audience?.kind == "circle" }

        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        wire.awaitPuts(1)
        settle { !vm.uiState.value.isSavingDesign && vm.uiState.value.selectedCard?.isDefault == false }

        val put = wire.putBodies.single().jsonObject
        assertEquals(JsonPrimitive(CardDesign.POSTER), put["data"]!!.jsonObject["design"])
        assertEquals(JsonPrimitive("connected"), put["visibility"])
        assertEquals(Json.parseToJsonElement("[\"$FRIENDS_CIRCLE_ID\"]"), put["circleIds"])
        assertEquals(JsonPrimitive(20), put["priority"])
        assertFalse("label" in put["data"]!!.jsonObject)
        assertEquals(2, wire.storedIds.size)

        vm.onDesignSelected(CardDesign.COLLAGE)
        vm.onSaveDesign()
        wire.awaitPuts(2)
        settle { !vm.uiState.value.isSavingDesign }

        val edit = wire.putBodies.last().jsonObject
        assertEquals(wire.storedIds.last(), edit["id"]!!.jsonPrimitive.content)
        assertEquals(JsonPrimitive(CardDesign.COLLAGE), edit["data"]!!.jsonObject["design"])
        assertEquals(2, wire.storedIds.size)
    }

    @Test
    fun editingACircleCardOverTheWireEditsThatAttributeInPlaceWithTheFixedPriority() = runTest(dispatcher) {
        val wire = CardWireHarness()
        val circle = circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.BOARD, 2)
        val (vm, _) = wireCircleVm(wire, listOf(publicCardAttribute, circle))
        settle { vm.uiState.value.cards.size == 3 }
        vm.onCardOpened(friends)
        vm.onDesignSelected(CardDesign.POSTER)

        vm.onSaveDesign()
        wire.awaitPuts(1)

        val put = wire.putBodies.single().jsonObject
        assertEquals(JsonPrimitive(circle.id.toString()), put["id"])
        assertEquals(JsonPrimitive(circle.versionTag.toString()), put["expectedVersionTag"])
        assertEquals(Json.parseToJsonElement("[\"$FRIENDS_CIRCLE_ID\"]"), put["circleIds"])
        assertEquals(JsonPrimitive(20), put["priority"])
        assertEquals(JsonPrimitive(CardDesign.POSTER), put["data"]!!.jsonObject["design"])
        assertEquals(2, wire.storedIds.size)
    }

    @Test
    fun onAWireServerWithoutTheCardTypeSavingACircleCardSendsOnePutAndGoesReadOnly() = runTest(dispatcher) {
        val wire = CardWireHarness(cardType = false)
        val (vm, _) = wireCircleVm(wire, listOf(publicCardAttribute))
        settle { vm.uiState.value.cards.size == 3 }
        vm.onCardOpened(friends)
        settle { vm.uiState.value.selectedAudience == friends }
        assertEquals(0, wire.puts)

        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        settle { vm.uiState.value.isCircleReadOnly }

        assertEquals(1, wire.puts)
        assertEquals(listOf(publicCardAttribute.id.toString()), wire.storedIds)
        assertFalse(vm.uiState.value.canSaveDesign)
    }

    @Test
    fun anEmptyCardSetShowsFourCardsOnTheNewCardTemplate() = runTest(dispatcher) {
        val work = CardCircle(WORK_CIRCLE_ID, "Work")
        val store = FakeCardStore(keepWrites = true)
        val source = FakeSource(profile, defaults = { CardSiteDefaults() }, cardRepository = CardRepository(store)).apply {
            liveCards = { store.attributes }
            circleList = listOf(work, friendsCircle, family)
        }
        val vm = viewModel(FakeHost(), source)

        val cards = vm.uiState.value.cards
        assertEquals(4, cards.size)
        assertTrue(cards.all { it.design == NEW_CARD_TEMPLATE.design && it.overrides == NEW_CARD_TEMPLATE.overrides }, "$cards")
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun openingTheUnsavedPublicCardWritesNothingAndTellsNoOne() = runTest(dispatcher) {
        val store = FakeCardStore(keepWrites = true)
        val (vm, _, host) = circleVm(store)
        val events = mutableListOf<ProfileCardEvent>()
        val collecting = backgroundScope.launch { vm.events.collect { events += it } }

        vm.onCardOpened(CardAudience.Public)
        advanceUntilIdle()

        assertTrue(store.writes.isEmpty())
        assertTrue(events.isEmpty())
        assertTrue(vm.uiState.value.selectedCard!!.isDefault)
        assertEquals(CardDesign.LINKS, host.rendered.last().design)
        assertEquals(NEW_CARD_TEMPLATE.overrides, vm.uiState.value.overrides)
        collecting.cancel()
    }

    @Test
    fun aSavedCircleCardIsNotReplacedByItsTemplate() = runTest(dispatcher) {
        val circle = circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.POSTER, 20)
        val (vm, _, _) = circleVm(FakeCardStore(keepWrites = true, attributes = listOf(publicCardAttribute, circle)))
        vm.onCardOpened(friends)

        assertEquals(CardDesign.POSTER, vm.uiState.value.design)
        assertTrue(vm.uiState.value.overrides.isEmpty())
    }

    @Test
    fun theDesignPickerOffersElevenDesignsWithSimpleFirstAndCustomisable() {
        assertEquals(11, CardDesign.all.size)
        assertEquals(CardDesign.LINKS, CardDesign.all.first())
        val spec = CardDesignSpecs.of(CardDesign.LINKS)!!
        assertEquals(CardOption.entries.toSet(), spec.options)
        assertEquals(1, spec.portraitSlots)
        assertEquals("#1B1F24", spec.schemes.first().ground)
        val all = CardDesign.all.flatMap { CardDesignSpecs.of(it)!!.schemes.map { s -> s.ground.lowercase() } }
        assertEquals(all.size, all.distinct().size)
    }

    @Test
    fun aStoredLocalBoardDesignWithNoPublicAttributeKeepsPlainBoard() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile).apply { savedDesigns += CardDesign.BOARD })

        assertEquals(CardDesign.BOARD, vm.uiState.value.design)
        assertNull(vm.uiState.value.overrides.palette)
        assertTrue(vm.uiState.value.overrides.isEmpty())
        assertNull(host.rendered.last().overrides)
    }

    @Test
    fun aNeverSavedPublicCardFollowsTheSiteDesignLikeTheWeb() = runTest(dispatcher) {
        for (theme in listOf(CardDesign.DOSSIER, CardDesign.COLLAGE, CardDesign.BOARD)) {
            val host = FakeHost()
            val vm = viewModel(host, FakeSource(profile, defaults = { CardSiteDefaults(design = theme) }))

            assertEquals(theme, vm.uiState.value.design)
            assertEquals(CardOverrides.EMPTY, vm.uiState.value.overrides)
            assertEquals(theme, host.rendered.last().design)
        }
    }

    @Test
    fun aNeverSavedPublicCardWithNoSiteDesignRendersItsTemplate() = runTest(dispatcher) {
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(profile, defaults = { CardSiteDefaults() }))

        assertEquals(NEW_CARD_TEMPLATE.design, vm.uiState.value.design)
        assertEquals(NEW_CARD_TEMPLATE.overrides, vm.uiState.value.overrides)
        assertEquals(NEW_CARD_TEMPLATE.design, host.rendered.last().design)
    }

    @Test
    fun aNewCardStartsPlainOnLinks() = runTest(dispatcher) {
        val (vm, _, _) = circleVm(FakeCardStore(keepWrites = true))
        advanceUntilIdle()
        for (audience in listOf(CardAudience.Public, CardAudience.Circle(FRIENDS_CIRCLE_ID, "Friends"))) {
            vm.onCardSelected(vm.uiState.value.cards.first { it.audience.isSameAs(audience) }.audience)
            val state = vm.uiState.value
            assertTrue(state.selectedCard!!.isDefault, "$audience")
            assertEquals(CardDesign.LINKS, state.design, "$audience")
            val overrides = state.overrides
            assertEquals(CardHeaders.CLASSIC, CardDesignSpecs.selectedValue(state.design, CardOption.HEADER_LAYOUT, overrides.valueOf(CardOption.HEADER_LAYOUT)), "$audience")
            assertEquals(CardBackgrounds.NONE, CardDesignSpecs.selectedValue(state.design, CardOption.BACKGROUND, overrides.background), "$audience")
            assertNull(overrides.palette, "$audience: the design's own neutral colours")
            assertNull(overrides.type, "$audience: the design's own fonts")
            assertEquals(CardButtons(corners = "rounded", shadow = "none"), overrides.buttons, "$audience: solid, rounded, no shadow")
        }
    }

    @Test
    fun anUnsavedCircleCardShowsThePublicCardWhenTheServerCannotKeepCircleCards() = runTest(dispatcher) {
        val wire = CardWireHarness(cardType = false)
        val (vm, _) = wireCircleVm(wire, listOf(publicCardAttribute))
        settle { vm.uiState.value.cards.size == 3 }
        assertEquals(NEW_CARD_TEMPLATE.design, vm.uiState.value.cards.first { it.audience == friends }.design)
        vm.onDesignSelected(CardDesign.POSTER)
        vm.onSaveDesign()
        wire.awaitPuts(1)
        settle { !vm.uiState.value.isSavingDesign }

        vm.onRetry()
        settle { vm.uiState.value.cards.first { it.audience == friends }.design == vm.uiState.value.savedDesign }

        assertEquals(vm.uiState.value.savedDesign, vm.uiState.value.cards.first { it.audience == friends }.design)
    }

    @Test
    fun aCircleCardPreviewShowsExactlyWhatThatCircleMaySee() = runTest(dispatcher) {
        fun named(given: String, vararg circles: String) = name(ProfileVisibility.CONNECTED, given)
            .copy(acl = AccessControlList("connected", circleIdList = circles.toList()))
        val attributes = listOf(name(ProfileVisibility.ANONYMOUS, "Frodo"), named("Friend Frodo", FRIENDS_CIRCLE_ID), named("Family Frodo", FAMILY_CIRCLE_ID)) +
            publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.BOARD, 0) + circleCardAttribute(FAMILY_CIRCLE_ID, "Family", CardDesign.BOARD, 1)
        val host = FakeHost()
        val vm = viewModel(host, FakeSource(attributes))

        assertEquals("Frodo", host.rendered.last().data.firstName)
        vm.onCardOpened(friends)
        assertEquals("Friend Frodo", host.rendered.last().data.firstName)
        vm.onCardOpened(CardAudience.Circle(FAMILY_CIRCLE_ID, "Family"))
        assertEquals("Family Frodo", host.rendered.last().data.firstName)
        vm.onCardOpened(CardAudience.Public)
        assertEquals("Frodo", host.rendered.last().data.firstName)
    }

    private fun boardVm(store: FakeCardStore = FakeCardStore(listOf(cardAttribute(CardDesign.BOARD)))): Triple<ProfileCardViewModel, FakeHost, FakeCardStore> {
        val host = FakeHost()
        val source = FakeSource(profile + store.attributes, cardRepository = CardRepository(store))
        return Triple(viewModel(host, source), host, store)
    }

    @Test
    fun selectingAnOptionUpdatesThePreviewAndRendersIt() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()

        vm.onOptionSelected(CardOption.ACCENT, "#F26B5B")
        vm.onOptionSelected(CardOption.DISPLAY_FONT, "caveat")

        assertEquals("#F26B5B", vm.uiState.value.overrides.palette?.accent)
        assertEquals("caveat", vm.uiState.value.overrides.type?.display)
        assertTrue(vm.uiState.value.canSaveDesign)
        assertEquals("#F26B5B", host.rendered.last().overrides?.palette?.accent)
        assertEquals("caveat", host.rendered.last().overrides?.type?.display)
    }

    @Test
    fun applyingAStyleIsOneUnsavedPreviewEditThatRenders() = runTest(dispatcher) {
        val (vm, host, store) = boardVm()
        val style = cardStylesFor(CardDesign.BOARD).first { it.id == "charcoal" }

        vm.onStyleSelected(style)

        val overrides = vm.uiState.value.overrides
        assertEquals(style.ground, overrides.palette?.ground)
        assertEquals(style.accent, overrides.palette?.accent)
        assertNull(overrides.type)
        assertTrue(style.matches(overrides))
        assertTrue(vm.uiState.value.canSaveDesign)
        assertTrue(store.writes.isEmpty())
        assertEquals(style.ground, host.rendered.last().overrides?.palette?.ground)
    }

    @Test
    fun aPaletteOverAWallpaperGoesPlainAndOneUndoBringsTheWallpaperBack() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        val pool = wallpaperOf("pool")!!.backdrop(null)
        vm.onBackdropSelected(CardBackgrounds.WALLPAPER, pool)
        val style = cardStylesFor(CardDesign.BOARD).first { it.id == "charcoal" }

        vm.onStyleSelected(style)

        assertEquals(CardBackgrounds.NONE, vm.uiState.value.overrides.background)
        assertNull(vm.uiState.value.overrides.backdrop)
        assertEquals(style.ground, vm.uiState.value.overrides.palette?.ground)
        assertEquals(ReplacedBackdrop(CardBackgrounds.WALLPAPER, byPalette = true), vm.uiState.value.replacedBackdrop)
        assertEquals(CardBackgrounds.NONE, host.rendered.last().overrides?.background)

        vm.onUndo()
        assertEquals(CardBackgrounds.WALLPAPER, vm.uiState.value.overrides.background)
        assertEquals(pool, vm.uiState.value.overrides.backdrop)
        assertNull(vm.uiState.value.overrides.palette?.ground)
        assertNull(vm.uiState.value.replacedBackdrop)
    }

    @Test
    fun aGroundOrTextColourOverAWallpaperGoesPlainInTheSameStepButButtonColoursAndAccentDoNot() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        val pool = wallpaperOf("pool")!!.backdrop(null)
        vm.onBackdropSelected(CardBackgrounds.WALLPAPER, pool)
        val colours = vm.uiState.value.overrides.pickedColours(CardDesign.BOARD)

        vm.onButtonColours(vm.uiState.value.overrides.buttonColours(CardDesign.BOARD).copy(surface = "#123456"))
        vm.onOptionSelected(CardOption.ACCENT, "#F26B5B")
        assertEquals(CardBackgrounds.WALLPAPER, vm.uiState.value.overrides.background)

        vm.onCustomColours(colours.copy(ground = "#203040"))
        vm.onCustomColours(colours.copy(ground = "#203050"))
        val replaced = ReplacedBackdrop(CardBackgrounds.WALLPAPER, byPalette = false)
        assertEquals(CardBackgrounds.NONE, vm.uiState.value.overrides.background)
        assertEquals("#203050", vm.uiState.value.overrides.palette?.ground)
        assertEquals(replaced, vm.uiState.value.replacedBackdrop, "the note stays through the drag")
        assertEquals(CardBackgrounds.NONE, host.rendered.last().overrides?.background)

        vm.onUndo()
        assertEquals(pool, vm.uiState.value.overrides.backdrop, "the colour and the switch to Plain are one step")
        assertEquals(CardBackgrounds.WALLPAPER, vm.uiState.value.overrides.background)

        vm.onCustomColours(vm.uiState.value.overrides.pickedColours(CardDesign.BOARD).copy(ink = "#FAFAFA"))
        assertEquals(CardBackgrounds.NONE, vm.uiState.value.overrides.background, "a text colour does it too")
    }

    @Test
    fun aPaletteOverAPatternKeepsThePattern() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()
        vm.onOptionSelected(CardOption.BACKGROUND, "dots")

        vm.onStyleSelected(cardStylesFor(CardDesign.BOARD).first { it.id == "charcoal" })

        assertEquals("dots", vm.uiState.value.overrides.background)
        assertNull(vm.uiState.value.replacedBackdrop)
    }

    @Test
    fun theBannerImageRowOffersAnOwnPhotoOnlyOnceThereIsOneOrItIsStored() {
        val all = CardHeaders.SOURCES
        assertEquals(listOf(CardHeaders.NONE, CardHeaders.PHOTO), bannerSourceChoices(all, coverAvailable = false, ownAvailable = false, stored = null, imageBackground = false))
        assertEquals(listOf(CardHeaders.NONE, CardHeaders.PHOTO, CardHeaders.OWN), bannerSourceChoices(all, coverAvailable = false, ownAvailable = true, stored = null, imageBackground = false))
        assertEquals(listOf(CardHeaders.NONE, CardHeaders.PHOTO, CardHeaders.OWN), bannerSourceChoices(all, coverAvailable = false, ownAvailable = false, stored = CardHeaders.OWN, imageBackground = false))
    }

    @Test
    fun overAnImageBackgroundTheBannerImageRowDropsProfilePhotoAndShowsAStoredPhotoAsNone() {
        val all = CardHeaders.SOURCES - CardHeaders.OWN
        assertEquals(listOf(CardHeaders.NONE, CardHeaders.PHOTO, CardHeaders.COVER), bannerSourceChoices(all, coverAvailable = true, ownAvailable = false, stored = null, imageBackground = false))
        assertEquals(listOf(CardHeaders.NONE, CardHeaders.COVER), bannerSourceChoices(all, coverAvailable = true, ownAvailable = false, stored = null, imageBackground = true))
        assertEquals(listOf(CardHeaders.NONE), bannerSourceChoices(all, coverAvailable = false, ownAvailable = false, stored = CardHeaders.PHOTO, imageBackground = true))
        assertEquals(CardHeaders.NONE, bannerSourceShown(CardHeaders.PHOTO, imageBackground = true))
        assertEquals(CardHeaders.PHOTO, bannerSourceShown(CardHeaders.PHOTO, imageBackground = false))
        assertEquals(CardHeaders.COVER, bannerSourceShown(CardHeaders.COVER, imageBackground = true))
    }

    @Test
    fun aStalePageReloadsUnderAStillWhenTheEditorResumesAndAFreshOneDoesNot() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))

        vm.onEditorResumed()
        assertEquals(0, host.reloads)

        host.stale = true
        vm.onEditorResumed()
        runCurrent()
        assertEquals(1, host.reloads)
        assertNotNull(vm.designCover.value, "the still stays up while the page reloads")
        assertTrue(vm.uiState.value.isSwitchingDesign)
        assertFalse(vm.uiState.value.isCardReady)

        host.isLoaded.value = true
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        assertTrue(vm.uiState.value.isCardReady)
    }

    @Test
    fun aReloadThatNeverLoadsLiftsItsStill() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        host.stale = true
        vm.onEditorResumed()
        advanceUntilIdle()
        assertEquals(1, host.reloads)
        assertNull(vm.designCover.value)
        assertFalse(vm.uiState.value.isSwitchingDesign)
    }

    @Test
    fun bentoShowsItsButtonRowsAndTheOtherBannerDesignsHaveNone() {
        assertTrue(showsButtons(CardDesign.BENTO, CardOverrides.EMPTY))
        for (design in CardDesign.BANNER_DESIGNS - CardDesign.BENTO) assertFalse(CardOption.BUTTON_FILL in CardDesignSpecs.of(design)!!.options, design)
    }

    @Test
    fun aStyleOnAPaintedCardRendersOnlyOnceTheOutgoingStillIsShown() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        host.onPaintRequest = { host.send(CardEvent.Painted) }
        backgroundScope.launch { vm.paintWhileAttached {} }
        vm.onDesignCoverDrawn(true)
        host.send(CardEvent.Ready(layout = CardDesign.BOARD, ms = 1))
        val style = cardStylesFor(CardDesign.BOARD).first { it.id == "charcoal" }
        val rendersBefore = host.rendered.size

        vm.onStyleSelected(style)
        assertEquals(rendersBefore, host.rendered.size)
        vm.onDesignCoverShown(assertNotNull(vm.designCover.value))

        assertEquals(style.ground, host.rendered.last().overrides?.palette?.ground)
    }

    @Test
    fun anOptionTheDesignDoesNotExposeIsIgnored() = runTest(dispatcher) {
        val (vm, host, _) = boardVm(FakeCardStore(listOf(cardAttribute(CardDesign.POSTER))))
        val rendered = host.rendered.size

        vm.onOptionSelected(CardOption.ACCENT, "#F26B5B")

        assertNull(vm.uiState.value.previewOverrides)
        assertFalse(vm.uiState.value.canSaveDesign)
        assertEquals(rendered, host.rendered.size)
    }

    @Test
    fun switchingDesignKeepsTheLookTheNewDesignCanShow() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        vm.onOptionSelected(CardOption.ACCENT, "#F26B5B")
        vm.onOptionSelected(CardOption.DISPLAY_FONT, "caveat")

        vm.onDesignSelected(CardDesign.POSTER)

        assertNull(vm.uiState.value.overrides.palette, "Poster has no accent")
        assertEquals("caveat", vm.uiState.value.overrides.type?.display)
        assertNull(host.rendered.last().overrides?.palette)
        assertEquals("caveat", host.rendered.last().overrides?.type?.display)
        assertEquals(CardDesign.POSTER, host.rendered.last().design)
    }

    @Test
    fun savePassesTheDesignAndOverridesToTheCardWrite() = runTest(dispatcher) {
        val (vm, _, store) = boardVm()
        vm.onDesignSelected(CardDesign.DOSSIER)
        vm.onOptionSelected(CardOption.ACCENT, "#8B7CF6")
        vm.onOptionSelected(CardOption.PORTRAIT_SHAPE, "rounded")
        vm.onBlockOrderChanged(listOf("moments", "links"))

        vm.onSaveDesign()
        advanceUntilIdle()

        val written = store.writes.single().data
        assertEquals(JsonPrimitive("dossier"), written["design"])
        val overrides = CardOverrides.fromJson(written["overrides"]!!.jsonObject)
        assertEquals("#8B7CF6", overrides.palette?.accent)
        assertEquals("rounded", overrides.portraits?.first()?.shape)
        assertEquals(listOf("moments", "posts", "links"), overrides.blocks?.map { it.kind })
        assertEquals("#8B7CF6", vm.uiState.value.savedOverrides.palette?.accent)
        assertNull(vm.uiState.value.previewOverrides)
        assertFalse(vm.uiState.value.hasUnsavedChanges)
    }

    @Test
    fun photoSizeIsSavedReloadedAndKeepsTheOtherPortraitFields() = runTest(dispatcher) {
        val store = FakeCardStore(listOf(cardAttribute(CardDesign.BOARD)), keepWrites = true)
        val (vm, _, _) = boardVm(store)
        assertEquals(CardDesignSpecs.DEFAULT_PORTRAIT_SIZE, CardDesignSpecs.selectedValue(CardDesign.BOARD, CardOption.PORTRAIT_SIZE, vm.uiState.value.overrides.valueOf(CardOption.PORTRAIT_SIZE)))

        vm.onOptionSelected(CardOption.PORTRAIT_SHAPE, "rounded")
        vm.onOptionSelected(CardOption.PORTRAIT_SIZE, "large")
        vm.onSaveDesign()
        advanceUntilIdle()

        val written = CardOverrides.fromJson(store.writes.single().data["overrides"]!!.jsonObject)
        assertEquals(CardPortrait(shape = "rounded", size = "large"), written.portraits?.single())

        val reopened = viewModel(FakeHost(), FakeSource(profile + store.attributes, cardRepository = CardRepository(store)))
        assertEquals("large", reopened.uiState.value.overrides.valueOf(CardOption.PORTRAIT_SIZE))
        assertEquals("rounded", reopened.uiState.value.overrides.valueOf(CardOption.PORTRAIT_SHAPE))

        reopened.onOptionSelected(CardOption.PORTRAIT_SIZE, null)
        assertNull(reopened.uiState.value.overrides.valueOf(CardOption.PORTRAIT_SIZE))
        assertEquals("rounded", reopened.uiState.value.overrides.valueOf(CardOption.PORTRAIT_SHAPE))
    }

    @Test
    fun pickingThePhotoSizeAlreadyShownIsNotAChange() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()

        vm.onOptionSelected(CardOption.PORTRAIT_SIZE, CardDesignSpecs.DEFAULT_PORTRAIT_SIZE)
        assertFalse(vm.uiState.value.hasUnsavedChanges)
        assertFalse(vm.uiState.value.canSaveDesign)

        vm.onOptionSelected(CardOption.PORTRAIT_SIZE, "large")
        assertTrue(vm.uiState.value.canSaveDesign)
        vm.onOptionSelected(CardOption.PORTRAIT_SIZE, CardDesignSpecs.DEFAULT_PORTRAIT_SIZE)
        assertFalse(vm.uiState.value.hasUnsavedChanges)
        assertFalse(vm.uiState.value.canSaveDesign)
    }

    @Test
    fun anOverridesOnlySaveWritesTheCard() = runTest(dispatcher) {
        val store = FakeCardStore(listOf(cardAttribute(CardDesign.BOARD)))
        val source = FakeSource(profile + store.attributes, cardRepository = CardRepository(store))
        val vm = viewModel(FakeHost(), source)
        vm.onOptionSelected(CardOption.TEXT_FONT, "newsreader")

        vm.onSaveDesign()
        advanceUntilIdle()

        assertEquals(JsonPrimitive("board"), store.writes.single().data["design"])
    }

    @Test
    fun discardingRestoresTheSavedCardAndItsRender() = runTest(dispatcher) {
        val (vm, host, _) = boardVm()
        vm.onOptionSelected(CardOption.ACCENT, "#F26B5B")
        vm.onDesignSelected(CardDesign.DOSSIER)
        assertTrue(vm.uiState.value.hasUnsavedChanges)

        vm.onPreviewDiscarded()

        assertFalse(vm.uiState.value.hasUnsavedChanges)
        assertEquals(CardDesign.BOARD, vm.uiState.value.design)
        assertTrue(vm.uiState.value.overrides.isEmpty())
        assertEquals(CardDesign.BOARD, host.rendered.last().design)
        assertNull(host.rendered.last().overrides?.palette)
    }

    @Test
    fun resettingAnOptionToDefaultClearsItFromTheCard() = runTest(dispatcher) {
        val (vm, _, _) = boardVm()
        vm.onOptionSelected(CardOption.ACCENT, "#F26B5B")

        vm.onOptionSelected(CardOption.ACCENT, null)

        assertNull(vm.uiState.value.overrides.palette)
        assertFalse(vm.uiState.value.canSaveDesign)
    }

    @Test
    fun blockOrderFillsInMissingKindsInDefaultOrder() {
        val overrides = CardOverrides.EMPTY.withBlockOrder(listOf("moments"))
        assertEquals(listOf("moments", "links"), overrides.blockOrder())
    }

    @Test
    fun postsAlwaysFollowsMomentsAndHasNoOrderRow() {
        listOf(
            listOf("moments", "links"),
            listOf("links", "moments"),
        ).forEach { order ->
            val stored = CardOverrides.EMPTY.withBlockOrder(order).blocks!!.map { it.kind }
            assertEquals(stored.indexOf("moments") + 1, stored.indexOf("posts"), order.toString())
            assertEquals(3, stored.size)
            assertEquals(order, CardOverrides.EMPTY.withBlockOrder(order).blockOrder())
        }
        val legacy = CardOverrides.EMPTY.withBlockOrder(listOf("posts", "links", "moments"))
        assertEquals(listOf("links", "moments", "posts"), legacy.blocks!!.map { it.kind })
        assertFalse("posts" in CardOverrides.EMPTY.blockOrder())
        assertEquals(listOf("links", "moments", "posts"), CardOverrides.EMPTY.withBlockOrder(listOf("links")).blocks!!.map { it.kind })
    }

    @Test
    fun aLegacyPostsFirstOrderIsNormalisedOnTheNextSave() = runTest(dispatcher) {
        val legacy = CardOverrides(blocks = listOf("posts", "chat", "links", "moments").map { CardBlock(it) })
        val attribute = cardAttribute(
            ProfileCard(Uuid.NIL, Uuid.NIL, CardAudience.Public, CardDesign.BOARD, legacy),
            ProfileVisibility.ANONYMOUS,
        )
        val (vm, _, store) = boardVm(FakeCardStore(listOf(attribute)))
        vm.onOptionSelected(CardOption.ACCENT, "#8B7CF6")

        vm.onSaveDesign()
        advanceUntilIdle()

        val overrides = CardOverrides.fromJson(store.writes.single().data["overrides"]!!.jsonObject)
        assertEquals(listOf("links", "moments", "posts"), overrides.blocks?.map { it.kind }, "the retired chat block is dropped too")
    }

    @Test
    fun everyDesignTheEditorListsHasASpecSoStepTwoNeverRendersBlank() {
        CardDesign.all.forEach { assertNotNull(CardDesignSpecs.of(it), it) }
    }

    private class ContactsGrant(var granted: Boolean = false, var reachable: Boolean = true, val eventBus: EventBus = EventBus(), private val token: String = "contacts-token") {
        var gate: CompletableDeferred<Unit>? = null
        // Ktor's IO pool would run the view models on its threads, racing the test; the app runs them on one main thread.
        private val engine = MockEngine(
            MockEngineConfig().apply {
                dispatcher = Dispatchers.Unconfined
                addHandler {
                    gate?.await()
                    if (!reachable) return@addHandler respond("", HttpStatusCode.ServiceUnavailable)
                    val keys = if (granted) "${AppPermissionType.ManageProfile.value}" else ""
                    respond(
                        """{ "caller": { "odinId": "frodo.dotyou.cloud", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [], "permissionSet": { "keys": [ $keys ] } } ] } }""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            },
        )

        suspend fun viewModel(): ExtendPermissionViewModel {
            val credentials = CredentialsManager().apply {
                setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), token, SecureByteArray(ByteArray(16) { 1 })))
            }
            val config = PermissionExtensionConfig(
                appId = CONTACTS_APP_ID,
                appName = "Homebase - Contacts",
                drives = emptyList(),
                permissions = listOf(AppPermissionType.ManageProfile),
                returnUrl = { "https://return.example.com" },
                requester = "contacts-app",
            )
            return ExtendPermissionViewModel(SecurityContextProvider(HttpClient(engine), credentials), credentials, eventBus, config, autoCheck = false, recheckOnAuthorizationFailure = false)
        }
    }

    private suspend fun <T> StateFlow<T>.awaitReal(predicate: (T) -> Boolean) =
        withContext(Dispatchers.Default) { withTimeout(5.seconds) { first(predicate) } }

    private suspend fun awaitReal(condition: () -> Boolean) =
        withContext(Dispatchers.Default) { withTimeout(5.seconds) { while (!condition()) kotlinx.coroutines.delay(20) } }

    private val missingPermissionKey = ForbiddenException(ProblemDetails(status = 403, title = "Does not have permission", rawErrorCode = JsonPrimitive("missingPermissionKey")))

    @Test
    fun aPublicSaveRefusedForPermissionKeepsTheEditAsksForContactsPermissionAndLandsWhenSavedOnceGranted() = runTest(dispatcher) {
        val refused = CardWireHarness.Reply.Problem(403, """{"title":"Does not have permission","status":403,"errorCode":"missingPermissionKey"}""")
        val bus = EventBus()
        val wire = CardWireHarness(eventBus = bus) { put -> if (put == 1) refused else CardWireHarness.Reply.Ok }
        val grant = ContactsGrant(reachable = false, eventBus = bus, token = "test-token")
        val permission = grant.viewModel()
        val vm = ProfileCardViewModel(FakeSource(profile, cardRepository = wire.cardRepository()), permission = permission) { FakeHost() }.also { it.startHost() }
        val events = Channel<ProfileCardEvent>(Channel.UNLIMITED)
        backgroundScope.launch { vm.events.collect { events.send(it) } }
        vm.onContentEditorShown()
        permission.checkFailed.awaitReal { it }
        vm.onDesignSelected(CardDesign.COLLAGE)

        grant.reachable = true
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.NeedsPermission, events.receive())
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.design)
        assertIs<ExtendPermissionUiState.ShowDialog>(permission.uiState.awaitReal { it is ExtendPermissionUiState.ShowDialog })

        grant.granted = true
        permission.recheckPermissions()
        permission.permissionsGranted.awaitReal { it }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaved, events.receive())
        assertEquals(2, wire.puts)
        assertEquals(JsonPrimitive("collage"), wire.storedBodies.single()["data"]!!.jsonObject["design"])
    }

    @Test
    fun aFieldsWriteRefusedBeforeTheCheckAnsweredKeepsTheEditAndLandsOnceGranted() = runTest(dispatcher) {
        val store = FakeCardStore().apply { failWith = missingPermissionKey }
        val grant = ContactsGrant()
        val permission = grant.viewModel()
        val vm = ProfileCardViewModel(FakeSource(profile, cardRepository = CardRepository(store)), permission = permission) { FakeHost() }.also { it.startHost() }

        val failed = async { vm.events.first() }
        vm.onSectionShown(CARD_SECTION_POSTS, false)

        assertEquals(ProfileCardEvent.DesignSaveFailed, failed.await())
        assertEquals(listOf(CARD_SECTION_POSTS), vm.uiState.value.selectedCard!!.overrides.fields?.hiddenSections)
        permission.uiState.awaitReal { it is ExtendPermissionUiState.ShowDialog }

        store.failWith = null
        grant.granted = true
        permission.recheckPermissions()
        permission.permissionsGranted.awaitReal { it }
        awaitReal { store.writes.isNotEmpty() }
        assertEquals(listOf(CARD_SECTION_POSTS), vm.uiState.value.selectedCard!!.overrides.fields?.hiddenSections)
    }

    @Test
    fun aFieldsWriteRefusedWhileContactsHasItsGrantIsUndone() = runTest(dispatcher) {
        val store = FakeCardStore()
        val grant = ContactsGrant(granted = true)
        val permission = grant.viewModel()
        val vm = ProfileCardViewModel(FakeSource(profile, cardRepository = CardRepository(store)), permission = permission) { FakeHost() }.also { it.startHost() }
        permission.recheckPermissions()
        permission.permissionsGranted.awaitReal { it }
        store.failWith = missingPermissionKey

        val failed = async { vm.events.first() }
        vm.onSectionShown(CARD_SECTION_POSTS, false)

        assertEquals(ProfileCardEvent.DesignSaveFailed, failed.await())
        awaitReal { vm.uiState.value.selectedCard!!.overrides.fields?.hiddenSections.isNullOrEmpty() }
    }

    @Test
    fun aFieldsWriteRefusedWhenTheGrantCheckCantAnswerIsUndone() = runTest(dispatcher) {
        val store = FakeCardStore().apply { failWith = missingPermissionKey }
        val vm = ProfileCardViewModel(FakeSource(profile, cardRepository = CardRepository(store)), permission = ContactsGrant(reachable = false).viewModel()) { FakeHost() }.also { it.startHost() }

        vm.onSectionShown(CARD_SECTION_POSTS, false)

        awaitReal { vm.uiState.value.selectedCard!!.overrides.fields?.hiddenSections.isNullOrEmpty() }
    }

    @Test
    fun aKeptFieldsEditIsUndoneWhenThePermissionIsDeclined() = runTest(dispatcher) {
        val store = FakeCardStore().apply { failWith = missingPermissionKey }
        val permission = ContactsGrant().viewModel()
        val vm = ProfileCardViewModel(FakeSource(profile, cardRepository = CardRepository(store)), permission = permission) { FakeHost() }.also { it.startHost() }
        vm.onSectionShown(CARD_SECTION_POSTS, false)
        permission.uiState.awaitReal { it is ExtendPermissionUiState.ShowDialog }

        permission.cancelDialog()

        awaitReal { vm.uiState.value.selectedCard!!.overrides.fields?.hiddenSections.isNullOrEmpty() }
    }

    @Test
    fun aFieldsWriteRefusedAfterTheGrantWasRevokedKeepsTheEditAndLandsOnceGrantedAgain() = runTest(dispatcher) {
        val store = FakeCardStore()
        val grant = ContactsGrant(granted = true)
        val permission = grant.viewModel()
        val vm = ProfileCardViewModel(FakeSource(profile, cardRepository = CardRepository(store)), permission = permission) { FakeHost() }.also { it.startHost() }
        permission.recheckPermissions()
        permission.permissionsGranted.awaitReal { it }
        grant.granted = false
        store.failWith = missingPermissionKey

        vm.onSectionShown(CARD_SECTION_POSTS, false)
        permission.uiState.awaitReal { it is ExtendPermissionUiState.ShowDialog }
        assertEquals(listOf(CARD_SECTION_POSTS), vm.uiState.value.selectedCard!!.overrides.fields?.hiddenSections)

        store.failWith = null
        grant.granted = true
        permission.recheckPermissions()
        awaitReal { store.writes.isNotEmpty() }
    }

    @Test
    fun fieldsWritesRefusedOnTwoCardsBothLandOnceGranted() = runTest(dispatcher) {
        val store = FakeCardStore().apply { failWith = missingPermissionKey }
        val grant = ContactsGrant().apply { gate = CompletableDeferred() }
        val permission = grant.viewModel()
        val source = FakeSource(profile + publicCardAttribute + circleCardAttribute(FRIENDS_CIRCLE_ID, "Friends", CardDesign.DOSSIER, 0), cardRepository = CardRepository(store))
        val vm = ProfileCardViewModel(source, permission = permission) { FakeHost() }.also { it.startHost() }
        val events = Channel<ProfileCardEvent>(Channel.UNLIMITED)
        backgroundScope.launch { vm.events.collect { events.send(it) } }

        vm.onSectionShown(CARD_SECTION_POSTS, false)
        assertEquals(ProfileCardEvent.DesignSaveFailed, events.receive())
        vm.onCardOpened(friends)
        vm.onSectionShown(CARD_SECTION_POSTS, false)
        assertEquals(ProfileCardEvent.DesignSaveFailed, events.receive())
        grant.gate!!.complete(Unit)
        permission.uiState.awaitReal { it is ExtendPermissionUiState.ShowDialog }

        store.failWith = null
        grant.granted = true
        permission.recheckPermissions()
        permission.permissionsGranted.awaitReal { it }
        awaitReal { store.writes.size >= 2 }
        assertEquals(setOf(emptyList(), listOf(FRIENDS_CIRCLE_ID)), store.writes.map { it.circleIds }.toSet())
    }

    @Test
    fun savingWhileContactsLacksAPermissionKeepsTheEditSaysWhyAndSavesOnceGranted() = runTest(dispatcher) {
        val grant = ContactsGrant()
        val permission = grant.viewModel()
        val source = FakeSource(profile)
        val vm = ProfileCardViewModel(source, permission = permission) { FakeHost() }.also { it.startHost() }
        // Subscribed before the real-time waits: a collector started after one is queued, and would miss the event.
        val events = Channel<ProfileCardEvent>(Channel.UNLIMITED)
        backgroundScope.launch { vm.events.collect { events.send(it) } }
        vm.onContentEditorShown()
        permission.permissionsChecked.awaitReal { it }
        assertIs<ExtendPermissionUiState.ShowDialog>(permission.uiState.value)
        vm.onDesignSelected(CardDesign.COLLAGE)

        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.NeedsPermission, events.receive())
        assertEquals(CardDesign.COLLAGE, vm.uiState.value.design)
        assertEquals(CardDesign.LINKS, vm.uiState.value.savedDesign)
        assertTrue(source.savedDesigns.isEmpty())

        grant.granted = true
        permission.recheckPermissions()
        permission.permissionsGranted.awaitReal { it }
        vm.onSaveDesign()

        assertEquals(ProfileCardEvent.DesignSaved, events.receive())
        assertEquals(listOf(CardDesign.COLLAGE), source.savedDesigns)
    }
}

private const val ONE_PIXEL_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="
