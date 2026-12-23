package id.homebase.core.ui.screens.location

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.createconversation.ContactItem
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.ui.screens.contactbook.CircleAddFailureReason
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.StyledSearchTextField
import id.homebase.resources.MR
import id.homebase.resources.chat_new_conversation_search_placeholder
import id.homebase.resources.chat_search_result_empty
import id.homebase.resources.circle_member_add_drive_access_denied
import id.homebase.resources.circle_member_add_generic_failed
import id.homebase.resources.circle_member_add_unreviewed_reason
import id.homebase.resources.location_emergency_add_sign_in_first
import id.homebase.resources.contacts
import id.homebase.resources.location_emergency_add_already_member
import id.homebase.resources.location_emergency_add_none_eligible
import id.homebase.resources.location_emergency_add_succeeded
import id.homebase.resources.location_emergency_add_title
import id.homebase.resources.location_emergency_add_unreviewed_reason
import id.homebase.resources.menu_back
import id.homebase.resources.remove
import id.homebase.core.ui.screens.contactbook.isReviewed
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
fun EmergencyContactPickerScreen(
    viewModel: EmergencyContactPickerViewModel,
    onNavigateBack: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val addedLabel = stringResource(MR.string.location_emergency_add_succeeded)
    val alreadyMemberLabel = stringResource(MR.string.location_emergency_add_already_member)
    val driveAccessDeniedLabel = stringResource(MR.string.circle_member_add_drive_access_denied)
    val genericFailedLabel = stringResource(MR.string.circle_member_add_generic_failed)
    val notReviewedLabel = stringResource(MR.string.circle_member_add_unreviewed_reason)
    val signInFirstLabel = stringResource(MR.string.location_emergency_add_sign_in_first)

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                EmergencyContactPickerUiEvent.Back -> onNavigateBack()
                is EmergencyContactPickerUiEvent.AddCompleted -> {
                    // Failures lead with the actual reason — a bare "Failed: 1" told the user
                    // nothing happened worth acting on. Only DriveAccessDenied and a real 400's
                    // message are genuinely explanatory; an opaque 403 gets a generic message
                    // rather than surfacing internal detail as if it were actionable.
                    val parts = buildList {
                        if (event.added > 0) add("$addedLabel: ${event.added}")
                        if (event.alreadyMember > 0) add("$alreadyMemberLabel: ${event.alreadyMember}")
                        event.failures.forEach { f ->
                            val reason = when (val r = f.reason) {
                                is CircleAddFailureReason.Raw -> r.message
                                CircleAddFailureReason.DriveAccessDenied -> driveAccessDeniedLabel
                                CircleAddFailureReason.OpaqueForbidden -> genericFailedLabel
                                CircleAddFailureReason.NotReviewed -> notReviewedLabel
                                CircleAddFailureReason.SignInFirst -> signInFirstLabel
                            }
                            add("${f.name}: $reason")
                        }
                    }
                    if (parts.isNotEmpty()) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                message = parts.joinToString(" · "),
                                duration = if (event.failures.isNotEmpty()) SnackbarDuration.Long
                                else SnackbarDuration.Short,
                            )
                        }
                    }
                }
            }
        }
    }

    EmergencyContactPickerUi(
        snackbarHostState = snackbarHostState,
        uiState = uiState,
        searchTextState = viewModel.searchTextState,
        onUiAction = viewModel::onUiAction,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EmergencyContactPickerUi(
    snackbarHostState: SnackbarHostState,
    uiState: EmergencyContactPickerUiState,
    searchTextState: TextFieldState,
    onUiAction: (EmergencyContactPickerUiAction) -> Unit,
) {
    val ineligibleReason = stringResource(MR.string.location_emergency_add_unreviewed_reason)
    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.string.location_emergency_add_title)) },
                navigationIcon = {
                    IconButton(onClick = { onUiAction(EmergencyContactPickerUiAction.BackClicked) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = uiState.selectedContacts.isNotEmpty(),
                enter = scaleIn(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = scaleOut(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                FloatingActionButton(
                    onClick = { if (!uiState.submitting) onUiAction(EmergencyContactPickerUiAction.AddClicked) },
                ) {
                    val addLabel = stringResource(MR.string.location_emergency_add_title)
                    Crossfade(
                        targetState = uiState.submitting,
                        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                    ) { submitting ->
                        if (submitting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp).semantics { contentDescription = addLabel },
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(Icons.Default.Check, contentDescription = addLabel)
                        }
                    }
                }
            }
        },
    ) { paddingValues ->
        Column(modifier = Modifier.padding(paddingValues)) {
            StyledSearchTextField(
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                textFieldState = searchTextState,
                showSearchIcon = false,
                placeHolderText = stringResource(MR.string.chat_new_conversation_search_placeholder),
            )
            AnimatedVisibility(
                visible = uiState.selectedContacts.isNotEmpty(),
                enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                LazyRow(contentPadding = PaddingValues(vertical = 8.dp, horizontal = 16.dp)) {
                    items(uiState.selectedContacts, key = { it.odinId.domainName }) { contact ->
                        InputChip(
                            modifier = Modifier.animateItem().widthIn(max = 200.dp).padding(end = 8.dp),
                            onClick = {},
                            label = {
                                Text(text = contact.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            selected = true,
                            leadingIcon = {
                                IdentityAvatar(
                                    odinId = contact.odinId,
                                    displayName = contact.name,
                                    options = AvatarOptions(size = 28.dp, fontSize = 12.sp),
                                    sharedTransitionScope = null,
                                    animatedVisibilityScope = null,
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    modifier = Modifier.clickable {
                                        onUiAction(EmergencyContactPickerUiAction.ContactClicked(contact))
                                    },
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(MR.string.remove),
                                )
                            },
                        )
                    }
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp),
            ) {
                if (uiState.displayItems.isEmpty()) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = if (searchTextState.text.isNotEmpty()) {
                                    stringResource(MR.string.chat_search_result_empty, searchTextState.text.toString())
                                } else {
                                    stringResource(MR.string.location_emergency_add_none_eligible)
                                },
                            )
                        }
                    }
                } else {
                    item {
                        Text(
                            modifier = Modifier.padding(bottom = 16.dp, start = 16.dp),
                            text = stringResource(MR.string.contacts),
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                }
                uiState.displayItems.forEach { group ->
                    stickyHeader {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(text = group.initial, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    items(group.contacts, key = { it.odinId.domainName }) { contact ->
                        val eligible = contact.connection?.isReviewed() == true
                        ContactItem(
                            name = contact.name,
                            subTitle = contact.odinId.domainName,
                            annotation = if (!eligible) ineligibleReason else null,
                            annotationColor = if (!eligible) HomebaseTheme.extendedColors.warning else null,
                            selectionMode = true,
                            isSelectionEnabled = eligible,
                            isSelected = uiState.selectedContacts.contains(contact),
                            odinId = contact.odinId,
                            onContactClick = {
                                onUiAction(EmergencyContactPickerUiAction.ContactClicked(contact))
                            },
                        )
                    }
                }
            }
        }
    }
}
