package id.homebase.chat.widget

import id.homebase.api.serialization.Base64Bytes
import kotlinx.coroutines.flow.MutableStateFlow
import id.homebase.api.client.contacts.AvatarResolver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.russhwolf.settings.PreferencesSettings
import id.homebase.core.settings.UserPreferences
import java.util.prefs.Preferences
import coil3.ImageLoader
import kotlinx.collections.immutable.persistentListOf
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import coil3.PlatformContext
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.builder.LinkPreviewDescriptor
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.conversationlist.MessageClusterPosition
import id.homebase.chat.conversationlist.UploadStatus
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.ReplyPreview
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.audio.DefaultVoiceNotePlayback
import id.homebase.core.audio.JvmAudioPlayer
import id.homebase.core.audio.VoiceNotePlayback
import id.homebase.core.audio.getProximityAudioRouter
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.koin.compose.KoinApplication
import org.koin.dsl.koinConfiguration
import org.koin.dsl.module
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Chat-bubble layout regression suite.
 *
 * Renders [MessageBubbleRaw] on the JVM host renderer (`runComposeUiTest`, same as
 * [ConversationMessagePreviewTest] / [ReactionMenuTest]) across a matrix of
 * {sent, received} × {0..4 images} × {no / short / long / block caption} × {reply}
 * and asserts geometric invariants on the tagged bubble / media / caption bounds
 * ([ChatBubbleTestTags]).
 *
 * The bug it guards: a 2+-image gallery above a caption used to be pinned to a fixed
 * album width, leaving an empty strip beside the images. The fix renders the gallery
 * full-bleed (edge-to-edge to the bubble) with only the caption inset 12dp — so the
 * core invariant below (media reaches both bubble edges, caption inset) FAILS on the
 * pre-fix code and PASSES after it.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalEncodingApi::class)
class BubbleLayoutInvariantTest {

    // Bounded conversation column so a long caption has a width to fill and the bubble
    // stays deterministic (mirrors the real caller which hands the bubble a max width).
    private val columnWidth = 400.dp

    // A maximised desktop conversation pane. The Skiko test surface is 1024dp, so the bubble
    // actually gets 1024 here — still far past the cap, which is the point.
    private val desktopWidth = 1400.dp

    // A 360dp phone less the 48dp of chrome MessageBubble puts around the bubble
    // (16dp row padding each side + the 16dp gutter Spacer); this harness renders
    // MessageBubbleRaw directly, so the column IS the width the bubble gets.
    private val phoneWidth = 312.dp

    private val tol = 1.0f // dp; text layout produces sub-pixel widths

    private val koin = koinConfiguration {
        modules(module {
            single { AvatarResolver(MutableStateFlow(emptyList())) }
            single { UserPreferences(PreferencesSettings(Preferences.userRoot().node("/id/homebase/test"))) }
            // The Koin singletons any rendered MediaItem resolves. An empty Coil
            // ImageLoader is enough — the images never need to decode; the invariants
            // are about the media container's laid-out bounds, not pixel content.
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
            single<VoiceNotePlayback> {
                DefaultVoiceNotePlayback(
                    player = JvmAudioPlayer(),
                    proximityRouter = getProximityAudioRouter(),
                    scope = CoroutineScope(SupervisorJob()),
                )
            }
        })
    }

    @Composable
    private fun Host(
        width: Dp = columnWidth,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        fontScale: Float? = null,
        content: @Composable () -> Unit,
    ) {
        KoinApplication(configuration = koin) {
            HomebaseTheme(darkTheme = false) {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalCurrentOdinId provides "me.example.com",
                    LocalLayoutDirection provides layoutDirection,
                    LocalDensity provides if (fontScale == null) density else Density(density.density, fontScale),
                ) {
                    Box(Modifier.width(width)) { content() }
                }
            }
        }
    }

    // ---- fixtures ---------------------------------------------------------

    private enum class Caption(val text: String, val hasCaption: Boolean) {
        NONE("", false),
        SHORT("Nice", true),
        TINY("Idk", true),
        LONG(
            "This is a long single paragraph caption, wide enough to exceed a fixed " +
                "album width so any empty strip beside the images would show.",
            true,
        ),
        // A markdown heading forces the block-markdown Column render path (distinct
        // from the inline custom-Layout path) — this is where the gap lived.
        BLOCK(
            "## Album\n\nA block-markdown caption with a heading so the bubble takes " +
                "the wrapContentWidth Column path instead of the timestamp-tuck Layout.",
            true,
        ),
    }

    // The aspect-ratio dimension the single-image suite was missing. The layout sizes off
    // these descriptor pixels (no decode needed), so covering ratios is just parameterising
    // pixelWidth/pixelHeight. TALL_PORTRAIT is the reported ~1080x2400 phone capture.
    private enum class Aspect(val w: Int, val h: Int) {
        // A near-1D strip. Height-capped it resolves to ~20dp wide; with a caption the
        // inline path used to clamp the text to that width → one character per line
        // (reported bug). Guards the captioned min-width floor.
        TALL_STRIP(150, 2400),
        TALL_PORTRAIT(1080, 2400),
        PORTRAIT(900, 1200),   // 3:4
        SQUARE(1000, 1000),    // 1:1
        LANDSCAPE(1200, 900),  // 4:3
        PANORAMA(1920, 1080),  // 16:9
    }

    private data class Case(
        val name: String,
        val sent: Boolean,
        val images: Int,
        val caption: Caption,
        val reply: Boolean = false,
        val aspect: Aspect = Aspect.LANDSCAPE,
        // A single non-media document payload (a .log) instead of images. Has no
        // previewThumbnail/aspect and a non-image contentType, so it renders as the
        // compact DocumentMediaItem file card — the #1103 regression dimension.
        val document: Boolean = false,
        val documentName: String = "server.log",
        // A single voice-note payload instead of images. Renders via AudioPlayerWidget,
        // which has no intrinsic width and fills whatever the bubble offers.
        val audio: Boolean = false,
        val linkPreview: Boolean = false,
    )

    private fun imagePayload(i: Int, aspect: Aspect = Aspect.LANDSCAPE) = PayloadDescriptor(
        key = "chat_img$i",
        contentType = "image/jpeg",
        iv = Base64Bytes(ByteArray(16)),
        previewThumbnail = ThumbnailDescriptor(
            pixelWidth = aspect.w, pixelHeight = aspect.h, contentType = "image/jpeg", content = Base64Bytes(ByteArray(0)),
        ),
    )

    // A document attachment: no thumbnail, non-media contentType. Renders via
    // DocumentMediaItem (icon + name + size), which hugs its content.
    private fun documentPayload(name: String) = PayloadDescriptor(
        key = "chat_file0",
        contentType = "text/plain",
        iv = Base64Bytes(ByteArray(16)),
        descriptorContent = name,
        bytesWritten = 3_300_000,
    )

    // A voice note: no thumbnail (so no waveform image is subcomposed) and an audio/* type,
    // which is how every audio branch in the layout identifies one.
    private fun audioPayload() = PayloadDescriptor(
        key = "chat_aud0",
        contentType = "audio/mp4",
        iv = Base64Bytes(ByteArray(16)),
    )

    private val linkTitle = "Link title"

    private fun linkPreviewPayload() = PayloadDescriptor(
        key = "chat_links",
        contentType = "application/json",
        iv = Base64Bytes(ByteArray(16)),
        descriptorContent = OdinSystemSerializer.serialize(
            listOf(
                LinkPreviewDescriptor(
                    url = "https://example.com", hasImage = true, imageWidth = null,
                    imageHeight = null, description = "", title = linkTitle,
                ),
            ),
        ),
        previewThumbnail = ThumbnailDescriptor(
            pixelWidth = 1200, pixelHeight = 600, contentType = "image/jpeg", content = Base64Bytes(ByteArray(0)),
        ),
    )

    // Stable so a test can hand the bubble the quoted message itself (which is what makes the
    // quote render a thumbnail).
    private val quotedId = Uuid.random()

    private fun Case.message(): MessageUiModel {
        val reply = if (reply) ReplyPreview(
            replyUniqueId = quotedId,
            authorOdinId = "bob.example.com",
            message = "the message being replied to",
        ) else null
        return MessageUiModel(
            id = Uuid.random(),
            globalTransitId = null,
            fileId = Uuid.random(),
            conversationId = Uuid.random(),
            content = caption.text,
            userDate = Instant.fromEpochMilliseconds(0),
            modified = null,
            created = Instant.fromEpochMilliseconds(0),
            originalAuthor = if (sent) null else OdinId("alice.example.com"),
            sender = if (sent) null else OdinId("alice.example.com"),
            displayName = "Alice",
            messageAppData = MessageAppData(replyPreview = reply),
            reactionPreview = null,
            previewThumbnail = null,
            payloads = when {
                document -> listOf(documentPayload(documentName)).toPersistentList()
                audio -> listOf(audioPayload()).toPersistentList()
                linkPreview -> listOf(linkPreviewPayload()).toPersistentList()
                else -> (0 until images).map { imagePayload(it, aspect) }.toPersistentList()
            },
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            versionTag = Uuid.random(),
            isPendingSend = false,
            hasMore = false,
        )
    }

    private fun ComposeUiTest.render(
        case: Case,
        authorName: String? = null,
        cluster: MessageClusterPosition = MessageClusterPosition.ALONE,
        quoted: MessageUiModel? = null,
        width: Dp = columnWidth,
        showVoiceNoteSender: Boolean = false,
        uploadStatus: UploadStatus? = null,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        fontScale: Float? = null,
    ) = setContent {
        Host(width, layoutDirection, fontScale) {
            MessageBubbleRaw(
                message = case.message(),
                replyMessages = quoted?.let { persistentMapOf(quotedId to it) } ?: persistentMapOf(),
                decryptedFiles = persistentMapOf(),
                sentByYou = case.sent,
                onLongClick = {},
                onMediaClick = {},
                onClickMessageId = {},
                onClickReply = {},
                sharedTransitionScope = null,
                animatedVisibilityScope = null,
                downloadingFiles = emptySet(),
                authorName = authorName,
                clusterPosition = cluster,
                showVoiceNoteSender = showVoiceNoteSender,
                uploadStatus = uploadStatus,
            )
        }
    }

    private fun ComposeUiTest.boundsOf(tag: String): DpRect =
        onNodeWithTag(tag).getUnclippedBoundsInRoot()

    // The reply preview is clickable, so its children are merged away in the default tree.
    private fun ComposeUiTest.quoteTextBounds(): DpRect =
        onNodeWithTag(ChatBubbleTestTags.REPLY_QUOTE_TEXT, useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

    // The label AudioPlayerWidget stamps on the sender avatar, so the geometry assertions
    // below can't pass vacuously on a bubble that never drew one.
    private fun ComposeUiTest.avatarExists(): Boolean =
        onAllNodesWithContentDescription("Voice note from Alice").fetchSemanticsNodes().size == 1

    private fun ComposeUiTest.exists(tag: String): Boolean =
        onNodeWithTag(tag).let { runCatching { it.getUnclippedBoundsInRoot() }.isSuccess }

    private fun approx(a: Float, b: Float) = kotlin.math.abs(a - b) <= tol

    // ---- tests ------------------------------------------------------------

    /**
     * Full-bleed galleries. For every 2/3/4-image gallery that sits above a
     * caption the images run EDGE-TO-EDGE to the bubble — no blue strip beside them —
     * while the caption below keeps its own 12dp inset (the messenger convention,
     * matching this app's media-only bubbles):
     *  - media.left == bubble.left and media.right == bubble.right (full-bleed, no gap), and
     *  - the caption is inset from the bubble's left edge (not flush with the media), and
     *  - the caption stays within the bubble.
     *
     * On the pre-fix code the gallery was pinned to a fixed album width and inset 12dp to
     * line up with the caption, leaving the strip the user reported; the edge-to-edge
     * checks below fail on that layout and pass once the media inset is removed.
     */
    @Test
    fun galleryWithCaption_mediaFullBleed_captionInset() = runComposeUiTest {
        val cases = buildList {
            for (sent in listOf(true, false))
                for (images in listOf(2, 3, 4))
                    for (cap in listOf(Caption.SHORT, Caption.LONG, Caption.BLOCK))
                        add(Case("${images}img/${cap}/${if (sent) "sent" else "recv"}", sent, images, cap))
            // reply above a captioned gallery must not disturb the full-bleed media
            add(Case("2img/LONG/sent+reply", true, 2, Caption.LONG, reply = true))
            add(Case("3img/BLOCK/recv+reply", false, 3, Caption.BLOCK, reply = true))
        }
        val failures = mutableListOf<String>()
        for (case in cases) {
            render(case)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            val caption = boundsOf(ChatBubbleTestTags.CAPTION)

            fun check(cond: Boolean, why: String) { if (!cond) failures += "[${case.name}] $why" }

            // Full-bleed: the gallery reaches BOTH bubble edges — this is the "no strip
            // beside the images" the fix restores.
            check(approx(media.left.value, bubble.left.value),
                "media.left=${media.left.value} != bubble.left=${bubble.left.value} (left strip)")
            check(approx(media.right.value, bubble.right.value),
                "media.right=${media.right.value} != bubble.right=${bubble.right.value} (right strip)")
            // The caption is inset from the bubble edge (not flush with the full-bleed media).
            check(caption.left.value > bubble.left.value + tol,
                "caption should be inset from bubble edge: caption.left=${caption.left.value} bubble.left=${bubble.left.value}")
            // Caption stays within the bubble.
            check(caption.left.value >= bubble.left.value - tol && caption.right.value <= bubble.right.value + tol,
                "caption overflows bubble")
        }
        assertTrue(failures.isEmpty(), "gallery full-bleed invariant failures:\n" + failures.joinToString("\n"))
    }

    @Test
    fun galleryWithCaption_fillsBubbleUpToCap() = runComposeUiTest {
        val cap = Dimens.MediaBubble.galleryMaxWidth.value
        val failures = mutableListOf<String>()
        for (width in listOf(phoneWidth, columnWidth, 700.dp, 1000.dp))
            for (sent in listOf(true, false))
                for (images in listOf(2, 4, 7))
                    for (caption in listOf(Caption.SHORT, Caption.LONG, Caption.BLOCK)) {
                        val name = "${images}img/$caption/${if (sent) "sent" else "recv"}@${width.value}"
                        val expected = minOf(width.value, cap)
                        render(
                            Case(name, sent, images, caption),
                            authorName = if (sent) null else "Alice Wonderland",
                            width = width,
                        )
                        val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
                        val media = boundsOf(ChatBubbleTestTags.MEDIA)
                        val mediaWidth = media.right.value - media.left.value
                        val bubbleWidth = bubble.right.value - bubble.left.value
                        val captionRight = boundsOf(ChatBubbleTestTags.CAPTION).right.value
                        if (!approx(mediaWidth, expected)) failures += "[$name] media=$mediaWidth != $expected"
                        if (!approx(bubbleWidth, mediaWidth)) failures += "[$name] bubble=$bubbleWidth != media=$mediaWidth"
                        if (captionRight > media.right.value + tol) failures += "[$name] caption.right=$captionRight past media"
                    }
        render(Case("1img/LONG", false, 1, Caption.LONG), authorName = "Alice Wonderland")
        val single = boundsOf(ChatBubbleTestTags.MEDIA).let { it.right.value - it.left.value }
        if (!approx(single, columnWidth.value)) failures += "[1img/LONG] media=$single != ${columnWidth.value}"
        assertTrue(failures.isEmpty(), "captioned gallery width failures:\n" + failures.joinToString("\n"))
    }

    /**
     * Consistent edge inset: the gallery's left offset from the bubble edge is the SAME
     * across every gallery+caption case — now 0 (full-bleed), and crucially not a
     * per-image-count value. Guards against a count-dependent album offset creeping back.
     */
    @Test
    fun galleryWithCaption_consistentEdgeInset() = runComposeUiTest {
        val insets = mutableListOf<Pair<String, Float>>()
        for (images in listOf(2, 3, 4)) for (cap in listOf(Caption.SHORT, Caption.LONG, Caption.BLOCK)) {
            val case = Case("${images}img/$cap", true, images, cap)
            render(case)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            insets += case.name to (media.left.value - bubble.left.value)
        }
        val distinct = insets.map { kotlin.math.round(it.second) }.distinct()
        assertTrue(distinct.size == 1, "gallery edge inset must be constant, got: $insets")
    }

    /**
     * Regression guard: a SINGLE image + caption is UNCHANGED — the image stays
     * edge-to-edge (spans the full bubble width, not inset like a gallery), and the
     * bubble hugs it. The fix must not touch this path.
     */
    @Test
    fun singleImageWithCaption_unchanged_edgeToEdge() = runComposeUiTest {
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false)) for (cap in listOf(Caption.LONG, Caption.BLOCK)) {
            val case = Case("1img/$cap/${if (sent) "sent" else "recv"}", sent, 1, cap)
            render(case)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            if (!approx(media.left.value, bubble.left.value))
                failures += "[${case.name}] single image should be edge-to-edge: media.left=${media.left.value} bubble.left=${bubble.left.value}"
            if (!approx(media.right.value, bubble.right.value))
                failures += "[${case.name}] single image should span bubble width: media.right=${media.right.value} bubble.right=${bubble.right.value}"
        }
        assertTrue(failures.isEmpty(), "single-image invariant failures:\n" + failures.joinToString("\n"))
    }

    /**
     * A single image + caption, for every aspect ratio, must:
     *  1. leave no bubble-background strip beside the image (media edges == bubble edges),
     *  2. never collapse below Signal's 240dp captioned-image floor (char-per-line risk), and
     *  3. not shrink a naturally-wide image (landscape / panorama) down to that floor.
     *
     * 240dp is a floor for narrow images, not a hard cap.
     */
    @Test
    fun singleImageWithCaption_noGap_everyAspectRatio() = runComposeUiTest {
        val captionedMinWidth = Dimens.MediaBubble.minWidthWithContent.value
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false))
            for (aspect in Aspect.entries)
                for (cap in listOf(Caption.SHORT, Caption.LONG, Caption.BLOCK)) {
                    val case = Case(
                        name = "1img/$aspect/$cap/${if (sent) "sent" else "recv"}",
                        sent = sent, images = 1, caption = cap, aspect = aspect,
                    )
                    render(case)
                    val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
                    val media = boundsOf(ChatBubbleTestTags.MEDIA)

                    if (!approx(media.left.value, bubble.left.value))
                        failures += "[${case.name}] left strip: media.left=${media.left.value} bubble.left=${bubble.left.value}"
                    if (!approx(media.right.value, bubble.right.value))
                        failures += "[${case.name}] right strip beside image: media.right=${media.right.value} bubble.right=${bubble.right.value}"
                    val mediaWidth = media.right.value - media.left.value
                    if (mediaWidth < captionedMinWidth - tol)
                        failures += "[${case.name}] captioned image collapsed (char-per-line risk): media.width=$mediaWidth < $captionedMinWidth"
                    // A naturally-wide image must keep its width, not shrink to the floor.
                    if ((aspect == Aspect.LANDSCAPE || aspect == Aspect.PANORAMA) &&
                        mediaWidth <= captionedMinWidth + tol
                    )
                        failures += "[${case.name}] wide image was shrunk to the 240dp floor: media.width=$mediaWidth"
                }
        assertTrue(
            failures.isEmpty(),
            "single-image no-gap invariant failed for these aspect ratios:\n" + failures.joinToString("\n"),
        )
    }

    /**
     * A group message with a wide sender name must not widen a captioned image's bubble past
     * the image. The name ellipsizes to the media width (maxLines=1) so the bubble hugs the
     * image; post-fix media.right == bubble.right.
     */
    @Test
    fun singleImageWithCaption_wideAuthorName_noGap() = runComposeUiTest {
        val longName = "Shelly Seifert Silberberg Von Habsburg Longname"
        val failures = mutableListOf<String>()
        for (aspect in listOf(Aspect.TALL_STRIP, Aspect.TALL_PORTRAIT, Aspect.PORTRAIT)) {
            val case = Case(
                name = "1img/$aspect/name", sent = false, images = 1,
                caption = Caption.LONG, aspect = aspect,
            )
            render(case, authorName = longName)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            if (!approx(media.right.value, bubble.right.value))
                failures += "[${case.name}] wide sender name left a gap beside the image: " +
                    "media.right=${media.right.value} bubble.right=${bubble.right.value}"
        }
        assertTrue(failures.isEmpty(), "wide-author-name gap failures:\n" + failures.joinToString("\n"))
    }

    /**
     * #1224: an image with a reply quote and NO caption hugs the image — reply, bubble and
     * image share one width, so no bubble background shows beside the photo.
     *
     * The reply-over-media Layout floored the media placeable (so the bubble and the reply too)
     * to the 240dp CAPTIONED-image min-width, but the image only fills that floor when a caption
     * is present: TALL_PORTRAIT's height-capped 144dp image sat in a 240dp bubble, leaving the
     * reported strip. Aspects at or above the floor are the unchanged control.
     */
    @Test
    fun imageWithReply_noCaption_bubbleHugsImage() = runComposeUiTest {
        // The reply quote's own horizontal insets: 6dp on the reply Row + 8dp on its Column.
        val replyQuoteInset = 14f
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false))
            for (aspect in listOf(
                Aspect.TALL_PORTRAIT, Aspect.PORTRAIT, Aspect.SQUARE, Aspect.LANDSCAPE, Aspect.PANORAMA,
            )) {
                val case = Case(
                    name = "1img/$aspect/reply/${if (sent) "sent" else "recv"}",
                    sent = sent, images = 1, caption = Caption.NONE, reply = true, aspect = aspect,
                )
                render(case)
                val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
                val media = boundsOf(ChatBubbleTestTags.MEDIA)
                val quote = quoteTextBounds()
                val mediaWidth = media.right.value - media.left.value
                val bubbleWidth = bubble.right.value - bubble.left.value

                if (!approx(mediaWidth, bubbleWidth))
                    failures += "[${case.name}] bubble is wider than the image (background strip): " +
                        "media.width=$mediaWidth bubble.width=$bubbleWidth"
                if (!approx(media.left.value, bubble.left.value))
                    failures += "[${case.name}] left strip: media.left=${media.left.value} bubble.left=${bubble.left.value}"
                if (!approx(media.right.value, bubble.right.value))
                    failures += "[${case.name}] right strip beside the image: " +
                        "media.right=${media.right.value} bubble.right=${bubble.right.value}"
                // The quote is measured at the media width, so its text can never reach past
                // the image's right edge less the reply's own inset.
                if (quote.right.value > media.right.value - replyQuoteInset + tol)
                    failures += "[${case.name}] reply quote overhangs the image: " +
                        "quote.right=${quote.right.value} media.right=${media.right.value}"
                // Only at TALL_PORTRAIT's width is the fixture quote (182dp intrinsic) wider than
                // the room it gets, so only there does its ellipsized text prove the exact clamp.
                if (aspect == Aspect.TALL_PORTRAIT &&
                    !approx(media.right.value - quote.right.value, replyQuoteInset)
                )
                    failures += "[${case.name}] reply quote does not fill the image width: " +
                        "quote.right=${quote.right.value} media.right=${media.right.value}"
            }
        assertTrue(failures.isEmpty(), "reply-over-media hug failures:\n" + failures.joinToString("\n"))
    }

    /**
     * Regression guard: media-only bubbles (no caption, any image count) are UNCHANGED —
     * the media fills the whole bubble, no inset, no gap.
     */
    @Test
    fun mediaOnly_unchanged_mediaFillsBubble() = runComposeUiTest {
        val failures = mutableListOf<String>()
        for (images in listOf(1, 2, 3, 4)) {
            val case = Case("${images}img/media-only", true, images, Caption.NONE)
            render(case)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            if (exists(ChatBubbleTestTags.CAPTION))
                failures += "[${case.name}] media-only bubble unexpectedly has a caption"
            if (!approx(media.left.value, bubble.left.value) || !approx(media.right.value, bubble.right.value))
                failures += "[${case.name}] media should fill bubble: media=[${media.left.value},${media.right.value}] bubble=[${bubble.left.value},${bubble.right.value}]"
        }
        assertTrue(failures.isEmpty(), "media-only invariant failures:\n" + failures.joinToString("\n"))
    }

    /**
     * #1103: a single document (a .log — no thumbnail, non-media contentType) must render as a
     * compact file card that hugs its content, NOT stretched to a media-height box. The
     * regression (#1028/#1032, commit f3bee10eb) forced a fill-width document to
     * Dimens.MediaBubble.maxHeight (a tall grey void below the file row); the no-caption path
     * also floored it to minHeight. After the fix a document gets NO media height at all, so
     * the tagged media node is the ~72dp card (48dp icon + 12dp padding ×2) — well under the
     * 100dp media floor. Covers no-caption, inline-caption, and block-caption paths.
     */
    @Test
    fun singleDocument_compactCard_noMediaVoid() = runComposeUiTest {
        val floor = Dimens.MediaBubble.minHeight.value
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false))
            for (cap in listOf(Caption.NONE, Caption.SHORT, Caption.BLOCK)) {
                render(Case("file/$cap/${if (sent) "sent" else "recv"}", sent, images = 0, caption = cap, document = true))
                val media = boundsOf(ChatBubbleTestTags.MEDIA)
                val h = media.bottom.value - media.top.value
                // Strictly below the media floor proves the doc dropped BOTH the maxHeight fill
                // (caption path) and the heightIn(min) floor (no-caption path) — i.e. no void.
                if (h >= floor - tol)
                    failures += "[file/$cap/${if (sent) "sent" else "recv"}] document got media height=$h (>= minHeight=$floor); expected a compact file card"
            }
        assertTrue(failures.isEmpty(), "document compact-card failures:\n" + failures.joinToString("\n"))
    }

    @Test
    fun uploadingDocument_progressBesideName_notOverIt() = runComposeUiTest {
        val name = "tikli-marketing-kit-final-version-for-the-launch.zip"
        val failures = mutableListOf<String>()
        for (dir in LayoutDirection.entries)
            for (width in listOf(phoneWidth, desktopWidth)) {
                val label = "$dir/${width.value}"
                render(
                    Case(label, sent = true, images = 0, caption = Caption.NONE, document = true, documentName = name),
                    width = width,
                    uploadStatus = UploadStatus.Uploading(progress = 0.61f),
                    layoutDirection = dir,
                )
                val nameBounds = onNodeWithText(name, useUnmergedTree = true).getUnclippedBoundsInRoot()
                val rings = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                if (rings.isEmpty()) failures += "[$label] no upload progress shown"
                for (ring in rings) {
                    val r = with(density) { ring.boundsInRoot.let { DpRect(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp()) } }
                    if (r.left.value < nameBounds.right.value - tol && nameBounds.left.value < r.right.value - tol)
                        failures += "[$label] progress ring x=${r.left}..${r.right} overlaps the name x=${nameBounds.left}..${nameBounds.right}"
                }
                if (onAllNodesWithText("Uploading… 61%", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
                    failures += "[$label] no \"Uploading… 61%\" label"
            }
        assertTrue(failures.isEmpty(), "uploading document failures:\n" + failures.joinToString("\n"))
    }

    @Test
    fun singleDocument_cappedOnWideDesktop_unchangedOnPhone() = runComposeUiTest {
        val cap = Dimens.MediaBubble.documentMaxWidth.value
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false))
            for (caption in listOf(Caption.NONE, Caption.SHORT))
                for (width in listOf(desktopWidth, phoneWidth)) {
                    val name = "file/$caption/${if (sent) "sent" else "recv"}/${width.value}"
                    render(Case(name, sent, images = 0, caption = caption, document = true), width = width)
                    val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
                    val media = boundsOf(ChatBubbleTestTags.MEDIA)
                    val mediaWidth = media.right.value - media.left.value
                    val bubbleWidth = bubble.right.value - bubble.left.value
                    val expected = minOf(cap, width.value)
                    if (!approx(mediaWidth, expected))
                        failures += "[$name] file card is ${mediaWidth}dp, expected ${expected}dp"
                    if (bubbleWidth > expected + tol)
                        failures += "[$name] bubble behind the file card is ${bubbleWidth}dp, expected <= ${expected}dp"
                }
        assertTrue(failures.isEmpty(), "document width failures:\n" + failures.joinToString("\n"))
    }

    /**
     * A short text bubble hugs its text.
     *
     * With the footer shown there is exactly ONE 8dp gap between the text and the tucked
     * timestamp — the width formula used to add an 8dp gap on top of the info Row's own
     * `start = 8.dp` padding — plus the usual 12dp trailing inset.
     *
     * With the footer hidden (a non-terminal cluster bubble) the empty info Row must reserve
     * nothing: the bubble is the text plus its 12dp side insets. It used to reserve the full
     * 28dp strip for an empty Row, i.e. 16dp more than the inset it needs.
     */
    @Test
    fun textBubble_hugsText_singleGapBeforeTimestamp() = runComposeUiTest {
        val inset = 12f
        val gap = 8f
        val failures = mutableListOf<String>()

        for (sent in listOf(true, false)) {
            val who = if (sent) "sent" else "recv"
            render(Case("text/$who", sent, 0, Caption.SHORT), cluster = MessageClusterPosition.END)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val caption = boundsOf(ChatBubbleTestTags.CAPTION)
            val timestamp = boundsOf(ChatBubbleTestTags.TIMESTAMP)

            if (!approx(timestamp.left.value - caption.right.value, gap))
                failures += "[$who] gap before the tucked timestamp is " +
                    "${timestamp.left.value - caption.right.value}dp, expected ${gap}dp"
            // Only on a received bubble is the timestamp the last footer child; a sent one
            // trails a 4dp spacer + delivery ticks.
            if (!sent && !approx(bubble.right.value - timestamp.right.value, inset))
                failures += "[$who] trailing inset is " +
                    "${bubble.right.value - timestamp.right.value}dp, expected ${inset}dp"
        }

        // Footer hidden: no timestamp, and nothing reserved for it.
        render(Case("text/mid", false, 0, Caption.SHORT), cluster = MessageClusterPosition.MIDDLE)
        val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
        val caption = boundsOf(ChatBubbleTestTags.CAPTION)
        if (exists(ChatBubbleTestTags.TIMESTAMP))
            failures += "[mid] a non-terminal cluster bubble must not render a timestamp"
        val bubbleWidth = bubble.right.value - bubble.left.value
        val hugWidth = (caption.right.value - caption.left.value) + 2 * inset
        if (!approx(bubbleWidth, hugWidth))
            failures += "[mid] footerless bubble is ${bubbleWidth}dp wide, expected ${hugWidth}dp " +
                "(text + 2x${inset}dp inset)"

        assertTrue(failures.isEmpty(), "bubble text-hug failures:\n" + failures.joinToString("\n"))
    }

    /**
     * A reply quote is measured at an exact width taken from the bubble, and it fills whatever
     * it is given — so if the reply's own text is all that sizes the bubble, a three-character
     * reply squeezes the quote to a sliver. The quoted content must get a vote: the same quote
     * must render at the same width under a short reply as under a long one, while the bubble
     * stays inside the column.
     */
    @Test
    fun replyQuote_notCrushedByShortReplyText() = runComposeUiTest {
        render(Case("reply/long", sent = false, images = 0, caption = Caption.LONG, reply = true))
        val roomy = quoteTextBounds()
        val roomyWidth = roomy.right.value - roomy.left.value

        render(Case("reply/tiny", sent = false, images = 0, caption = Caption.TINY, reply = true))
        val tight = quoteTextBounds()
        val tightWidth = tight.right.value - tight.left.value
        val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
        val bubbleWidth = bubble.right.value - bubble.left.value

        val failures = mutableListOf<String>()
        if (!approx(tightWidth, roomyWidth))
            failures += "quote crushed under a short reply: ${tightWidth}dp vs ${roomyWidth}dp " +
                "with a long reply"
        if (bubbleWidth > columnWidth.value + tol)
            failures += "quote pushed the bubble past the column: ${bubbleWidth}dp > ${columnWidth.value}dp"

        // A quote of a media message renders a thumbnail, which is SubcomposeLayout-backed —
        // intrinsics are not supported on those, so this proves the width vote never asks one.
        render(
            Case("reply/thumb", sent = false, images = 0, caption = Caption.TINY, reply = true),
            quoted = Case("quoted", sent = false, images = 1, caption = Caption.SHORT).message(),
        )
        // The 40dp thumb + its 4dp padding must show up in the width — that is what proves the
        // image node really is in the tree, so the case above is not vacuous.
        val thumbBubble = boundsOf(ChatBubbleTestTags.BUBBLE)
        val thumbWidth = (thumbBubble.right.value - thumbBubble.left.value) - bubbleWidth
        if (!approx(thumbWidth, 44f))
            failures += "quote thumbnail added ${thumbWidth}dp to the bubble, expected 44dp"

        assertTrue(failures.isEmpty(), "reply-quote width failures:\n" + failures.joinToString("\n"))
    }

    /**
     * The sender name in a group message sits 4dp above the text — its own bottom padding —
     * instead of that 4dp plus the text row's 12dp top inset. Without a name the text keeps
     * its 12dp inset from the bubble edge, and with media above it the 12dp stays too.
     */
    @Test
    fun authorName_tightGapAboveText() = runComposeUiTest {
        val name = "Alice Author"
        val failures = mutableListOf<String>()

        render(Case("author", sent = false, images = 0, caption = Caption.SHORT), authorName = name)
        val author = onNodeWithText(name).getUnclippedBoundsInRoot()
        var caption = boundsOf(ChatBubbleTestTags.CAPTION)
        if (!approx(caption.top.value - author.bottom.value, 4f))
            failures += "author -> text gap is ${caption.top.value - author.bottom.value}dp, expected 4dp"
        // The tucked timestamp is placed off the text's own top inset, so collapsing that
        // inset must not drag it away from the last line.
        val tuckedWithAuthor =
            boundsOf(ChatBubbleTestTags.TIMESTAMP).bottom.value - caption.bottom.value

        render(Case("no-author", sent = false, images = 0, caption = Caption.SHORT))
        val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
        caption = boundsOf(ChatBubbleTestTags.CAPTION)
        if (!approx(caption.top.value - bubble.top.value, 12f))
            failures += "without an author the text inset is " +
                "${caption.top.value - bubble.top.value}dp, expected 12dp"
        val tucked = boundsOf(ChatBubbleTestTags.TIMESTAMP).bottom.value - caption.bottom.value
        if (!approx(tuckedWithAuthor, tucked))
            failures += "tucked timestamp sits ${tuckedWithAuthor}dp below the text with an " +
                "author but ${tucked}dp without"

        render(Case("author+img", sent = false, images = 1, caption = Caption.SHORT), authorName = name)
        val media = boundsOf(ChatBubbleTestTags.MEDIA)
        caption = boundsOf(ChatBubbleTestTags.CAPTION)
        if (!approx(caption.top.value - media.bottom.value, 12f))
            failures += "media -> text gap is ${caption.top.value - media.bottom.value}dp, expected 12dp"

        assertTrue(failures.isEmpty(), "author gap failures:\n" + failures.joinToString("\n"))
    }

    /**
     * A voice note has no intrinsic width — AudioPlayerWidget's inner row fills whatever it is
     * handed — and nothing between the bubble Row and the player lowered maxWidth, so on a
     * maximised desktop pane the bubble stretched to nearly the full pane. It is now capped at
     * [Dimens.MediaBubble.audioMaxWidth], the same 240..320dp band the location card uses, and
     * the bubble background is capped with it.
     */
    @Test
    fun voiceNote_cappedOnWideDesktopWindow() = runComposeUiTest {
        val cap = Dimens.MediaBubble.audioMaxWidth.value
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false)) {
            val who = if (sent) "sent" else "recv"
            render(
                Case("audio/$who", sent, images = 0, caption = Caption.NONE, audio = true),
                width = desktopWidth,
            )
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            val mediaWidth = media.right.value - media.left.value
            val bubbleWidth = bubble.right.value - bubble.left.value

            if (mediaWidth > cap + tol)
                failures += "[$who] voice note is ${mediaWidth}dp wide in a " +
                    "${desktopWidth.value}dp column, cap is ${cap}dp"
            // The bubble background must be capped with the player, not left stretched behind it.
            if (bubbleWidth > cap + tol)
                failures += "[$who] bubble behind the voice note is ${bubbleWidth}dp wide, " +
                    "cap is ${cap}dp"
            // The cap is what binds here — a collapsed player would pass the checks above.
            if (mediaWidth < cap - tol)
                failures += "[$who] voice note collapsed to ${mediaWidth}dp, expected the ${cap}dp cap"
        }
        assertTrue(failures.isEmpty(), "voice-note desktop cap failures:\n" + failures.joinToString("\n"))
    }

    /**
     * Regression guard: at phone width the cap is inert. The bubble gets less than
     * [Dimens.MediaBubble.audioMaxWidth] there, so the voice note still fills it edge-to-edge
     * exactly as before — neither shrunk to the cap nor pushed past the column by the
     * [Dimens.MediaBubble.audioMinWidth] floor.
     */
    @Test
    fun voiceNote_unchangedAtPhoneWidth() = runComposeUiTest {
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false)) {
            val who = if (sent) "sent" else "recv"
            render(
                Case("audio/$who", sent, images = 0, caption = Caption.NONE, audio = true),
                width = phoneWidth,
            )
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            val mediaWidth = media.right.value - media.left.value

            if (!approx(mediaWidth, phoneWidth.value))
                failures += "[$who] voice note is ${mediaWidth}dp at a ${phoneWidth.value}dp " +
                    "phone width; the cap must not bite here"
            if (!approx(media.left.value, bubble.left.value) ||
                !approx(media.right.value, bubble.right.value)
            )
                failures += "[$who] voice note no longer fills its bubble: " +
                    "media=[${media.left.value},${media.right.value}] " +
                    "bubble=[${bubble.left.value},${bubble.right.value}]"
            if (bubble.right.value > phoneWidth.value + tol)
                failures += "[$who] the min-width floor pushed the bubble past the column: " +
                    "bubble.right=${bubble.right.value} > ${phoneWidth.value}"
        }
        assertTrue(failures.isEmpty(), "voice-note phone-width failures:\n" + failures.joinToString("\n"))
    }

    /**
     * The group sender avatar rides inside the voice-note bubble ahead of the play button. It
     * must buy its width out of the waveform, never out of the bubble: the desktop cap still
     * binds and the row is no taller than without it (the 28dp avatar fits inside the 40dp
     * waveform band the duration column already sits in).
     */
    @Test
    fun voiceNote_senderAvatarKeepsCapAndHeight() = runComposeUiTest {
        val cap = Dimens.MediaBubble.audioMaxWidth.value
        val failures = mutableListOf<String>()
        val case = Case("audio/recv", sent = false, images = 0, caption = Caption.NONE, audio = true)

        for (width in listOf(desktopWidth, phoneWidth)) {
            render(case, width = width)
            val plain = boundsOf(ChatBubbleTestTags.MEDIA)
            val plainWidth = plain.right.value - plain.left.value
            val plainHeight = plain.bottom.value - plain.top.value
            if (avatarExists()) failures += "[at ${width.value}dp] an avatar was drawn without the flag"

            render(case, width = width, showVoiceNoteSender = true)
            if (!avatarExists()) failures += "[at ${width.value}dp] the sender avatar was not drawn"
            val withAvatar = boundsOf(ChatBubbleTestTags.MEDIA)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val avatarWidth = withAvatar.right.value - withAvatar.left.value
            val avatarHeight = withAvatar.bottom.value - withAvatar.top.value

            val at = "at ${width.value}dp"
            if (avatarWidth > cap + tol)
                failures += "[$at] voice note with a sender avatar is ${avatarWidth}dp, cap is ${cap}dp"
            if (bubble.right.value - bubble.left.value > cap + tol)
                failures += "[$at] bubble behind the avatared voice note is " +
                    "${bubble.right.value - bubble.left.value}dp, cap is ${cap}dp"
            if (!approx(avatarWidth, plainWidth))
                failures += "[$at] the avatar changed the bubble width: " +
                    "${plainWidth}dp -> ${avatarWidth}dp"
            if (!approx(avatarHeight, plainHeight))
                failures += "[$at] the avatar changed the bubble height: " +
                    "${plainHeight}dp -> ${avatarHeight}dp"
        }

        // A note you sent has no originalAuthor, so the flag alone must not draw anything.
        val sentCase = Case("audio/sent", sent = true, images = 0, caption = Caption.NONE, audio = true)
        render(sentCase, width = desktopWidth)
        val sentPlain = boundsOf(ChatBubbleTestTags.MEDIA)
        render(sentCase, width = desktopWidth, showVoiceNoteSender = true)
        val sentFlagged = boundsOf(ChatBubbleTestTags.MEDIA)
        if (!approx(
                sentFlagged.bottom.value - sentFlagged.top.value,
                sentPlain.bottom.value - sentPlain.top.value,
            )
        )
            failures += "[sent] the flag altered an outgoing voice note"

        assertTrue(
            failures.isEmpty(),
            "voice-note sender-avatar failures:\n" + failures.joinToString("\n"),
        )
    }

    @Test
    fun linkPreview_blockCaption_cappedAtLinkPreviewMaxWidth_onDesktop() = runComposeUiTest {
        val cap = Dimens.MediaBubble.linkPreviewMaxWidth.value
        val failures = mutableListOf<String>()
        for (width in listOf(desktopWidth, phoneWidth)) {
            val case = Case("link/${width.value}", sent = false, images = 0, caption = Caption.BLOCK, linkPreview = true)
            // Preparing makes the card use AsyncImage, which carries the title as its description without a drive fetch.
            render(case, width = width, uploadStatus = UploadStatus.Preparing)
            val image = onNodeWithContentDescription(linkTitle, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            val imageWidth = image.right.value - image.left.value
            val imageHeight = image.bottom.value - image.top.value
            val bubbleWidth = bubble.right.value - bubble.left.value
            if (bubbleWidth > cap + tol)
                failures += "[${case.name}] bubble is ${bubbleWidth}dp wide, cap is ${cap}dp"
            if (!approx(imageHeight, minOf(imageWidth / 2f, 180f)))
                failures += "[${case.name}] image is ${imageWidth}x${imageHeight}dp, expected 2:1 up to 180dp tall"
        }
        assertTrue(failures.isEmpty(), "link preview block-caption failures:\n" + failures.joinToString("\n"))
    }

    /**
     * A voice note or file card is not a photo: its time sits in a row below the card, never on
     * the card under the photo scrim, where it greyed the card and covered the download button.
     * A photo keeps the time on the image.
     */
    @Test
    fun cardTimestamp_belowCard_photoTimestamp_onImage() = runComposeUiTest {
        val failures = mutableListOf<String>()
        for (sent in listOf(true, false)) for (reply in listOf(false, true)) {
            val who = (if (sent) "sent" else "recv") + if (reply) "+reply" else ""
            val cards = listOf(
                Case("audio/$who", sent, images = 0, caption = Caption.NONE, reply = reply, audio = true),
                Case("doc/$who", sent, images = 0, caption = Caption.NONE, reply = reply, document = true),
            )
            for (case in cards) {
                render(case, width = phoneWidth)
                val media = boundsOf(ChatBubbleTestTags.MEDIA)
                val time = boundsOf(ChatBubbleTestTags.TIMESTAMP)
                val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
                if (time.top.value < media.bottom.value - tol)
                    failures += "[${case.name}] time top ${time.top.value}dp overlaps the card (bottom ${media.bottom.value}dp)"
                if (time.bottom.value > bubble.bottom.value + tol)
                    failures += "[${case.name}] time bottom ${time.bottom.value}dp is outside the bubble (${bubble.bottom.value}dp)"
                if (time.right.value > bubble.right.value + tol || time.right.value < bubble.right.value - 16f)
                    failures += "[${case.name}] time is not at the bubble's end: ${time.right.value} vs ${bubble.right.value}"
            }
            val photo = Case("img/$who", sent, images = 1, caption = Caption.NONE, reply = reply)
            render(photo, width = phoneWidth)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            val time = boundsOf(ChatBubbleTestTags.TIMESTAMP)
            if (time.bottom.value > media.bottom.value + tol || time.top.value < media.top.value)
                failures += "[${photo.name}] photo time left the image: time=${time.top.value}..${time.bottom.value} " +
                    "media=${media.top.value}..${media.bottom.value}"
        }
        assertTrue(failures.isEmpty(), "card timestamp failures:\n" + failures.joinToString("\n"))
    }

    /** A label the card squeezes is shorter than its text scaled up from 1x: that is the clipping. */
    @Test
    fun voiceNote_uploadOverlay_fitsCard_atLargeFont() = runComposeUiTest {
        val failures = mutableListOf<String>()
        var labelHeightAt1x = 0f
        for (fontScale in listOf(1f, 1.5f, 2f)) {
            val case = Case("audio/$fontScale", sent = true, images = 0, caption = Caption.NONE, audio = true)
            render(case, width = phoneWidth, uploadStatus = UploadStatus.Preparing, fontScale = fontScale)
            val media = boundsOf(ChatBubbleTestTags.MEDIA)
            val label = onNodeWithText("Preparing\u2026", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val labelHeight = label.bottom.value - label.top.value
            if (fontScale == 1f) labelHeightAt1x = labelHeight
            if (labelHeight < labelHeightAt1x * fontScale - tol)
                failures += "[${case.name}] upload label squeezed to ${labelHeight}dp, needs ${labelHeightAt1x * fontScale}dp"
            if (label.bottom.value > media.bottom.value + tol)
                failures += "[${case.name}] upload label bottom ${label.bottom.value}dp is below the card (${media.bottom.value}dp)"
        }
        assertTrue(failures.isEmpty(), "voice note upload overlay failures:\n" + failures.joinToString("\n"))
    }

    /**
     * A text-only bubble (no media) renders with a caption and no media node — sanity
     * that the tags/harness behave at the 0-image corner of the matrix.
     */
    @Test
    fun textOnly_hasCaption_noMedia() = runComposeUiTest {
        for (cap in listOf(Caption.SHORT, Caption.LONG, Caption.BLOCK)) {
            render(Case("0img/$cap", true, 0, cap))
            assertTrue(exists(ChatBubbleTestTags.BUBBLE), "bubble missing for $cap")
            assertTrue(exists(ChatBubbleTestTags.CAPTION), "caption missing for $cap")
            assertTrue(!exists(ChatBubbleTestTags.MEDIA), "unexpected media for text-only $cap")
        }
    }

    @Test
    fun messageBubbleShape_aloneFullyRound_otherPositionsUnchanged() {
        val big = Dimens.Message.cornerRadius
        val small = Dimens.Message.cornerCollapseRadius
        for (sent in listOf(true, false)) {
            assertEquals(RoundedCornerShape(big), messageBubbleShape(sent, MessageClusterPosition.ALONE))
        }
        assertEquals(RoundedCornerShape(big, big, small, big), messageBubbleShape(true, MessageClusterPosition.START))
        assertEquals(RoundedCornerShape(big, small, small, big), messageBubbleShape(true, MessageClusterPosition.MIDDLE))
        assertEquals(RoundedCornerShape(big, small, big, big), messageBubbleShape(true, MessageClusterPosition.END))
        assertEquals(RoundedCornerShape(big, big, big, small), messageBubbleShape(false, MessageClusterPosition.START))
        assertEquals(RoundedCornerShape(small, big, big, small), messageBubbleShape(false, MessageClusterPosition.MIDDLE))
        assertEquals(RoundedCornerShape(small, big, big, big), messageBubbleShape(false, MessageClusterPosition.END))
    }

    @Test
    fun groupAvatar_bottomFlushWithBubble_withAndWithoutReaction() = runComposeUiTest {
        val failures = mutableListOf<String>()
        val base = Case("text/recv", sent = false, images = 0, caption = Caption.SHORT).message()
        val withReaction = base.copy(
            reactionPreview = ReactionSummary(
                reactions = mapOf("alice.example.com" to ReactionEntry(key = "x", count = 1, reactionContent = "x")),
            ),
        )
        for ((name, msg) in listOf("no reaction" to base, "reaction" to withReaction)) {
            setContent {
                Host {
                    ReceivedMessageBubble(
                        message = msg,
                        userDefaultReactions = persistentListOf(),
                        decryptedFiles = persistentMapOf(),
                        isGroupConversation = true,
                        clusterPosition = MessageClusterPosition.ALONE,
                        onDelete = {},
                        onMarkAsRead = {},
                        onMediaClick = {},
                        onClickMessageId = {},
                        onClickReply = {},
                        downloadingFiles = emptySet(),
                    )
                }
            }
            waitForIdle()
            val avatar = boundsOf(ChatBubbleTestTags.AVATAR)
            val bubble = boundsOf(ChatBubbleTestTags.BUBBLE)
            if (!approx(avatar.bottom.value, bubble.bottom.value))
                failures += "[$name] avatar bottom ${avatar.bottom.value}dp vs bubble bottom ${bubble.bottom.value}dp"
        }
        assertTrue(failures.isEmpty(), "avatar flush failures:\n" + failures.joinToString("\n"))
    }
}
