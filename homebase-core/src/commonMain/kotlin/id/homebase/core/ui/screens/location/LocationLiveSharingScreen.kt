package id.homebase.core.ui.screens.location

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.location_live_now
import id.homebase.resources.location_live_open_chats
import id.homebase.resources.location_live_stop
import id.homebase.resources.location_live_updated_ago
import id.homebase.resources.location_tile_live_off
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import id.homebase.core.ui.screens.settings.AppsContentMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.location.LIVE_SHARE_INDEFINITE
import id.homebase.core.ui.screens.location.livelocation.AGE_LABEL_AFTER_MS
import id.homebase.core.util.formatUntilTime
import id.homebase.core.widget.SettingsSectionHeader
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.live_location_age_minutes
import id.homebase.resources.location_dashboard_live_open
import id.homebase.resources.location_dashboard_live_section
import id.homebase.resources.location_dashboard_share_until
import id.homebase.resources.location_dashboard_share_until_stopped
import id.homebase.resources.location_dashboard_sharing_with
import id.homebase.resources.location_dashboard_sharing_with_you
import id.homebase.resources.location_dashboard_stop_confirm_body
import id.homebase.resources.location_dashboard_stop_confirm_title
import id.homebase.resources.location_dashboard_stop_everyone
import id.homebase.resources.location_dashboard_stop_one_cd
import id.homebase.resources.location_live_helper
import id.homebase.resources.menu_back
import id.homebase.resources.stop_sharing
import kotlin.time.Instant
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LocationLiveSharingScreen(
    viewModel: LocationViewModel,
    onNavigateBack: () -> Unit,
    onOpenLiveMap: () -> Unit,
    onOpenChats: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.string.location_dashboard_live_section)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .wrapContentWidth()
                .widthIn(max = AppsContentMaxWidth)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!uiState.liveSharingVisible) {
                LiveSharingEmpty(onOpenChats)
                return@Column
            }
            FilledTonalButton(
                onClick = onOpenLiveMap,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 56.dp),
            ) {
                Icon(Icons.Outlined.Map, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(MR.string.location_dashboard_live_open))
            }

            val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
            val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            val sectionEnter = expandVertically(spatial) + fadeIn(effects)
            val sectionExit = shrinkVertically(spatial) + fadeOut(effects)
            AnimatedVisibility(
                visible = uiState.incomingShares.isNotEmpty(),
                enter = sectionEnter,
                exit = sectionExit,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    SettingsSectionHeader(
                        title = stringResource(MR.string.location_dashboard_sharing_with_you),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                    uiState.incomingShares.forEachIndexed { index, row ->
                        key(row.odinId) {
                            IncomingShareRowItem(row, index, uiState.incomingShares.size, onOpenLiveMap)
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = uiState.outgoingShares.isNotEmpty(),
                enter = sectionEnter,
                exit = sectionExit,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    var confirmStopAll by remember { mutableStateOf(false) }
                    SettingsSectionHeader(
                        title = stringResource(MR.string.location_dashboard_sharing_with),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                    uiState.outgoingShares.forEachIndexed { index, row ->
                        key(row.odinId) {
                            OutgoingShareRowItem(
                                row = row,
                                index = index,
                                count = uiState.outgoingShares.size,
                                onStop = { viewModel.onAction(LocationUiAction.StopSharingWith(row.odinId)) },
                            )
                        }
                    }
                    if (uiState.outgoingShares.size > 1) {
                        TextButton(
                            onClick = { confirmStopAll = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            Text(text = stringResource(MR.string.location_dashboard_stop_everyone))
                        }
                    }
                    if (confirmStopAll) {
                        AlertDialog(
                            onDismissRequest = { confirmStopAll = false },
                            title = { Text(stringResource(MR.string.location_dashboard_stop_confirm_title)) },
                            text = { Text(stringResource(MR.string.location_dashboard_stop_confirm_body)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmStopAll = false
                                    viewModel.onAction(LocationUiAction.StopSharingWithEveryone)
                                }) { Text(stringResource(MR.string.stop_sharing)) }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmStopAll = false }) {
                                    Text(stringResource(MR.string.cancel))
                                }
                            },
                        )
                    }
                }
            }
            Text(
                text = stringResource(MR.string.location_live_helper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun LiveSharingEmpty(onOpenChats: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.ShareLocation,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(36.dp),
            )
        }
        Text(
            text = stringResource(MR.string.location_tile_live_off),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(MR.string.location_live_helper),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(onClick = onOpenChats, modifier = Modifier.padding(top = 8.dp)) {
            Text(stringResource(MR.string.location_live_open_chats))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OutgoingShareRowItem(
    row: OutgoingShareRow,
    index: Int,
    count: Int,
    onStop: () -> Unit,
) {
    SegmentedListItem(
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        leadingContent = {
            IdentityAvatar(odinId = OdinId(row.odinId), displayName = row.name, options = AvatarOptions(size = 40.dp))
        },
        supportingContent = {
            Text(
                if (row.untilMs == LIVE_SHARE_INDEFINITE) {
                    stringResource(MR.string.location_dashboard_share_until_stopped)
                } else {
                    stringResource(
                        MR.string.location_dashboard_share_until,
                        formatUntilTime(Instant.fromEpochMilliseconds(row.untilMs)),
                    )
                },
            )
        },
        trailingContent = {
            val stopDescription = stringResource(MR.string.location_dashboard_stop_one_cd, row.name)
            OutlinedButton(onClick = onStop, modifier = Modifier.semantics { contentDescription = stopDescription }) {
                Text(stringResource(MR.string.location_live_stop))
            }
        },
    ) {
        Text(row.name)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun IncomingShareRowItem(row: IncomingShareRow, index: Int, count: Int, onOpenLiveMap: () -> Unit) {
    val live = row.ageMs <= AGE_LABEL_AFTER_MS
    SegmentedListItem(
        onClick = onOpenLiveMap,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        leadingContent = {
            BadgedBox(badge = { if (live) Badge(containerColor = HomebaseTheme.extendedColors.liveSharing) }) {
                IdentityAvatar(odinId = OdinId(row.odinId), displayName = row.name, options = AvatarOptions(size = 40.dp))
            }
        },
        supportingContent = {
            Text(
                if (live) {
                    stringResource(MR.string.location_live_now)
                } else {
                    stringResource(MR.string.location_live_updated_ago, stringResource(MR.string.live_location_age_minutes, (row.ageMs / 60_000L).toInt()))
                },
            )
        },
        trailingContent = {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        },
    ) {
        Text(row.name)
    }
}
