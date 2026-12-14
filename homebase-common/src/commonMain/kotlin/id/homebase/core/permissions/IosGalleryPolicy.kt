package id.homebase.core.permissions

internal enum class IosGalleryAnswer { Full, Limited, Denied, Restricted }

internal data class PermissionReport(val permission: PermissionType, val status: PermissionStatus, val deniedForGood: Boolean)

/** What asking for [asked] reports once iOS has answered; kept in commonMain so the JVM can test it. iOS never asks again. */
internal fun iosGalleryReports(answer: IosGalleryAnswer, asked: PermissionType): List<PermissionReport> = when (answer) {
    IosGalleryAnswer.Full -> listOf(PermissionReport(asked, PermissionStatus.GRANTED, false))
    IosGalleryAnswer.Limited -> listOfNotNull(
        PermissionReport(asked, PermissionStatus.DENIED, true).takeIf { asked != PermissionType.GALLERY_LIMITED },
        PermissionReport(PermissionType.GALLERY_LIMITED, PermissionStatus.GRANTED, true),
    )
    IosGalleryAnswer.Denied, IosGalleryAnswer.Restricted -> listOf(PermissionReport(asked, PermissionStatus.DENIED, true))
}
