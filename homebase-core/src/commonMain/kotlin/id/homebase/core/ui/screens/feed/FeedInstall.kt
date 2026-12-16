package id.homebase.core.ui.screens.feed

import id.homebase.api.util.compareStringUuId
import id.homebase.api.youauth.TargetDriveAccessRequest
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.config.publicChannelLabeledDrive

/** Mounts Feed's drives its grant reads: one it can't read yet waits for the grant, whose run mounts it. */
internal suspend fun installFeed(unreadable: List<TargetDriveAccessRequest>, mount: suspend (LabeledDrive) -> Unit) {
    for (drive in listOf(feedLabeledDrive, publicChannelLabeledDrive)) {
        val reads = unreadable.none {
            compareStringUuId(it.alias, drive.drive.alias.toString()) && compareStringUuId(it.type, drive.drive.type.toString())
        }
        if (reads) mount(drive)
    }
}
