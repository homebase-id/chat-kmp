package id.homebase.chat.archivedconversations

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.conversationlist.showTimedSnackbar
import id.homebase.chat.widget.ConversationItem
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.util.StayAtTop
import id.homebase.core.widget.HomebaseVerticalScrollbar
import id.homebase.resources.MR
import id.homebase.resources.chat_archived_chats
import id.homebase.resources.chat_archived_chats_empty
import id.homebase.resources.menu_back
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

@Composable
fun ArchivedConversationsScreen(
    viewModel: ArchivedConversationsViewModel,
    onNavigateBack: () -> Unit,
    onShowConversation: (conversationId: Uuid) -> Unit,
    onNavigateToConversationSettings: (conversationId: String) -> Unit,
    onNavigateToGroupSettings: (conversationId: String) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        viewModel.uiEvents.collect { event ->
            when (event) {
                is ArchivedConversationsUiEvent.Back -> onNavigateBack()

                is ArchivedConversationsUiEvent.Error -> {
                    scope.launch { snackbarHostState.showSnackbar(message = event.errorMessage) }
                }

                is ArchivedConversationsUiEvent.ShowInfoMessage -> {
                    val text = TranslationUtil.getString(event.res)
                    val actionLabel = event.actionLabel?.let { TranslationUtil.getString(it) }
                    // Launched on `scope`: showSnackbar suspends for the snackbar's whole
                    // visible life, which would stall every event queued behind it.
                    scope.launch {
                        val result = snackbarHostState.showTimedSnackbar(text, actionLabel)
                        if (result == SnackbarResult.ActionPerformed) {
                            event.action?.let(viewModel::onUiAction)
                        }
                    }
                }

                is ArchivedConversationsUiEvent.NavigateToConversation ->
                    onShowConversation(event.conversationId)

                is ArchivedConversationsUiEvent.NavigateToConversationSettings ->
                    onNavigateToConversationSettings(event.conversationId)

                is ArchivedConversationsUiEvent.NavigateToGroupSettings ->
                    onNavigateToGroupSettings(event.conversationId)
            }
        }
    }

    ArchivedConversationsUi(
        snackbarHostState = snackbarHostState,
        uiState = uiState,
        onUiAction = viewModel::onUiAction
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedConversationsUi(
    snackbarHostState: SnackbarHostState,
    uiState: ArchivedConversationsUiState,
    onUiAction: (ArchivedConversationsUiAction) -> Unit,
) {
    val listState = rememberLazyListState()
    StayAtTop(listState, firstRow = uiState.conversations.firstOrNull()?.conversation?.id)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(MR.string.chat_archived_chats))
                },
                navigationIcon = {
                    IconButton(onClick = { onUiAction(ArchivedConversationsUiAction.BackClicked) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back)
                        )
                    }
                },
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .consumeWindowInsets(padding)
                .padding(padding)
                .fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Crossfade(
                targetState = uiState.isLoading,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
            ) { loading ->
                if (loading) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    // Empty is an item in the same list, so the last unarchived row can animate out.
                    Box {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            state = listState,
                        ) {
                            if (uiState.conversations.isEmpty()) {
                                item(key = "empty") {
                                    Text(
                                        text = stringResource(MR.string.chat_archived_chats_empty),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.animateItem().fillMaxWidth().padding(top = 32.dp),
                                    )
                                }
                            }
                            items(
                                uiState.conversations,
                                key = { it.conversation.id },
                            ) { conversation ->
                                Box(modifier = Modifier.animateItem()) {
                                    ConversationItem(
                                        enrichedData = conversation,
                                        onClick = {
                                            onUiAction(ArchivedConversationsUiAction.ShowConversation(conversation.conversation.id))
                                        },
                                        onContactClick = {
                                            onUiAction(ArchivedConversationsUiAction.ShowConversationSettings(conversation.conversation))
                                        },
                                        onArchiveClick = {
                                            onUiAction(ArchivedConversationsUiAction.UnarchiveConversation(conversation.conversation.id))
                                        },
                                        isSelected = false,
                                    )
                                }
                            }
                        }
                        HomebaseVerticalScrollbar(
                            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                            state = listState
                        )
                    }
                }
            }
        }
    }
}