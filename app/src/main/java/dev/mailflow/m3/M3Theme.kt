package dev.mailflow.m3

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp

// themes.js uses the original Material purple roles, not a calculated seed palette.
internal fun mailFlowPurple(dark: Boolean) = if (dark) darkColorScheme(
    primary = Color(0xffd0bcff),
    surfaceTint = Color(0xffd0bcff),
    onPrimary = Color(0xff381e72),
    primaryContainer = Color(0xff4f378b),
    onPrimaryContainer = Color(0xffeaddff),
    secondary = Color(0xffccc2dc),
    onSecondary = Color(0xff332d41),
    secondaryContainer = Color(0xff4a4458),
    onSecondaryContainer = Color(0xffe8def8),
    tertiary = Color(0xffefb8c8),
    onTertiary = Color(0xff492532),
    tertiaryContainer = Color(0xff633b48),
    onTertiaryContainer = Color(0xffffd8e4),
    error = Color(0xfff2b8b5),
    onError = Color(0xff601410),
    errorContainer = Color(0xff8c1d18),
    onErrorContainer = Color(0xfff9dedc),
    background = Color(0xff141218),
    onBackground = Color(0xffe6e0e9),
    surface = Color(0xff141218),
    onSurface = Color(0xffe6e0e9),
    surfaceVariant = Color(0xff49454f),
    onSurfaceVariant = Color(0xffcac4d0),
    surfaceDim = Color(0xff141218),
    surfaceBright = Color(0xff3b383e),
    surfaceContainerLowest = Color(0xff0f0d13),
    surfaceContainerLow = Color(0xff1d1b20),
    surfaceContainer = Color(0xff211f26),
    surfaceContainerHigh = Color(0xff2b2930),
    surfaceContainerHighest = Color(0xff36343b),
    outline = Color(0xff938f99),
    outlineVariant = Color(0xff49454f),
    scrim = Color(0xff000000),
    inverseSurface = Color(0xffe6e0e9),
    inverseOnSurface = Color(0xff313033),
    inversePrimary = Color(0xff6750a4),
) else lightColorScheme(
    primary = Color(0xff6750a4),
    surfaceTint = Color(0xff6750a4),
    onPrimary = Color(0xffffffff),
    primaryContainer = Color(0xffeaddff),
    onPrimaryContainer = Color(0xff21005d),
    secondary = Color(0xff625b71),
    onSecondary = Color(0xffffffff),
    secondaryContainer = Color(0xffe8def8),
    onSecondaryContainer = Color(0xff1d192b),
    tertiary = Color(0xff7d5260),
    onTertiary = Color(0xffffffff),
    tertiaryContainer = Color(0xffffd8e4),
    onTertiaryContainer = Color(0xff31111d),
    error = Color(0xffb3261e),
    onError = Color(0xffffffff),
    errorContainer = Color(0xfff9dedc),
    onErrorContainer = Color(0xff410e0b),
    background = Color(0xfffef7ff),
    onBackground = Color(0xff1d1b20),
    surface = Color(0xfffef7ff),
    onSurface = Color(0xff1d1b20),
    surfaceVariant = Color(0xffe7e0ec),
    onSurfaceVariant = Color(0xff49454f),
    surfaceDim = Color(0xffded8e1),
    surfaceBright = Color(0xfffef7ff),
    surfaceContainerLowest = Color(0xffffffff),
    surfaceContainerLow = Color(0xfff7f2fa),
    surfaceContainer = Color(0xfff3edf7),
    surfaceContainerHigh = Color(0xffece6f0),
    surfaceContainerHighest = Color(0xffe6e0e9),
    outline = Color(0xff79747e),
    outlineVariant = Color(0xffcac4d0),
    scrim = Color(0xff000000),
    inverseSurface = Color(0xff313033),
    inverseOnSurface = Color(0xfff4eff4),
    inversePrimary = Color(0xffd0bcff),
)

// LogoMark.jsx, drawn with live theme roles.
@Composable
internal fun MailFlowMark(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Canvas(modifier.size(32.dp)) {
        val unit = size.minDimension / 32f
        drawRoundRect(colors.primaryContainer, cornerRadius = CornerRadius(8 * unit))
        drawRoundRect(colors.primary, Offset(6 * unit, 9 * unit), Size(20 * unit, 14 * unit), CornerRadius(2 * unit))
        for (x in listOf(7, 25)) drawLine(colors.primaryContainer, Offset(x * unit, 10.5f * unit),
            Offset(16 * unit, 17 * unit), 2 * unit, StrokeCap.Round)
    }
}

private val senderPalette = listOf(
    Color(0xffdc2626),
    Color(0xffea580c),
    Color(0xffd97706),
    Color(0xff65a30d),
    Color(0xff16a34a),
    Color(0xff059669),
    Color(0xff0d9488),
    Color(0xff0891b2),
    Color(0xff0284c7),
    Color(0xff2563eb),
    Color(0xff4f46e5),
    Color(0xff7c3aed),
    Color(0xff9333ea),
    Color(0xffc026d3),
    Color(0xffdb2777),
    Color(0xffe11d48),
)
// Java String.hashCode and the web hashIndex both fold UTF-16 code units by 31.
internal fun senderColor(address: String): Color =
    senderPalette[(address.trim().lowercase().hashCode().toUInt() % senderPalette.size.toUInt()).toInt()]
