package local.powerexempt

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak

import local.powerexempt.Model.Semantic

/** 一种语义色：文字和图标用 color，标签的底用 container，底上的字用 onContainer。 */
@Immutable
internal class Tone(val color: Color, val container: Color, val onContainer: Color)

/** Material 配色之外的自有颜色：红、橙、绿三种语义色，以及耗电条里“后台”那一段。 */
@Immutable
internal class AppColors(val danger: Tone, val caution: Tone, val safe: Tone, val backgroundBar: Color)

internal val LocalAppColors = staticCompositionLocalOf { LightApp }

/** 显示数字的字体，由主题提供。 */
internal val LocalNumerals = staticCompositionLocalOf<FontFamily> { FontFamily.Default }

/** 语义对应的颜色；中性的直接取主题里的灰。 */
@Composable
@ReadOnlyComposable
internal fun Semantic.tone(): Tone = when (this) {
    Semantic.DANGER -> LocalAppColors.current.danger
    Semantic.CAUTION -> LocalAppColors.current.caution
    Semantic.SAFE -> LocalAppColors.current.safe
    Semantic.NEUTRAL -> MaterialTheme.colorScheme.run { Tone(onSurfaceVariant, surfaceContainerHighest, onSurfaceVariant) }
}

/** 数字的样式：Nunito（可变字重，OFL 协议，assets/fonts）加等宽数字；中文自动回落到系统字体。 */
@Composable
@ReadOnlyComposable
internal fun TextStyle.numeral(weight: FontWeight = FontWeight.ExtraBold): TextStyle =
    copy(fontFamily = LocalNumerals.current, fontWeight = weight, fontFeatureSettings = "tnum")

/**
 * Material 3 Expressive 主题：弹性动效、加重字形和扩展的形状都用它的默认值。
 * 配色是自有的，不跟随壁纸取色：红、橙、绿在这里有固定含义，不能和主色撞。
 */
@Composable
internal fun PowerTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val assets = LocalContext.current.assets
    val numerals = remember(assets) {
        FontFamily(Font("fonts/Nunito.ttf", assets, FontWeight.Bold), Font("fonts/Nunito.ttf", assets, FontWeight.ExtraBold))
    }
    CompositionLocalProvider(LocalAppColors provides if (dark) DarkApp else LightApp, LocalNumerals provides numerals) {
        MaterialExpressiveTheme(colorScheme = if (dark) DarkScheme else LightScheme, typography = AppTypography, content = content)
    }
}

/** 正文按段落的方式折行，中文长句断得更匀。 */
private val AppTypography = Typography().run {
    copy(
        bodyLarge = bodyLarge.copy(lineBreak = LineBreak.Paragraph),
        bodyMedium = bodyMedium.copy(lineBreak = LineBreak.Paragraph),
        bodySmall = bodySmall.copy(lineBreak = LineBreak.Paragraph),
    )
}

// 以下色值由 material-color-utilities 生成：主色相 275（品牌的靛蓝）、彩度 60，第三色相 340。
// 中性色是另调的：页面底色比生成的深一点、偏冷，卡片用纯白（深色模式下相反，底更深、卡片更亮一档），
// 卡片才从底上浮得出来；淡字（outline）在卡片上的对比度不低于 4.5。
// 语义色各取同一色相：红 25、橙 62、绿 152；标签的底色另把彩度压低，免得一屏标签太艳。

private val LightScheme = lightColorScheme(
    primary = Color(0xFF3455C4), onPrimary = Color(0xFFFFFFFF), primaryContainer = Color(0xFFDCE1FF),
    onPrimaryContainer = Color(0xFF113BAB), inversePrimary = Color(0xFFB7C4FF), secondary = Color(0xFF585D75),
    onSecondary = Color(0xFFFFFFFF), secondaryContainer = Color(0xFFDDE1FD), onSecondaryContainer = Color(0xFF41465C),
    tertiary = Color(0xFF8A467B), onTertiary = Color(0xFFFFFFFF), tertiaryContainer = Color(0xFFFFD7F0),
    onTertiaryContainer = Color(0xFF6F2E62), background = Color(0xFFF7F8FC), onBackground = Color(0xFF1A1B21),
    surface = Color(0xFFF7F8FC), onSurface = Color(0xFF1A1B21), surfaceVariant = Color(0xFFE1E3EE),
    onSurfaceVariant = Color(0xFF444651), surfaceTint = Color(0xFF3455C4), inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFF1F0F7), error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF93000A), outline = Color(0xFF727482),
    outlineVariant = Color(0xFFC6C8D4), scrim = Color(0xFF000000), surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD9DBE3), surfaceContainer = Color(0xFFEDEEF4), surfaceContainerHigh = Color(0xFFE6E8EF),
    surfaceContainerHighest = Color(0xFFDFE1E9), surfaceContainerLow = Color(0xFFF4F5FA), surfaceContainerLowest = Color(0xFFFFFFFF),
    primaryFixed = Color(0xFFDCE1FF), primaryFixedDim = Color(0xFFB7C4FF), onPrimaryFixed = Color(0xFF001551),
    onPrimaryFixedVariant = Color(0xFF113BAB), secondaryFixed = Color(0xFFDDE1FD), secondaryFixedDim = Color(0xFFC1C5E0),
    onSecondaryFixed = Color(0xFF151B2E), onSecondaryFixedVariant = Color(0xFF41465C), tertiaryFixed = Color(0xFFFFD7F0),
    tertiaryFixedDim = Color(0xFFFFACE7), onTertiaryFixed = Color(0xFF3A0032), onTertiaryFixedVariant = Color(0xFF6F2E62),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFB7C4FF), onPrimary = Color(0xFF002681), primaryContainer = Color(0xFF113BAB),
    onPrimaryContainer = Color(0xFFDCE1FF), inversePrimary = Color(0xFF3455C4), secondary = Color(0xFFC1C5E0),
    onSecondary = Color(0xFF2A2F44), secondaryContainer = Color(0xFF41465C), onSecondaryContainer = Color(0xFFDDE1FD),
    tertiary = Color(0xFFFFACE7), onTertiary = Color(0xFF54174A), tertiaryContainer = Color(0xFF6F2E62),
    onTertiaryContainer = Color(0xFFFFD7F0), background = Color(0xFF111217), onBackground = Color(0xFFE3E1E9),
    surface = Color(0xFF111217), onSurface = Color(0xFFE3E1E9), surfaceVariant = Color(0xFF444651),
    onSurfaceVariant = Color(0xFFC5C5D3), surfaceTint = Color(0xFFB7C4FF), inverseSurface = Color(0xFFE3E1E9),
    inverseOnSurface = Color(0xFF2F3036), error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6), outline = Color(0xFF9C9EAB),
    outlineVariant = Color(0xFF444651), scrim = Color(0xFF000000), surfaceBright = Color(0xFF2A2C35),
    surfaceDim = Color(0xFF111217), surfaceContainer = Color(0xFF17181D), surfaceContainerHigh = Color(0xFF31333C),
    surfaceContainerHighest = Color(0xFF3A3C46), surfaceContainerLow = Color(0xFF14151A), surfaceContainerLowest = Color(0xFF0D0E13),
    primaryFixed = Color(0xFFDCE1FF), primaryFixedDim = Color(0xFFB7C4FF), onPrimaryFixed = Color(0xFF001551),
    onPrimaryFixedVariant = Color(0xFF113BAB), secondaryFixed = Color(0xFFDDE1FD), secondaryFixedDim = Color(0xFFC1C5E0),
    onSecondaryFixed = Color(0xFF151B2E), onSecondaryFixedVariant = Color(0xFF41465C), tertiaryFixed = Color(0xFFFFD7F0),
    tertiaryFixedDim = Color(0xFFFFACE7), onTertiaryFixed = Color(0xFF3A0032), onTertiaryFixedVariant = Color(0xFF6F2E62),
)

private val LightApp = AppColors(
    danger = Tone(Color(0xFFAF2E27), Color(0xFFFFE5E2), Color(0xFF7D0308)),
    caution = Tone(Color(0xFF8D4F00), Color(0xFFFFE7D4), Color(0xFF5B3100)),
    safe = Tone(Color(0xFF1A6C36), Color(0xFFD6F2D6), Color(0xFF00461D)),
    backgroundBar = Color(0xFFFF8A1F),
)

private val DarkApp = AppColors(
    danger = Tone(Color(0xFFFFB4AB), Color(0xFF4E322F), Color(0xFFFFDAD6)),
    caution = Tone(Color(0xFFFFB875), Color(0xFF4B3521), Color(0xFFFFDCC0)),
    safe = Tone(Color(0xFF88D896), Color(0xFF2C3D2E), Color(0xFFA4F5B0)),
    backgroundBar = Color(0xFFFF9A3D),
)
