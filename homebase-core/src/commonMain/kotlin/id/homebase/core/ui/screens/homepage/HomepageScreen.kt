package id.homebase.core.ui.screens.homepage

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import id.homebase.api.file.contentType
import id.homebase.core.image.HomebaseImage
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.ui.screens.card.ColourRow
import id.homebase.core.ui.screens.card.DesignTile
import id.homebase.core.ui.screens.card.HsvColourPicker
import id.homebase.core.util.FailureReason
import id.homebase.core.util.shownText
import id.homebase.core.util.text
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.AdaptiveSheetScope
import id.homebase.core.widget.BusyLabel
import id.homebase.core.widget.ConfirmDialog
import id.homebase.core.widget.DiscardChangesDialog
import id.homebase.core.widget.EmojiSelectorDialog
import id.homebase.core.widget.ProvideScreenSnackbar
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.core.widget.ScreenSnackbarHost
import id.homebase.core.widget.SettingsGroup
import id.homebase.core.widget.SettingsOptionRow
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.widget.settingsRowColor
import id.homebase.resources.MR
import id.homebase.resources.homepage_changed_body
import id.homebase.resources.homepage_changed_title
import id.homebase.resources.homepage_choice
import id.homebase.resources.homepage_colours
import id.homebase.resources.homepage_colours_custom
import id.homebase.resources.homepage_colours_dark
import id.homebase.resources.homepage_colours_default
import id.homebase.resources.homepage_colours_light
import id.homebase.resources.homepage_favicon
import id.homebase.resources.homepage_favicon_emoji
import id.homebase.resources.homepage_favicon_image
import id.homebase.resources.homepage_favicon_none
import id.homebase.resources.homepage_former_page_left
import id.homebase.resources.homepage_label
import id.homebase.resources.homepage_load_failed
import id.homebase.resources.homepage_now
import id.homebase.resources.homepage_off
import id.homebase.resources.homepage_off_desc
import id.homebase.resources.homepage_open_site
import id.homebase.resources.homepage_photo
import id.homebase.resources.homepage_photo_change
import id.homebase.resources.homepage_photo_choose
import id.homebase.resources.homepage_photo_remove
import id.homebase.resources.homepage_pick_failed
import id.homebase.resources.homepage_preview
import id.homebase.resources.homepage_preview_desc
import id.homebase.resources.homepage_reload
import id.homebase.resources.homepage_save_failed
import id.homebase.resources.homepage_saved
import id.homebase.resources.homepage_saving
import id.homebase.resources.homepage_templates_failed
import id.homebase.resources.homepage_whole_site
import id.homebase.resources.mini_app_try_again
import id.homebase.resources.save
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.readBytes
import org.jetbrains.compose.resources.stringResource

private val ContentMaxWidth = 640.dp
private val TileMinWidth = 120.dp
private val TileMaxWidth = 160.dp
private val TileSpacing = 12.dp
private val TileLabelHeight = 28.dp

/** A [SettingsRow]'s icon and the gap after it. */
private val RowIconSpace = 40.dp

@Composable
fun HomepageScreen(
    viewModel: HomepageViewModel,
    onOpenSite: () -> Unit,
    onPreview: (HomepageTemplate) -> Unit,
    onLeave: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    ProvideScreenSnackbar(snackbar) { HomepageContent(state, viewModel, snackbar, onOpenSite, onPreview, onLeave) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomepageContent(
    state: HomepageUiState,
    viewModel: HomepageViewModel,
    snackbar: SnackbarHostState,
    onOpenSite: () -> Unit,
    onPreview: (HomepageTemplate) -> Unit,
    onLeave: () -> Unit,
) {
    var discarding by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            snackbar.showSnackbar(
                when (event) {
                    HomepageUiEvent.Saved -> TranslationUtil.getString(MR.string.homepage_saved)
                    is HomepageUiEvent.SaveFailed -> TranslationUtil.getString(MR.string.homepage_save_failed, event.reason.text())
                    is HomepageUiEvent.PickFailed -> TranslationUtil.getString(MR.string.homepage_pick_failed, event.reason.text())
                    HomepageUiEvent.FormerPageLeft -> TranslationUtil.getString(MR.string.homepage_former_page_left)
                },
                duration = if (event == HomepageUiEvent.FormerPageLeft) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        }
    }
    ScreenBackHandler(enabled = state.hasChanges) { if (!state.saving) discarding = true }
    if (discarding) DiscardChangesDialog(onKeepEditing = { discarding = false }, onDiscard = { discarding = false; viewModel.discard(); onLeave() })
    if (state.changedElsewhere) ConfirmDialog(
        title = stringResource(MR.string.homepage_changed_title),
        text = stringResource(MR.string.homepage_changed_body),
        confirmLabel = stringResource(MR.string.homepage_reload),
        onConfirm = viewModel::reload,
        onDismiss = viewModel::keepEditing,
    )

    Scaffold(
        snackbarHost = { ScreenSnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.string.homepage_label)) },
                actions = {
                    Button(onClick = viewModel::save, enabled = state.canSave, modifier = Modifier.padding(end = 8.dp).testTag("homepage_save")) {
                        BusyLabel(state.saving, idle = MR.string.save, working = MR.string.homepage_saving)
                    }
                },
            )
        },
    ) { padding ->
        Crossfade(
            targetState = state.stored != null,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        ) { loaded ->
            if (loaded) HomepageEditor(state, viewModel, onOpenSite, onPreview)
            else HomepageLoading(state.loadFailure, viewModel::open)
        }
    }
}

@Composable
private fun HomepageLoading(failure: FailureReason?, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (failure == null) {
            CircularProgressIndicator()
        } else {
            Text(stringResource(MR.string.homepage_load_failed, failure.shownText()), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            TextButton(onClick = onRetry) { Text(stringResource(MR.string.mini_app_try_again)) }
        }
    }
}

@Composable
private fun HomepageEditor(state: HomepageUiState, viewModel: HomepageViewModel, onOpenSite: () -> Unit, onPreview: (HomepageTemplate) -> Unit) {
    val settings = state.edited
    val enabled = !state.saving
    val canPick = enabled && !state.picking
    Box(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            SettingsGroup {
                SettingsRow(
                    icon = Icons.Outlined.Language,
                    title = stringResource(MR.string.homepage_open_site),
                    action = SettingsRowAction.External(onOpenSite),
                    modifier = Modifier.testTag("homepage_open_site"),
                )
            }
            YourHomepage(state, viewModel, onPreview)
            SettingsGroup(title = stringResource(MR.string.homepage_whole_site)) {
                AnimatedVisibility(visible = state.hasCoverPhoto) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { CoverPhoto(settings.photo, viewModel, canPick) }
                }
                Colours(settings.colours, enabled) { colours -> viewModel.edit { it.copy(colours = colours) } }
                Favicon(settings.favicon, viewModel, canPick)
            }
        }
    }
}

@Composable
private fun YourHomepage(state: HomepageUiState, viewModel: HomepageViewModel, onPreview: (HomepageTemplate) -> Unit) {
    val enabled = !state.saving
    val choose = { choice: HomepageChoice -> viewModel.edit { it.copy(choice = choice) } }
    SettingsGroup(title = stringResource(MR.string.homepage_choice), modifier = Modifier.selectableGroup()) {
        WhileThere(state.theme.takeIf { state.isNotOffered }) { now, isThere ->
            SettingsOptionRow(
                label = stringResource(MR.string.homepage_now),
                supportingText = now.siteName,
                selected = state.edited.choice == now.settings.choice,
                onClick = { choose(now.settings.choice) },
                enabled = enabled && isThere,
                modifier = Modifier.testTag("homepage_now"),
            )
        }
        Crossfade(
            targetState = state.templates,
            modifier = Modifier.fillMaxWidth().background(settingsRowColor()).animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        ) { templates ->
            if (templates == null) TemplatesLoading(state.templatesFailure.takeUnless { state.listing }, viewModel::loadTemplates)
            else Templates(templates, state.edited.choice, enabled, choose)
        }
        WhileThere(state.chosenTemplate) { chosen, _ ->
            SettingsRow(
                icon = Icons.Outlined.Visibility,
                title = stringResource(MR.string.homepage_preview, chosen.name),
                supportingText = stringResource(MR.string.homepage_preview_desc),
                action = SettingsRowAction.External { onPreview(chosen) },
                modifier = Modifier.testTag("homepage_preview"),
            )
        }
        SettingsOptionRow(
            label = stringResource(MR.string.homepage_off),
            supportingText = stringResource(MR.string.homepage_off_desc),
            selected = state.edited.choice == HomepageChoice.Off,
            onClick = { choose(HomepageChoice.Off) },
            enabled = enabled,
            modifier = Modifier.testTag("homepage_off"),
        )
    }
}

/** [row] for [value], and still for the last one while it closes. */
@Composable
private fun <T : Any> ColumnScope.WhileThere(value: T?, row: @Composable (T, isThere: Boolean) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    AnimatedVisibility(visible = value != null) { last?.let { row(it, value != null) } }
}

@Composable
private fun TemplatesLoading(failure: FailureReason?, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (failure == null) {
            CircularProgressIndicator()
        } else {
            Text(stringResource(MR.string.homepage_templates_failed, failure.shownText()), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            TextButton(onClick = onRetry, modifier = Modifier.testTag("homepage_templates_retry")) { Text(stringResource(MR.string.mini_app_try_again)) }
        }
    }
}

@Composable
private fun Templates(templates: List<HomepageTemplate>, choice: HomepageChoice, enabled: Boolean, onChoose: (HomepageChoice) -> Unit) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
        val columns = ((maxWidth + TileSpacing) / (TileMinWidth * fontScale + TileSpacing)).toInt().coerceAtLeast(1)
        // In whole pixels: one rounded up too many would wrap the row.
        val tileWidth = with(LocalDensity.current) {
            val spacing = TileSpacing.roundToPx()
            ((constraints.maxWidth + spacing) / columns - spacing).toDp()
        }.coerceAtMost(TileMaxWidth * fontScale)
        FlowRow(
            maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(TileSpacing),
            verticalArrangement = Arrangement.spacedBy(TileSpacing),
        ) {
            templates.forEach { template ->
                val chosen = HomepageChoice.Template(template.id)
                DesignTile(
                    label = template.name,
                    selected = choice == chosen,
                    enabled = enabled,
                    dimmed = !enabled,
                    labelHeight = TileLabelHeight * fontScale,
                    onClick = { onChoose(chosen) },
                    modifier = Modifier.width(tileWidth).testTag("homepage_template_${template.id}"),
                ) { picture ->
                    // The picture is a whole phone screen: its top tells them apart.
                    AsyncImage(
                        model = template.pictureUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        modifier = picture.background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                }
            }
        }
    }
}

@Composable
private fun CoverPhoto(photo: HomepageImage?, viewModel: HomepageViewModel, canPick: Boolean) {
    val picker = rememberImagePicker(viewModel) { current, image -> current.copy(photo = image) }
    SettingsRow(
        icon = Icons.Outlined.Image,
        title = stringResource(MR.string.homepage_photo),
        supportingText = stringResource(if (photo == null) MR.string.homepage_photo_choose else MR.string.homepage_photo_change),
        action = SettingsRowAction.Invoke(canPick) { picker.launch() },
        status = photo?.let { { ImagePreview(it, 56.dp) } },
        modifier = Modifier.testTag("homepage_photo"),
    )
    AnimatedVisibility(visible = photo != null) {
        SettingsRow(
            icon = Icons.Outlined.Delete,
            title = stringResource(MR.string.homepage_photo_remove),
            action = SettingsRowAction.Invoke(canPick) { viewModel.edit { it.copy(photo = null) } },
            isDestructive = true,
            modifier = Modifier.testTag("homepage_photo_remove"),
        )
    }
}

@Composable
private fun Colours(colours: HomepageColours?, enabled: Boolean, onColours: (HomepageColours) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shown = colours ?: DefaultColours
    SettingsRow(
        icon = Icons.Outlined.Palette,
        title = stringResource(MR.string.homepage_colours),
        supportingText = when {
            shown.isCustom -> stringResource(MR.string.homepage_colours_custom)
            shown.id == PinkColours.id -> PinkColours.name
            else -> stringResource(MR.string.homepage_colours_default)
        },
        action = SettingsRowAction.Navigate { open = true },
        modifier = Modifier.testTag("homepage_colours"),
    )
    if (open) ChoiceSheet(stringResource(MR.string.homepage_colours), onDismiss = { open = false }) {
        ColourChoices(shown, enabled, onColours)
    }
}

@Composable
private fun ColourChoices(shown: HomepageColours, enabled: Boolean, onColours: (HomepageColours) -> Unit) {
    var picking by remember { mutableStateOf<Pair<HomepageColour, Boolean>?>(null) }
    SettingsOptionRow(
        label = stringResource(MR.string.homepage_colours_default),
        selected = shown.id == DefaultColours.id,
        onClick = { onColours(DefaultColours) },
        enabled = enabled,
    )
    SettingsOptionRow(label = PinkColours.name, selected = shown.id == PinkColours.id, onClick = { onColours(PinkColours) }, enabled = enabled)
    SettingsOptionRow(
        label = stringResource(MR.string.homepage_colours_custom),
        selected = shown.isCustom,
        onClick = { if (!shown.isCustom) onColours(shown.asCustom()) },
        enabled = enabled,
        modifier = Modifier.testTag("homepage_colours_custom"),
    )
    val canEdit = enabled && shown.isCustom
    AnimatedVisibility(visible = shown.isCustom) {
        Column(Modifier.background(settingsRowColor()).padding(horizontal = 16.dp)) {
            listOf(false, true).forEach { inDark ->
                HomepageColour.entries.forEach { part ->
                    val pick = part to inDark
                    ColourRow(colourLabel(part, inDark), shown.hex(part, inDark), canEdit) { picking = pick.takeIf { it != picking } }
                    AnimatedVisibility(visible = picking == pick) {
                        val reveal = remember { BringIntoViewRequester() }
                        val opened = transition.currentState == EnterExitState.Visible
                        LaunchedEffect(opened) { if (opened) reveal.bringIntoView() }
                        HsvColourPicker(shown.hex(part, inDark), canEdit, onHex = { onColours(shown.with(part, inDark, it)) }, Modifier.bringIntoViewRequester(reveal).padding(vertical = 8.dp).testTag("homepage_colour_picker"))
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceSheet(title: String, onDismiss: () -> Unit, choices: @Composable AdaptiveSheetScope.() -> Unit) {
    AdaptiveSheet(onDismiss = onDismiss, expandFully = true) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            SettingsGroup { choices() }
        }
    }
}

@Composable
private fun colourLabel(part: HomepageColour, inDark: Boolean): String =
    stringResource(if (inDark) MR.string.homepage_colours_dark else MR.string.homepage_colours_light, stringResource(part.label))

@Composable
private fun Favicon(favicon: HomepageFavicon?, viewModel: HomepageViewModel, canPick: Boolean) {
    var open by remember { mutableStateOf(false) }
    var pickingEmoji by remember { mutableStateOf(false) }
    val picker = rememberImagePicker(viewModel) { current, image -> current.copy(favicon = HomepageFavicon.Image(image)) }
    SettingsRow(
        icon = Icons.Outlined.EmojiEmotions,
        title = stringResource(MR.string.homepage_favicon),
        supportingText = when (favicon) {
            null -> stringResource(MR.string.homepage_favicon_none)
            is HomepageFavicon.Emoji -> favicon.emoji
            is HomepageFavicon.Image -> stringResource(MR.string.homepage_favicon_image)
        },
        action = SettingsRowAction.Navigate { open = true },
        status = (favicon as? HomepageFavicon.Image)?.let { { ImagePreview(it.image, 32.dp) } },
        modifier = Modifier.testTag("homepage_favicon"),
    )
    if (open) ChoiceSheet(stringResource(MR.string.homepage_favicon), onDismiss = { open = false }) {
        SettingsOptionRow(
            label = stringResource(MR.string.homepage_favicon_none),
            selected = favicon == null,
            onClick = { viewModel.edit { it.copy(favicon = null) } },
            enabled = canPick,
        )
        SettingsOptionRow(
            label = stringResource(MR.string.homepage_favicon_emoji),
            supportingText = (favicon as? HomepageFavicon.Emoji)?.emoji,
            selected = favicon is HomepageFavicon.Emoji,
            onClick = { dismiss { open = false; pickingEmoji = true } },
            enabled = canPick,
            modifier = Modifier.testTag("homepage_favicon_emoji"),
        )
        SettingsOptionRow(
            label = stringResource(MR.string.homepage_favicon_image),
            selected = favicon is HomepageFavicon.Image,
            onClick = { picker.launch() },
            enabled = canPick,
        )
        if (favicon is HomepageFavicon.Image) {
            Box(Modifier.fillMaxWidth().background(settingsRowColor()).padding(start = 16.dp + RowIconSpace, bottom = 16.dp)) { ImagePreview(favicon.image, 48.dp) }
        }
    }
    if (pickingEmoji) EmojiSelectorDialog(
        onDismiss = { pickingEmoji = false },
        onEmojiSelected = { emoji -> viewModel.edit { it.copy(favicon = HomepageFavicon.Emoji(emoji)) } },
    )
}

@Composable
private fun rememberImagePicker(viewModel: HomepageViewModel, change: (HomepageSettings, HomepageImage) -> HomepageSettings) =
    rememberFilePickerLauncher(type = FileKitType.Image) { file ->
        if (file != null) viewModel.picked({ HomepageImage.Picked(file.readBytes(), file.contentType()) }, change)
    }

@Composable
private fun ImagePreview(image: HomepageImage, size: Dp) {
    val modifier = Modifier.size(size).clip(MaterialTheme.shapes.small)
    when (image) {
        is HomepageImage.Picked -> AsyncImage(model = image.bytes, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
        is HomepageImage.Stored -> image.image?.let { HomebaseImage(imageData = it, contentScale = ContentScale.Crop, modifier = modifier) }
    }
}
