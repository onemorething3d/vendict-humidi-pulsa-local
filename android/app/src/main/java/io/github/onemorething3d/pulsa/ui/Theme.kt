package io.github.onemorething3d.pulsa.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.onemorething3d.pulsa.R

/**
 * Palette. Light values are taken from the Vendict app's Pulsa screens; dark values are ours.
 * [dark] is snapshot state, so every composable/drawing that reads a colour follows a theme switch.
 */
object C {
    var dark by mutableStateOf(false)
    private fun c(light: Long, night: Long) = Color(if (dark) night else light)

    val text get() = c(0xFF171719, 0xFFF2F2F5)      // COLOR_TEXT
    val sub get() = c(0xFF8A8A91, 0xFF9A9AA3)       // COLOR_SUB
    val muted get() = c(0xFFB1B1B6, 0xFF5E5E66)     // COLOR_MUTED
    val track get() = c(0xFFF6F6F9, 0xFF202024)     // COLOR_TRACK
    val line get() = c(0xFFF2F2F5, 0xFF2B2B30)      // COLOR_LINE
    val card get() = c(0xFFFFFFFF, 0xFF18181B)      // card / sheet surface
    val bgTop get() = c(0xFFFFFFFF, 0xFF0C0C0E)
    val bgBottom get() = c(0xFFF6F6F9, 0xFF131316)
    val onText get() = c(0xFFFFFFFF, 0xFF171719)    // text on a C.text fill (selected chip, primary button)
    val knob get() = c(0xFFFFFFFF, 0xFFF2F2F5)      // slider / picker knob
    val toggleOn get() = c(0xFF171719, 0xFFF2F2F5)
    val toggleOff get() = c(0xFFE1E1E6, 0xFF3A3A40)
    val toggleKnobOn get() = c(0xFFFFFFFF, 0xFF18181B)
    val toggleKnobOff get() = c(0xFFFFFFFF, 0xFF9A9AA3)
    val danger get() = c(0xFFE83F35, 0xFFFF6B61)
    val dangerBg get() = c(0xFFFDEEED, 0xFF2E1816)
    val info get() = c(0xFF2047AD, 0xFF8FB0FF)
    val infoBg get() = c(0xFFEEF3FB, 0xFF172036)
    val charge get() = c(0xFF2EB872, 0xFF3DDC97)
    val mist = Color(0xFFDDE8F6)                    // rgba(221, 232, 246) mist particles

    // Chart series (battery screen), fixed order, light/dark steps of one validated categorical palette.
    // Text never wears these: labels stay in text colours next to a colour mark.
    val sMist get() = c(0xFF257DE0, 0xFF338CED)     // 1 blue: 분무
    val sLed get() = c(0xFFF47230, 0xFFE76624)      // 2 orange: 무드등
    val sUv get() = c(0xFF00B894, 0xFF00A888)       // 3 aqua: UV
    val sWifi get() = c(0xFFF2A600, 0xFFD28E05)     // 4 yellow: Wi‑Fi
    val sBase get() = c(0xFFB1B1B6, 0xFF5E5E66)     // neutral: 기본 (always on)
}

val Pretendard = FontFamily(
    Font(R.font.pretendard_regular, FontWeight.Normal),
    Font(R.font.pretendard_medium, FontWeight.Medium),
    Font(R.font.pretendard_semibold, FontWeight.SemiBold),
)

/** Text styles: size / line height as in the Vendict screens. Getters so the colour follows the theme. */
object T {
    private fun s(size: Int, line: Int, w: FontWeight, c: Color = C.text) =
        TextStyle(fontFamily = Pretendard, fontSize = size.sp, lineHeight = line.sp, fontWeight = w, color = c)

    val name get() = s(20, 28, FontWeight.SemiBold)
    val header get() = s(17, 24, FontWeight.SemiBold)
    val section get() = s(14, 20, FontWeight.SemiBold)
    val body get() = s(14, 20, FontWeight.Normal)
    val bodyM get() = s(14, 20, FontWeight.Medium)
    val sub get() = s(13, 20, FontWeight.Medium)
    val hint get() = s(12, 16, FontWeight.Normal, C.sub)
    val small get() = s(12, 16, FontWeight.Medium)
    val tiny get() = s(11, 14, FontWeight.Normal, C.muted)
    val badge get() = s(15, 20, FontWeight.SemiBold)
}

enum class ThemeMode { System, Light, Dark }

@Composable
fun PulsaTheme(dark: Boolean, content: @Composable () -> Unit) {
    if (C.dark != dark) C.dark = dark
    val scheme = if (dark) darkColorScheme(
        primary = C.text, onPrimary = C.onText, background = C.bgTop, onBackground = C.text,
        surface = C.card, onSurface = C.text, surfaceVariant = C.track, onSurfaceVariant = C.sub,
        surfaceContainerLowest = C.card, surfaceContainerLow = C.card, surfaceContainer = C.card,
        surfaceContainerHigh = C.card, surfaceContainerHighest = C.track,
        outline = C.line, outlineVariant = C.line, error = C.danger,
    ) else lightColorScheme(
        primary = C.text, onPrimary = C.onText, background = C.bgTop, onBackground = C.text,
        surface = C.card, onSurface = C.text, surfaceVariant = C.track, onSurfaceVariant = C.sub,
        surfaceContainerLowest = C.card, surfaceContainerLow = C.card, surfaceContainer = C.card,
        surfaceContainerHigh = C.card, surfaceContainerHighest = C.track,
        outline = C.line, outlineVariant = C.line, error = C.danger,
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
