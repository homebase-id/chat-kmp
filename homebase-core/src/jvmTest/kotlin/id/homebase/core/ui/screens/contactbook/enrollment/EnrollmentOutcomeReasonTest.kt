package id.homebase.core.ui.screens.contactbook.enrollment

import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.connections.EnrollmentOutcomeKind
import id.homebase.resources.MR
import id.homebase.resources.circle_member_add_unreviewed_reason
import id.homebase.resources.enroll_outcome_already_member
import id.homebase.resources.enroll_outcome_enrolled
import id.homebase.resources.enroll_outcome_skipped
import id.homebase.resources.not_connected
import kotlin.test.Test
import kotlin.test.assertEquals

class EnrollmentOutcomeReasonTest {
    private fun skipped(code: OdinClientErrorCode?) = OutcomeUi("Merry", EnrollmentOutcomeKind.Skipped, code)

    @Test
    fun aSkipWithNoCodeSaysTheyAreAlreadyInTheCircle() {
        assertEquals(MR.string.enroll_outcome_already_member, skipped(null).reason())
        assertEquals(MR.string.enroll_outcome_already_member, skipped(OdinClientErrorCode.NoErrorCode).reason())
    }

    @Test
    fun aRefusedSkipSaysWhy() {
        assertEquals(MR.string.circle_member_add_unreviewed_reason, skipped(OdinClientErrorCode.ContactNotReviewed).reason())
        assertEquals(MR.string.not_connected, skipped(OdinClientErrorCode.NotAConnectedIdentity).reason())
        assertEquals(MR.string.enroll_outcome_skipped, skipped(OdinClientErrorCode.UnhandledScenario).reason())
    }

    @Test
    fun anAddIsStillAnAdd() {
        assertEquals(MR.string.enroll_outcome_enrolled, OutcomeUi("Merry", EnrollmentOutcomeKind.Enrolled).reason())
    }
}
