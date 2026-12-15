package com.tabletdiag

import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class StudioBoxThemeMode { DARK_GRAPHITE, LIGHT_SLATE, SYSTEM_ADAPTIVE }
enum class StudioBoxAccentPreset { EMERALD_CORE, COBALT_LAB, AMBER_TELEMETRY, CYAN_SCOPE }

/** Presentation metadata only. Callers must classify actual backend effects;
 * unknown effects must not be labeled READ_ONLY. Never grants authorization. */
enum class OperationRiskTier { READ_ONLY, STATE_MUTATING, NON_VOLATILE_WRITE, DESTRUCTIVE_RECOVERY }

data class StudioBoxBadgeColors(val foreground: Color, val background: Color)

class StudioBoxColorTokens(val dark: Boolean, preset: StudioBoxAccentPreset) {
    val midnight = if (dark) Color(0xFF101419) else Color(0xFFF4F6F9)
    val graphite = if (dark) Color(0xFF191F27) else Color(0xFFE8EDF3)
    val slatePanel = if (dark) Color(0xFF232D39) else Color(0xFFFFFFFF)
    val platinum = if (dark) Color(0xFFE8EDF4) else Color(0xFF192431)
    val secondaryText = if (dark) Color(0xFFB4C0CE) else Color(0xFF475569)
    val border = if (dark) Color(0xFF526174) else Color(0xFF8998A9)
    val accent = when (preset) {
        StudioBoxAccentPreset.EMERALD_CORE -> if (dark) Color(0xFF56E3AA) else Color(0xFF006B49)
        StudioBoxAccentPreset.COBALT_LAB -> if (dark) Color(0xFF91B8FF) else Color(0xFF174EA6)
        StudioBoxAccentPreset.AMBER_TELEMETRY -> if (dark) Color(0xFFFFCC73) else Color(0xFF805000)
        StudioBoxAccentPreset.CYAN_SCOPE -> if (dark) Color(0xFF75E2F4) else Color(0xFF006575)
    }
    val onAccent = if (dark) Color(0xFF101419) else Color.White
    private val good = badge(0xFF8DE8BA, 0xFF143D2C, 0xFF075B38, 0xFFD9F7E7)
    private val info = badge(0xFFB0CEFF, 0xFF203858, 0xFF174680, 0xFFE0ECFF)
    private val warning = badge(0xFFFFD58A, 0xFF493415, 0xFF754600, 0xFFFFEBC5)
    private val danger = badge(0xFFFFB4AB, 0xFF512723, 0xFF8D211B, 0xFFFFE2DF)
    private val neutral = badge(0xFFCDD6E1, 0xFF303A48, 0xFF394657, 0xFFE5EAF0)
    private fun badge(df: Long, db: Long, lf: Long, lb: Long) =
        if (dark) StudioBoxBadgeColors(Color(df), Color(db))
        else StudioBoxBadgeColors(Color(lf), Color(lb))

    fun healthBadge(state: EngineHealthState): StudioBoxBadgeColors = when (state) {
        EngineHealthState.OPERATIONAL, EngineHealthState.ONLINE -> good
        EngineHealthState.STANDBY, EngineHealthState.RECOVERING,
        EngineHealthState.AWAITING_RESPONSE -> info
        EngineHealthState.DEGRADED, EngineHealthState.LOCKED,
        EngineHealthState.UNVERIFIED -> warning
        EngineHealthState.FAILED, EngineHealthState.NOT_RESPONDING -> danger
        EngineHealthState.OFFLINE, EngineHealthState.DISCONNECTED,
        EngineHealthState.DISABLED, EngineHealthState.UNSUPPORTED,
        EngineHealthState.NOT_IMPLEMENTED, EngineHealthState.UNKNOWN -> neutral
    }

    fun riskBadge(tier: OperationRiskTier): StudioBoxBadgeColors = when (tier) {
        OperationRiskTier.READ_ONLY -> info
        OperationRiskTier.STATE_MUTATING -> warning
        OperationRiskTier.NON_VOLATILE_WRITE -> danger
        OperationRiskTier.DESTRUCTIVE_RECOVERY -> danger
    }
}

class StudioBoxLayoutTokens(val landscape: Boolean) {
    val minimumTouchTarget = 48.dp
    val panelSpacing = if (landscape) 24.dp else 16.dp
    val panelPadding = if (landscape) 24.dp else 16.dp
    val cardSpacing = 12.dp
    val cardBorder = 1.dp
    val cardElevation = 2.dp
    val cardRadius = 16.dp
    val typography = Typography(
        headlineLarge = TextStyle(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold),
        headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    )
}

val LocalStudioBoxColors = staticCompositionLocalOf { StudioBoxColorTokens(true, StudioBoxAccentPreset.EMERALD_CORE) }
val LocalStudioBoxLayout = staticCompositionLocalOf { StudioBoxLayoutTokens(false) }

/** Visual theme only. Health and risk labels must accompany colors for accessibility. */
@Composable
fun StudioBoxTheme(
    mode: StudioBoxThemeMode = StudioBoxThemeMode.DARK_GRAPHITE,
    accentPreset: StudioBoxAccentPreset = StudioBoxAccentPreset.EMERALD_CORE,
    content: @Composable () -> Unit
) {
    val dark = when (mode) {
        StudioBoxThemeMode.DARK_GRAPHITE -> true
        StudioBoxThemeMode.LIGHT_SLATE -> false
        StudioBoxThemeMode.SYSTEM_ADAPTIVE -> isSystemInDarkTheme()
    }
    val colors = StudioBoxColorTokens(dark, accentPreset)
    val layout = StudioBoxLayoutTokens(LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE)
    val scheme = if (dark) darkColorScheme(
        primary = colors.accent, onPrimary = colors.onAccent,
        background = colors.midnight, onBackground = colors.platinum,
        surface = colors.slatePanel, onSurface = colors.platinum,
        surfaceVariant = colors.graphite, onSurfaceVariant = colors.secondaryText,
        outline = colors.border, error = colors.riskBadge(OperationRiskTier.DESTRUCTIVE_RECOVERY).foreground
    ) else lightColorScheme(
        primary = colors.accent, onPrimary = colors.onAccent,
        background = colors.midnight, onBackground = colors.platinum,
        surface = colors.slatePanel, onSurface = colors.platinum,
        surfaceVariant = colors.graphite, onSurfaceVariant = colors.secondaryText,
        outline = colors.border, error = colors.riskBadge(OperationRiskTier.DESTRUCTIVE_RECOVERY).foreground
    )
    CompositionLocalProvider(LocalStudioBoxColors provides colors, LocalStudioBoxLayout provides layout) {
        MaterialTheme(colorScheme = scheme, typography = layout.typography, content = content)
    }
}
