package ir.masque.snifinder.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AmoledBlack = Color(0xFF050A08)
val CardDark = Color(0xFF0D1612)
val CardBorder = Color(0xFF1A2E24)
val NeonGreen = Color(0xFF00FF88)
val NeonCyan = Color(0xFF00E5FF)
val AmberWarn = Color(0xFFFFB74D)
val CrimsonErr = Color(0xFFFF5252)
val TextPrimary = Color(0xFFEAF7F0)
val TextSecondary = Color(0xFF8CA89A)

private val MasqueDarkScheme = darkColorScheme(
    primary = NeonGreen,
    onPrimary = Color(0xFF031A0E),
    secondary = NeonCyan,
    onSecondary = Color(0xFF03191F),
    background = AmoledBlack,
    onBackground = TextPrimary,
    surface = CardDark,
    onSurface = TextPrimary,
    surfaceVariant = Color(0xFF13221B),
    onSurfaceVariant = TextSecondary,
    error = CrimsonErr,
    outline = CardBorder,
)

@Composable
fun MasqueTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MasqueDarkScheme,
        content = content,
    )
}
