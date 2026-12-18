package com.tabletdiag

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Presentation-only tokens. No transport, authorization or telemetry state. */
object StudioBoxProfessionalTokens {
    val Background = Color(0xFF080F1C)
    val Sidebar = Color(0xFF0C1524)
    val Panel = Color(0xFF111D2D)
    val RaisedPanel = Color(0xFF172438)
    val Border = Color(0xFF29394E)
    val Accent = Color(0xFF3989FF)
    val Selected = Color(0xFF15345D)
    val TextPrimary = Color(0xFFF1F5FC)
    val TextSecondary = Color(0xFFA5B4C9)
    val Operational = Color(0xFF39D49A)
    val Warning = Color(0xFFF5B94C)
    val Fault = Color(0xFFF16B76)
    val Unavailable = Color(0xFF8493A8)
    const val SidebarFraction = 0.21f
    val SidebarMinimum = 180.dp
    val SidebarMaximum = 280.dp
    val HeaderHeight = 56.dp
    val FooterHeight = 44.dp
    val PanelRadius = 10.dp
    val PanelPadding = 16.dp
    val PanelGap = 12.dp
    val BorderWidth = 1.dp
    val MinimumTouchTarget = 48.dp
    val Typography = Typography(
        headlineLarge = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold),
        headlineMedium = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
        titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
        labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp)
    )
}

/** Opt-in theme for the new shell; legacy callers remain unchanged during migration. */
@Composable
fun StudioBoxProfessionalTheme(content: @Composable () -> Unit) {
    val t = StudioBoxProfessionalTokens
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = t.Accent, onPrimary = Color(0xFF071222),
            primaryContainer = t.Selected, onPrimaryContainer = t.TextPrimary,
            secondary = t.Accent, onSecondary = Color(0xFF071222),
            secondaryContainer = t.Selected, onSecondaryContainer = t.TextPrimary,
            background = t.Background, onBackground = t.TextPrimary,
            surface = t.Panel, onSurface = t.TextPrimary,
            surfaceVariant = t.RaisedPanel, onSurfaceVariant = t.TextSecondary,
            outline = t.Border, error = t.Fault
        ),
        typography = t.Typography
    ) {
        // A painted Box/Column does not provide a Material content color. Set the
        // readable default even when a legacy workspace uses plain Text().
        CompositionLocalProvider(LocalContentColor provides t.TextPrimary) { content() }
    }
}
