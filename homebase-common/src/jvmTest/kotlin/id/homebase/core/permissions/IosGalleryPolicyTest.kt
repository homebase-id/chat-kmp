package id.homebase.core.permissions

import kotlin.test.Test
import kotlin.test.assertEquals

class IosGalleryPolicyTest {
    @Test
    fun askingForTheWholeLibraryWithSomePhotosAllowedReportsItDeniedForGoodAndTheSomeGranted() {
        assertEquals(
            listOf(
                PermissionReport(PermissionType.GALLERY, PermissionStatus.DENIED, true),
                PermissionReport(PermissionType.GALLERY_LIMITED, PermissionStatus.GRANTED, true),
            ),
            iosGalleryReports(IosGalleryAnswer.Limited, PermissionType.GALLERY),
        )
    }

    @Test
    fun everyAnswerReportsUnderThePermissionAskedFor() {
        for (answer in IosGalleryAnswer.entries) {
            for (asked in listOf(PermissionType.GALLERY, PermissionType.GALLERY_LIMITED)) {
                assertEquals(asked, iosGalleryReports(answer, asked).first().permission, "$answer $asked")
            }
        }
    }

    @Test
    fun aNoIsForGoodBecauseIosNeverAsksAgain() {
        for (answer in listOf(IosGalleryAnswer.Denied, IosGalleryAnswer.Restricted)) {
            assertEquals(listOf(PermissionReport(PermissionType.GALLERY, PermissionStatus.DENIED, true)), iosGalleryReports(answer, PermissionType.GALLERY))
        }
    }
}
