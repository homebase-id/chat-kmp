@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.webdrop

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import id.homebase.chat.miniapp.AfterFirstSync
import id.homebase.core.clipboard.rememberCopyToClipboard
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.config.WEBDROP_MINI_APP
import id.homebase.core.ui.screens.privatedrive.AppSetUpPrompt
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.ui.screens.webdrop.components.WebDropComposeSheet
import id.homebase.core.ui.screens.webdrop.components.WebDropRowCard
import id.homebase.core.util.StayAtTop
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.copied_to_clipboard
import id.homebase.resources.webdrop_empty_body
import id.homebase.resources.webdrop_empty_title
import id.homebase.resources.webdrop_label
import id.homebase.resources.webdrop_new_drop
import kotlin.uuid.ExperimentalUuidApi
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebDropScreen(viewModel: WebDropViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val firstSync by viewModel.gate.firstSync.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val copyToClipboard = rememberCopyToClipboard(snackbarHostState)
    val uriHandler = getUriHandler()
    val scope = rememberCoroutineScope()
    val copiedMessage = stringResource(MR.string.copied_to_clipboard)
    val signIn = rememberSignInAgainLauncher(viewModel.setUp)
    val needsSetUp by viewModel.setUp.needsSetUp.collectAsStateWithLifecycle()
    val setUpFailed by viewModel.setUp.failed.collectAsStateWithLifecycle()
    val signedIn by viewModel.setUp.signedIn.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                WebDropUiEvent.CloseOnboarding -> Unit
                is WebDropUiEvent.ShareLink -> uriHandler.shareText(
                    event.url,
                    onCopied = { scope.launch { snackbarHostState.showSnackbar(copiedMessage) } },
                )
                is WebDropUiEvent.CopyLink -> copyToClipboard(event.url)
            }
        }
    }

    val listState = rememberLazyListState()
    StayAtTop(listState, firstRow = uiState.drops.firstOrNull()?.receiptFileId)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.Redeem,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(MR.string.webdrop_label))
                    }
                },
            )
        },
        floatingActionButton = {
            // A drop needs WebDrop's own sign-in to go out.
            if (signedIn) {
                FloatingActionButton(onClick = { viewModel.onAction(WebDropUiAction.OpenCompose) }) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(MR.string.webdrop_new_drop),
                    )
                }
            }
        },
    ) { innerPadding ->
        val body = when {
            !uiState.isLoaded -> WebDropBody.Loading
            uiState.drops.isEmpty() -> WebDropBody.Empty
            else -> WebDropBody.Drops
        }
        Column(Modifier.fillMaxSize().padding(innerPadding)) {
            if (needsSetUp) {
                AppSetUpPrompt(WEBDROP_MINI_APP, setUpFailed, signIn, onSetUp = { viewModel.onAction(WebDropUiAction.SignInAgain) })
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AfterFirstSync(firstSync, nothing = body == WebDropBody.Empty, MR.string.webdrop_label, viewModel.gate::syncAgain) {
                    Crossfade(
                        targetState = body,
                        modifier = Modifier.fillMaxSize(),
                        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                    ) { shown ->
                        when (shown) {
                            WebDropBody.Loading -> Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) { CircularProgressIndicator() }

                            WebDropBody.Empty -> Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Redeem,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(64.dp).height(64.dp),
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = stringResource(MR.string.webdrop_empty_title),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = stringResource(MR.string.webdrop_empty_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            WebDropBody.Drops -> LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(uiState.drops, key = { it.receiptFileId.toString() }) { row ->
                                    WebDropRowCard(
                                        row = row,
                                        onCopyLink = { viewModel.onAction(WebDropUiAction.CopyLinkClicked(row.receipt.url)) },
                                        onRevoke = { viewModel.onAction(WebDropUiAction.RevokeClicked(row.dropId)) }.takeIf { signedIn },
                                        onClear = { viewModel.onAction(WebDropUiAction.ClearClicked(row.receiptFileId)) }.takeIf { signedIn },
                                        modifier = Modifier.animateItem(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (uiState.composeOpen) {
        WebDropComposeSheet(
            uiState = uiState,
            onAction = viewModel::onAction,
            needsSetUp = needsSetUp,
            signedIn = signedIn,
            setUpFailed = setUpFailed,
            signIn = signIn,
        )
    }

}

private enum class WebDropBody { Loading, Empty, Drops }
