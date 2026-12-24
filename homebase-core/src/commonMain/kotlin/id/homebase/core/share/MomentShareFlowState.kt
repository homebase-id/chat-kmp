package id.homebase.core.share

import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.chat.moments.MomentPicks
import id.homebase.chat.services.builder.AttachmentInput

/** Photos and videos shared from another app as a moment, held until the app can ask which chat they go to. */
class MomentShareFlowState(private val shares: ShareContentProcessor) : ShareDraft<AttachmentInput>(shares) {
    fun takePicks(): MomentPicks? = consume()?.let { (files, share) ->
        MomentPicks(
            contentTypes = files.map { it.contentType },
            description = share?.resolveMessageBody().orEmpty().truncateToCodePoints(MomentDescriptor.MAX_DESCRIPTION_CODEPOINTS),
            onClosed = { share?.let(shares::cleanup) },
        ) { files }
    }
}
