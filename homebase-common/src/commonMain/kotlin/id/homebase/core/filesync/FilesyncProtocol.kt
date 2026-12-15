package id.homebase.core.filesync

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.youauth.HomebaseApp
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid

/** The Filesync drive format: filesync's docs/spec/file-browser.md and docs/spec/node-schema-v1.md. */
object FilesyncProtocol {
    // Filesync's fixed ids (filesync app.rs); its desktop clients address the drive by them.
    val DriveAlias: Uuid = Uuid.parse("cfceb937-b868-496b-91cb-3402f18320f8")
    val DriveType: Uuid = Uuid.parse("5da48122-e946-487a-8b9d-589642f3c91d")
    val App = HomebaseApp("filesync", Uuid.parse("03ae1a49-cdae-483f-9da7-fedc0e8f20b9"), listOf(TargetDrive(DriveAlias, DriveType)))
    const val DriveSlug = "filesync"
    const val DriveTypeSlug = "filesync"
    const val CircleSlug = "filesync"

    const val FolderFileType = 7101
    const val FileFileType = 7102
    /** "Someone has files for you": kept on a person's own drive once they open what was shared, kept out of the tree. */
    const val MarkerFileType = 7103

    /** The circle granting drive Write, joined only by people a live Edit share reaches. */
    const val EditorsCircleSlug = "filesync-edit"

    /** Never stored: a node whose groupId is this is at the top level. */
    val RootNodeId: Uuid = Uuid.parse("2a1c0d55-8ad3-417e-a5d7-42c3d0baba0e")

    /** The top folder computers move a node into once its own folder is gone for good; told apart by id, never by name. */
    val RecoveredFilesNodeId: Uuid = Uuid.parse("fa4646cb-2df0-4f18-a3c6-1fc2b2f6ac4b")
    const val RecoveredFilesName = "Recovered files"

    /** The top folder holding one folder per computer's Desktop; told apart by id, never by name. */
    val DesktopsNodeId: Uuid = Uuid.parse("475d49e0-c0b4-4cbc-8090-2f2cb1e9dc69")

    const val PayloadKey = "sync_data"

    /** Recently deleted keeps an item this long after its removal; then any client deletes it for good. */
    val KeepDeleted: Duration = 30.days

    // filesync's update site (its RELEASING.md); latest/download/<version-free name> always resolves.
    const val DesktopReleasesUrl = "https://github.com/homebase-id/filesync-release-production/releases/latest"
}

/** The top folders a computer syncs in place from the OS's own, told apart by id (never by name), in the order they're listed. */
enum class FilesyncRoleFolder(val nodeId: Uuid) {
    Documents(Uuid.parse("0274575b-c2cf-4ac7-b39b-d56b2c121b75")),
    Pictures(Uuid.parse("c2c9af9b-4873-48d8-a8ff-4779802f038f")),
    Music(Uuid.parse("0f4cd8f9-a914-476d-86d0-b1d1a5215a85")),
    Videos(Uuid.parse("b133291b-9309-46c5-9bfd-ac6c81669049")),
    Downloads(Uuid.parse("5290e709-bc6d-4e12-827e-96d6dd006403"));

    companion object {
        fun of(nodeId: Uuid): FilesyncRoleFolder? = entries.firstOrNull { it.nodeId == nodeId }
    }
}
