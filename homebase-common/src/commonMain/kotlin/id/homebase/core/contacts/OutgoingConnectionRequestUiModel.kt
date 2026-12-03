package id.homebase.core.contacts

import androidx.compose.runtime.Immutable
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc

@Immutable
data class OutgoingConnectionRequestUiModel(
    val message: String? = null,
    val introducerOdinId: OdinId? = null,
    val receivedTimestampMilliseconds: UnixTimeUtc,
    val recipientOdinId: OdinId,
    val recipientName: String,
)
