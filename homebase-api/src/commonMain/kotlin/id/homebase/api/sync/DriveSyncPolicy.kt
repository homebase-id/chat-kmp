package id.homebase.api.sync

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.OdinDatabase
import kotlin.uuid.Uuid

/**
 * How one drive syncs otherwise than the rest.
 *
 * @param freshStart What to fetch with no cursor to go on from (a first sign-in, a database that doesn't outlive the
 *   app); null fetches the whole drive.
 * @param catchUp Files [FreshStart.first] got after installs were out: an install whose cursor predates them asks for
 *   them once, at its next sync.
 */
data class DriveSyncPolicy(
    val freshStart: FreshStart? = null,
    val catchUp: CatchUp? = null,
) {
    /** [doneKey] is the KeyValue row that says they have run; queries added later take a new one. */
    data class CatchUp(val doneKey: Uuid, val queries: List<FileQueryParams>)

    /**
     * [first] whole, then all of [neverLeftOut] since the starting point, then the newest changes of the drive, [maxFiles]
     * at most. Later syncs go on from the newest change received. Until the last answer is written nothing says it's done,
     * so one cut off starts over.
     *
     * @param startingPoint From the files of [first]: up to when the drive's changes are known elsewhere, by our server's
     *   clock; null when nothing says so.
     * @param stopsAtStartingPoint Whether the newest changes end there, or only at [maxFiles].
     * @param neverLeftOut What the newest changes may not cut off. Received a second time among those, which is harmless.
     * @param neverLeftOutSince How far back [neverLeftOut] goes without a starting point.
     * @param onNewestWritten In the transaction that writes the newest changes: every file changed at or after `completeSince`
     *   is here now, [UnixTimeUtc.ZeroTime] for all there are. `began` is when this attempt did, by this device's clock.
     */
    data class FreshStart(
        val first: FileQueryParams,
        val startingPoint: (List<HomebaseFile>) -> UnixTimeUtc?,
        val stopsAtStartingPoint: Boolean,
        val neverLeftOut: FileQueryParams,
        val neverLeftOutSince: UnixTimeUtc,
        val onNewestWritten: (db: OdinDatabase, completeSince: UnixTimeUtc, began: UnixTimeUtc) -> Unit,
        val maxFiles: Int = 1000,
    )
}
