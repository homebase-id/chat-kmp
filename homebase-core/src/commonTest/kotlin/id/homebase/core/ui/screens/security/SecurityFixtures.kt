package id.homebase.core.ui.screens.security

import id.homebase.api.client.security.RecoveryInfo
import id.homebase.api.client.security.RecoveryRisk
import id.homebase.api.client.security.RecoveryRiskLevel
import id.homebase.api.client.security.ShardPlayer
import id.homebase.api.client.security.ShardRequest
import id.homebase.api.client.security.TrustedPerson
import id.homebase.api.client.security.VerificationStatus
import id.homebase.api.common.OdinId
import id.homebase.core.security.Checked
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid

internal val FRODO = OdinId("frodo.dotyou.cloud")
internal val SAM = OdinId("sam.dotyou.cloud")

internal fun daysAgo(days: Int) = (Clock.System.now() - days.days).toEpochMilliseconds()

internal val healthyRecovery = RecoveryInfo(
    isConfigured = true,
    email = "frodo@example.com",
    emailLastVerified = daysAgo(3),
    status = VerificationStatus(passwordLastVerified = daysAgo(3), recoveryKeyLastVerified = daysAgo(3)),
    recoveryRisk = RecoveryRisk(
        isRecoverable = true,
        riskLevel = RecoveryRiskLevel.Low,
        players = listOf(TrustedPerson(ShardPlayer(SAM), isValid = true, isConnected = true)),
        healthLastChecked = daysAgo(1),
    ),
    hasRecoveryKeyBeenViewed = true,
)

internal val samsRequest = ShardRequest(Uuid.random(), SAM, created = daysAgo(2))

internal val healthySecurity = SecurityUiState(
    identity = FRODO,
    recovery = Checked.Answer(healthyRecovery),
    requests = Checked.Answer(emptyList()),
    monthlyReport = Checked.Answer(true),
)
