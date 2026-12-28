package id.homebase.core.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.runtime.staticCompositionLocalOf
import id.homebase.core.ui.LocalSystemBarIcons

/** Light color scheme using Signal-based LightColors */
private val LightColorScheme =
        lightColorScheme(
                primary = LightColors.Primary,
                onPrimary = LightColors.OnPrimary,
                primaryContainer = LightColors.PrimaryContainer,
                onPrimaryContainer = LightColors.OnPrimaryContainer,
                secondary = LightColors.Secondary,
                onSecondary = LightColors.OnSecondary,
                secondaryContainer = LightColors.SecondaryContainer,
                onSecondaryContainer = LightColors.OnSecondaryContainer,
                background = LightColors.Background,
                onBackground = LightColors.OnBackground,
                surface = LightColors.Surface,
                onSurface = LightColors.OnSurface,
                surfaceVariant = LightColors.SurfaceVariant,
                onSurfaceVariant = LightColors.OnSurfaceVariant,
                error = LightColors.Error,
                onError = LightColors.OnError,
                errorContainer = LightColors.ErrorContainer,
                onErrorContainer = LightColors.OnErrorContainer,
                outline = LightColors.Outline,
                outlineVariant = LightColors.OutlineVariant,
                surfaceContainerLowest = LightColors.Surface,
                surfaceContainerLow = LightColors.Surface1,
                surfaceContainer = LightColors.Surface2,
                surfaceContainerHigh = LightColors.Surface3,
                surfaceContainerHighest = LightColors.Surface4
        )

/** Dark color scheme using Signal-based DarkColors */
private val DarkColorScheme =
        darkColorScheme(
                primary = DarkColors.Primary,
                onPrimary = DarkColors.OnPrimary,
                primaryContainer = DarkColors.PrimaryContainer,
                onPrimaryContainer = DarkColors.OnPrimaryContainer,
                secondary = DarkColors.Secondary,
                onSecondary = DarkColors.OnSecondary,
                secondaryContainer = DarkColors.SecondaryContainer,
                onSecondaryContainer = DarkColors.OnSecondaryContainer,
                background = DarkColors.Background,
                onBackground = DarkColors.OnBackground,
                surface = DarkColors.Surface,
                onSurface = DarkColors.OnSurface,
                surfaceVariant = DarkColors.SurfaceVariant,
                onSurfaceVariant = DarkColors.OnSurfaceVariant,
                error = DarkColors.Error,
                onError = DarkColors.OnError,
                errorContainer = DarkColors.ErrorContainer,
                onErrorContainer = DarkColors.OnErrorContainer,
                outline = DarkColors.Outline,
                outlineVariant = DarkColors.OutlineVariant,
                surfaceContainerLowest = DarkColors.Surface,
                surfaceContainerLow = DarkColors.Surface1,
                surfaceContainer = DarkColors.Surface2,
                surfaceContainerHigh = DarkColors.Surface3,
                surfaceContainerHighest = DarkColors.Surface4
        )

/** Extended colors not covered by Material 3 ColorScheme */
data class HomebaseExtendedColors(
        val surface1: androidx.compose.ui.graphics.Color,
        val surface2: androidx.compose.ui.graphics.Color,
        val surface3: androidx.compose.ui.graphics.Color,
        val surface4: androidx.compose.ui.graphics.Color,
        val surface5: androidx.compose.ui.graphics.Color,
        val transparent1: androidx.compose.ui.graphics.Color,
        val transparent2: androidx.compose.ui.graphics.Color,
        val transparent3: androidx.compose.ui.graphics.Color,
        val transparent4: androidx.compose.ui.graphics.Color,
        val transparent5: androidx.compose.ui.graphics.Color,
        val neutral: androidx.compose.ui.graphics.Color,
        val neutralVariant: androidx.compose.ui.graphics.Color,
        val neutralSurface: androidx.compose.ui.graphics.Color,
        val onCustom: androidx.compose.ui.graphics.Color,
        val onCustomVariant: androidx.compose.ui.graphics.Color,
        val onSurfaceVariant1: androidx.compose.ui.graphics.Color,
        val bubbleSentSurface: androidx.compose.ui.graphics.Color,
        val bubbleSentOnSurface: androidx.compose.ui.graphics.Color,
        val warning: androidx.compose.ui.graphics.Color,
        val success: androidx.compose.ui.graphics.Color,
        /** Live-location sharing indicator (#816) — Homebase purple, same value both themes. */
        val liveSharing: androidx.compose.ui.graphics.Color,
        /** Camera record red — the light error role in both themes; the dark one reads pink over a preview. */
        val cameraRecord: androidx.compose.ui.graphics.Color,
        val onCameraRecord: androidx.compose.ui.graphics.Color,
        /** Location traces, one per device; map tiles follow the theme, so these suit them too. */
        val mapTraces: List<androidx.compose.ui.graphics.Color>,
)

private val MapTraceColorsOnTiles = listOf(LightColors.Primary, HomebaseBrand.Purple, HomebaseBrand.Green, LightColors.Error)

/** Under light-theme tiles, so traces keep a light ground while tiles load or when they fail. */
val MapTileBackdrop = LightColors.Surface3

private val LightExtendedColors =
        HomebaseExtendedColors(
                surface1 = LightColors.Surface1,
                surface2 = LightColors.Surface2,
                surface3 = LightColors.Surface3,
                surface4 = LightColors.Surface4,
                surface5 = LightColors.Surface5,
                transparent1 = LightColors.Transparent1,
                transparent2 = LightColors.Transparent2,
                transparent3 = LightColors.Transparent3,
                transparent4 = LightColors.Transparent4,
                transparent5 = LightColors.Transparent5,
                neutral = LightColors.Neutral,
                neutralVariant = LightColors.NeutralVariant,
                neutralSurface = LightColors.NeutralSurface,
                onCustom = LightColors.OnCustom,
                onCustomVariant = LightColors.OnCustomVariant,
                onSurfaceVariant1 = LightColors.OnSurfaceVariant1,
                bubbleSentSurface = LightColors.Primary,
                bubbleSentOnSurface = LightColors.OnPrimary,
                warning = ExtendedColors.Warning,
                success = ExtendedColors.Success,
                liveSharing = ExtendedColors.LiveSharing,
                cameraRecord = LightColors.Error,
                onCameraRecord = LightColors.OnError,
                mapTraces = MapTraceColorsOnTiles,
        )

private val DarkExtendedColors =
        HomebaseExtendedColors(
                surface1 = DarkColors.Surface1,
                surface2 = DarkColors.Surface2,
                surface3 = DarkColors.Surface3,
                surface4 = DarkColors.Surface4,
                surface5 = DarkColors.Surface5,
                transparent1 = DarkColors.Transparent1,
                transparent2 = DarkColors.Transparent2,
                transparent3 = DarkColors.Transparent3,
                transparent4 = DarkColors.Transparent4,
                transparent5 = DarkColors.Transparent5,
                neutral = DarkColors.Neutral,
                neutralVariant = DarkColors.NeutralVariant,
                neutralSurface = DarkColors.NeutralSurface,
                onCustom = DarkColors.OnCustom,
                onCustomVariant = DarkColors.OnCustomVariant,
                onSurfaceVariant1 = DarkColors.OnSurfaceVariant1,
                bubbleSentSurface = LightColors.Primary,
                bubbleSentOnSurface = LightColors.OnPrimary,
                warning = ExtendedColors.Warning,
                success = ExtendedColors.Success,
                liveSharing = ExtendedColors.LiveSharing,
                cameraRecord = LightColors.Error,
                onCameraRecord = LightColors.OnError,
                mapTraces = listOf(DarkColors.Primary, HomebaseBrand.PurpleOnDark, HomebaseBrand.Green, DarkColors.Error),
        )

val LocalHomebaseExtendedColors = staticCompositionLocalOf { LightExtendedColors }

/**
 * Homebase app theme with dark/light mode support. Uses Signal-based color palette.
 *
 * @param darkTheme Whether to use dark theme. Defaults to system setting.
 * @param followsSystemTheme Whether [darkTheme] merely mirrors the OS setting (the
 * user picked "System") rather than forcing a variant — see [UpdateEdgeToEdge].
 * @param updatesSystemChrome False for a themed island that must not
 * restyle the host activity's or window's bars.
 * @param content The content to display with this theme.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomebaseTheme(
        darkTheme: Boolean = isSystemInDarkTheme(),
        followsSystemTheme: Boolean = true,
        updatesSystemChrome: Boolean = true,
        content: @Composable () -> Unit
) {
        var appliedDark by remember { mutableStateOf(darkTheme) }
        var outgoingFrame by remember { mutableStateOf<ImageBitmap?>(null) }
        val outgoingAlpha = remember { Animatable(0f) }
        val layer = rememberGraphicsLayer()

        if (updatesSystemChrome) {
                val fadeSpec = remember { MotionScheme.expressive().fastEffectsSpec<Float>() }
                LaunchedEffect(darkTheme) {
                        if (darkTheme == appliedDark) return@LaunchedEffect
                        outgoingFrame = if (layer.size.width > 0 && layer.size.height > 0) layer.toImageBitmap() else null
                        appliedDark = darkTheme
                        outgoingAlpha.snapTo(1f)
                        outgoingAlpha.animateTo(0f, fadeSpec)
                        outgoingFrame = null
                }
        } else {
                appliedDark = darkTheme
        }

        val colorScheme = if (appliedDark) DarkColorScheme else LightColorScheme
        val extendedColors = if (appliedDark) DarkExtendedColors else LightExtendedColors

        val barIcons = if (updatesSystemChrome) remember { mutableStateOf<Boolean?>(null) } else LocalSystemBarIcons.current
        if (updatesSystemChrome) UpdateEdgeToEdge(appliedDark, followsSystemTheme, darkIcons = barIcons?.value)

        CompositionLocalProvider(LocalHomebaseExtendedColors provides extendedColors, LocalSystemBarIcons provides barIcons) {
                MaterialExpressiveTheme(
                        colorScheme = colorScheme,
                        typography = appTypography(),
                ) {
                        Box(
                                modifier = if (updatesSystemChrome) {
                                        Modifier.drawWithContent {
                                                layer.record { this@drawWithContent.drawContent() }
                                                drawLayer(layer)
                                                outgoingFrame?.let { drawImage(it, alpha = outgoingAlpha.value) }
                                        }
                                } else {
                                        Modifier
                                },
                                propagateMinConstraints = true,
                        ) {
                                content()
                        }
                }
        }
}

/**
 * Access extended colors that are not part of Material 3 ColorScheme.
 *
 * Usage: HomebaseTheme.extendedColors.surface1
 */
object HomebaseTheme {
        val extendedColors: HomebaseExtendedColors
                @Composable get() = LocalHomebaseExtendedColors.current
}
