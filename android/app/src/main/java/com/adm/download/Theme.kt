package com.adm.download

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection

enum class ThemeMode(val key: String) {
    System("system"),
    Light("light"),
    Dark("dark"),
}

object ThemePrefs {
    var mode by mutableStateOf(ThemeMode.System)
        private set

    fun init(ctx: Context) {
        val saved = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).getString("theme", null)
        mode = ThemeMode.entries.firstOrNull { it.key == saved } ?: ThemeMode.System
    }

    fun set(ctx: Context, next: ThemeMode) {
        mode = next
        ctx.getSharedPreferences("app", Context.MODE_PRIVATE).edit().putString("theme", next.key).apply()
    }
}

@Immutable
data class AdmColors(
    val dark: Boolean,
    val violet: Color,
    val blue: Color,
    val ink: Color,
    val label: Color,
    val muted: Color,
    val page: Color,
    val card: Color,
    val elevated: Color,
    val soft: Color,
    val chip: Color,
    val line: Color,
    val track: Color,
    val field: Color,
    val fieldLine: Color,
    val red: Color,
    val redBg: Color,
    val green: Color,
    val greenBg: Color,
    val amber: Color,
    val amberBg: Color,
    val violetBg: Color,
    val blueBg: Color,
    val noticeBg: Color,
    val noticeInk: Color,
) {
    val gradient: Brush get() = Brush.linearGradient(listOf(violet, blue))
    val bar: Brush get() = Brush.horizontalGradient(listOf(violet, blue))
}

val LightAdmColors = AdmColors(
    dark = false,
    violet = Color(0xFF6347FF),
    blue = Color(0xFF2B7FFF),
    ink = Color(0xFF101323),
    label = Color(0xFF474E72),
    muted = Color(0xFF72799B),
    page = Color(0xFFF3F5FA),
    card = Color(0xFFFFFFFF),
    elevated = Color(0xFFFFFFFF),
    soft = Color(0xFFEDF0F8),
    chip = Color(0xFFE9ECF8),
    line = Color(0xFFE3E6F2),
    track = Color(0xFFE4E7F4),
    field = Color(0xFFF8F9FD),
    fieldLine = Color(0xFFDADEEB),
    red = Color(0xFFD93848),
    redBg = Color(0xFFFDEBED),
    green = Color(0xFF139A56),
    greenBg = Color(0xFFE7F8EF),
    amber = Color(0xFFD97706),
    amberBg = Color(0xFFFEF3E2),
    violetBg = Color(0xFFEEECFF),
    blueBg = Color(0xFFE7F0FF),
    noticeBg = Color(0xFF14182B),
    noticeInk = Color(0xFFFFFFFF),
)

val DarkAdmColors = AdmColors(
    dark = true,
    violet = Color(0xFF836BFF),
    blue = Color(0xFF4C92FF),
    ink = Color(0xFFF1F4FC),
    label = Color(0xFFB8C0DD),
    muted = Color(0xFF848CAE),
    page = Color(0xFF0A0D16),
    card = Color(0xFF131826),
    elevated = Color(0xFF1A2133),
    soft = Color(0xFF1C2336),
    chip = Color(0xFF20283E),
    line = Color(0xFF232B42),
    track = Color(0xFF252D46),
    field = Color(0xFF161D2E),
    fieldLine = Color(0xFF2A3450),
    red = Color(0xFFFF6B7A),
    redBg = Color(0xFF331820),
    green = Color(0xFF34D38B),
    greenBg = Color(0xFF112E22),
    amber = Color(0xFFFBBF24),
    amberBg = Color(0xFF332610),
    violetBg = Color(0xFF241E46),
    blueBg = Color(0xFF182745),
    noticeBg = Color(0xFF1E263B),
    noticeInk = Color(0xFFF1F4FC),
)

val LocalAdmColors = staticCompositionLocalOf { LightAdmColors }

/** Brand typography & adaptive Light/Dark color palette. */
object Ui {
    val c: AdmColors
        @Composable get() = LocalAdmColors.current

    val Cairo = FontFamily(
        Font(R.font.cairo_400, FontWeight.Normal),
        Font(R.font.cairo_700, FontWeight.Bold),
        Font(R.font.cairo_800, FontWeight.ExtraBold),
    )
}

@Composable
fun AdmTheme(content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when (ThemePrefs.mode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    val colors = if (dark) DarkAdmColors else LightAdmColors

    val activity = LocalContext.current as? ComponentActivity
    LaunchedEffect(dark) {
        activity?.let { act ->
            val transparent = android.graphics.Color.TRANSPARENT
            val barStyle = if (dark) {
                SystemBarStyle.dark(transparent)
            } else {
                SystemBarStyle.light(transparent, colors.ink.copy(alpha = 0.08f).toArgb())
            }
            act.enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        }
    }

    val base = Typography()
    fun TextStyle.cairo() = copy(fontFamily = Ui.Cairo)
    val type = Typography(
        displayLarge = base.displayLarge.cairo(), displayMedium = base.displayMedium.cairo(),
        displaySmall = base.displaySmall.cairo(), headlineLarge = base.headlineLarge.cairo(),
        headlineMedium = base.headlineMedium.cairo(), headlineSmall = base.headlineSmall.cairo(),
        titleLarge = base.titleLarge.cairo(), titleMedium = base.titleMedium.cairo(),
        titleSmall = base.titleSmall.cairo(), bodyLarge = base.bodyLarge.cairo(),
        bodyMedium = base.bodyMedium.cairo(), bodySmall = base.bodySmall.cairo(),
        labelLarge = base.labelLarge.cairo(), labelMedium = base.labelMedium.cairo(),
        labelSmall = base.labelSmall.cairo(),
    )

    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.violet,
            secondary = colors.blue,
            background = colors.page,
            surface = colors.card,
            onPrimary = Color.White,
            onBackground = colors.ink,
            onSurface = colors.ink,
            surfaceContainerHigh = colors.elevated,
            surfaceContainer = colors.card,
            outline = colors.line,
        )
    } else {
        lightColorScheme(
            primary = colors.violet,
            secondary = colors.blue,
            background = colors.page,
            surface = colors.card,
            onPrimary = Color.White,
            onBackground = colors.ink,
            onSurface = colors.ink,
            surfaceContainerHigh = colors.card,
            surfaceContainer = colors.card,
            outline = colors.line,
        )
    }

    MaterialTheme(colorScheme = scheme, typography = type) {
        CompositionLocalProvider(
            LocalAdmColors provides colors,
            LocalLayoutDirection provides if (L.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            content = content,
        )
    }
}
