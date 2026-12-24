package id.homebase.core.ui.screens.location.livelocation

import id.homebase.api.sync.database.BufferedLocationPoint

import id.homebase.api.common.OdinId

/**
 * A friend you're sharing with (or yourself), reduced to what the live map renders. [key] is stable
 * across store emissions (the OdinId domain, or "self") so each avatar composable instance — and its
 * Coil image load — survives position updates without reloading/flicker.
 */
data class LiveMarker(
    val key: String,
    val lat: Double,
    val lon: Double,
    /** Whose avatar to render (via IdentityAvatar); null only when own identity is unknown. */
    val odinId: OdinId?,
    val initials: String,
    /** Age of this position (now − receivedAt) in ms; drives the staleness label. */
    val ageMs: Long,
    val isSelf: Boolean = false,
    /**
     * De-overlap fan-out: markers sharing (near-)identical coordinates are spread around a small
     * circle so each stays visible. [clusterIndex] is this marker's slot in its co-located group of
     * [clusterSize]; size 1 = no spread.
     */
    val clusterIndex: Int = 0,
    val clusterSize: Int = 1,
)

data class LiveLocationUiState(
    val markers: List<LiveMarker> = emptyList(),
    val showMapTiles: Boolean = true,
    /** Where the owner's devices were last seen, to centre the map while no one is on it. */
    val emptyCenter: BufferedLocationPoint? = null,
)

/** A dot older than 2 minutes gets a small "Nm" age label beside it. Fresher dots show none. */
const val AGE_LABEL_AFTER_MS: Long = 2 * 60 * 1000L
